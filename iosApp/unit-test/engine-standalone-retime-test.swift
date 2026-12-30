import XCTest
@testable import iosApp

private final class StandaloneRetimeFakeScheduler: AlarmScheduler {
    var usesRealAlarms: Bool { true }
    var authorizationGranted: Bool { true }
    var authorizationUndetermined: Bool { false }
    func requestAuthorization() async {}

    /// OS に入っている予約 (instanceId)。鳴っている間とスヌーズ中も残る
    var booked: Set<String> = []
    /// schedule に来た順の鳴動
    var scheduled: [AlarmInstanceDTO] = []

    func schedule(_ inst: AlarmInstanceDTO, sound: String?) async throws -> String? {
        booked.insert(inst.id)
        scheduled.append(inst)
        return ReservationUUID.from(inst.id).uuidString
    }

    func cancel(instanceId: String, reservationId: String?) async {
        booked.remove(instanceId)
    }

    var liveReservationIdsIfReadable: Set<UUID>? { Set(booked.map(ReservationUUID.from)) }

    func hasReservation(instanceId: String) async -> Bool { booked.contains(instanceId) }

    func unreservedPendingIds(_ scheduled: [String: ScheduledRecord]) async -> Set<String>? {
        ReservationGap.unreserved(scheduled) { booked.contains($0) }
    }
}

private final class StandaloneRetimeFakeCalendar: CalendarReading {
    var authorizationGranted: Bool { false }
    func calendars() -> [CalendarSource] { [] }
    func events(from start: Date, to end: Date) -> [CalendarEventDTO] { [] }
}

/// 止めた後に時刻を変えたアラームが今日鳴り、止めた回は鳴り直さないこと。
/// 時刻が入る前の形の id で予約した行が、版を上げた後に二重に鳴ったり消えたりしないこと (#279)
@MainActor
final class EngineStandaloneRetimeTests: XCTestCase {
    private var engine: Engine!
    private var fake: StandaloneRetimeFakeScheduler!
    private var dir: URL!
    private var gregorian = Calendar(identifier: .gregorian)

    override func setUp() async throws {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("retime-store-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        fake = StandaloneRetimeFakeScheduler()
        engine = Engine(scheduler: fake, store: Store(fileURL: dir.appendingPathComponent("store.json")),
                        notifications: FakeNotificationCenter(), calendar: StandaloneRetimeFakeCalendar())
        engine.bootMillis = nil
        // WHY: 試験は今日の中の「30分前」から「4時間後」までを使う。夜に流しても日付をまたがないよう、今が 1〜18時台の時間帯で展開する
        gregorian.timeZone = try XCTUnwrap(TimeZone(identifier: "UTC"))
        if !(1..<19).contains(gregorian.component(.hour, from: Date())) {
            gregorian.timeZone = try XCTUnwrap(TimeZone(identifier: "Asia/Tokyo"))
        }
        let zone = gregorian.timeZone
        engine.currentZone = { zone }
        UserDefaults.standard.removeObject(forKey: OffAppStopLog.key)
    }

    override func tearDown() async throws {
        UserDefaults.standard.removeObject(forKey: OffAppStopLog.key)
        try? FileManager.default.removeItem(at: dir)
    }

    /// 今から [minutes] 分後の、秒を落とした時刻。展開が作る鳴動時刻と同じ値になる
    private func time(minutesFromNow minutes: Int) throws -> (hour: Int, minute: Int, millis: Int64) {
        let now = Date()
        let at = now.addingTimeInterval(TimeInterval(minutes * 60))
        XCTAssertTrue(gregorian.isDate(at, inSameDayAs: now))
        let c = gregorian.dateComponents([.year, .month, .day, .hour, .minute], from: at)
        let date = try XCTUnwrap(gregorian.date(from: c))
        return (try XCTUnwrap(c.hour), try XCTUnwrap(c.minute), Int64(date.timeIntervalSince1970 * 1000))
    }

    private func daily(_ t: (hour: Int, minute: Int, millis: Int64), id: Int64 = 0) -> StandaloneAlarmDTO {
        StandaloneAlarmDTO(id: id, hour: t.hour, minute: t.minute,
                           daysOfWeek: ["MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY"])
    }

    private func legacyId(_ alarmId: Int64) -> String {
        let c = gregorian.dateComponents([.year, .month, .day], from: Date())
        return String(format: "sa:%lld:%04d-%02d-%02d", alarmId, c.year ?? 0, c.month ?? 0, c.day ?? 0)
    }

    /// 前の版が残した今日の回の行を置く。[live] は OS に予約が残っているか
    private func placeLegacyRow(_ alarmId: Int64, at millis: Int64, state: InstanceState, live: Bool) -> String {
        let id = legacyId(alarmId)
        let inst = AlarmInstanceDTO(id: id, triggerAtMillis: millis, title: "朝", kind: "STANDALONE", standaloneAlarmId: alarmId)
        engine.store.putScheduled(ScheduledRecord(instance: inst, state: state,
                                                  alarmKitId: ReservationUUID.from(id).uuidString))
        if live { fake.booked.insert(id) }
        return id
    }

    private func todayRequests(_ alarmId: Int64) -> [AlarmInstanceDTO] {
        fake.scheduled.filter { $0.id.hasPrefix(legacyId(alarmId)) }
    }

    /// 今日の回を鳴らして止めた後の状態にする
    private func ringAndStop(_ alarmId: Int64, at millis: Int64) throws -> String {
        let row = try XCTUnwrap(engine.store.state.scheduled.values.first {
            $0.instance.standaloneAlarmId == alarmId && $0.instance.triggerAtMillis == millis
        })
        fake.booked.remove(row.instance.id)
        engine.store.markState(row.instance.id, .dismissed)
        return row.instance.id
    }

    func testRetimedAlarmIsReservedForTodayAfterItRang() async throws {
        let first = try time(minutesFromNow: 120), later = try time(minutesFromNow: 240)
        let id = engine.store.upsertAlarm(daily(first))
        await engine.resync(reason: "test")
        _ = try ringAndStop(id, at: first.millis)

        _ = engine.store.upsertAlarm(daily(later, id: id))
        await engine.resync(reason: "test")

        XCTAssertEqual(fake.scheduled.filter { $0.triggerAtMillis == later.millis }.count, 1)
    }

    func testReturningToTheStoppedTimeDoesNotReserveAgain() async throws {
        let first = try time(minutesFromNow: 120), later = try time(minutesFromNow: 240)
        let id = engine.store.upsertAlarm(daily(first))
        await engine.resync(reason: "test")
        let stopped = try ringAndStop(id, at: first.millis)
        _ = engine.store.upsertAlarm(daily(later, id: id))
        await engine.resync(reason: "test")
        fake.scheduled = []

        _ = engine.store.upsertAlarm(daily(first, id: id))
        await engine.resync(reason: "test")

        XCTAssertEqual(engine.store.state.scheduled[stopped]?.state, .dismissed)
        XCTAssertEqual(todayRequests(id), [])
    }

    func testLegacyStoppedRowBlocksTheSameTimeOnly() async throws {
        let rang = try time(minutesFromNow: -30), later = try time(minutesFromNow: 120)
        let id = engine.store.upsertAlarm(daily(rang))
        let legacy = placeLegacyRow(id, at: rang.millis, state: .dismissed, live: false)

        await engine.resync(reason: "test")
        XCTAssertEqual(todayRequests(id), [])
        XCTAssertEqual(engine.store.state.scheduled[legacy]?.state, .dismissed)

        _ = engine.store.upsertAlarm(daily(later, id: id))
        await engine.resync(reason: "test")
        XCTAssertEqual(todayRequests(id).map(\.triggerAtMillis), [later.millis])
    }

    /// 版を上げた直後に開いた時、前の版の予約がまだ鳴っている (かスヌーズ中の) 場面
    func testLegacyReservationStillRingingIsNotRungTwice() async throws {
        let rang = try time(minutesFromNow: -5)
        let id = engine.store.upsertAlarm(daily(rang))
        let legacy = placeLegacyRow(id, at: rang.millis, state: .pending, live: true)

        await engine.resync(reason: "test")

        XCTAssertEqual(todayRequests(id), [])
        XCTAssertTrue(fake.booked.contains(legacy))
        XCTAssertEqual(engine.store.state.scheduled[legacy]?.state, .pending)
    }

    func testFutureLegacyReservationIsKeptUntilTheTimeChanges() async throws {
        let first = try time(minutesFromNow: 120), later = try time(minutesFromNow: 240)
        let id = engine.store.upsertAlarm(daily(first))
        let legacy = placeLegacyRow(id, at: first.millis, state: .pending, live: true)

        await engine.resync(reason: "test")
        XCTAssertEqual(todayRequests(id), [])
        XCTAssertTrue(fake.booked.contains(legacy))

        _ = engine.store.upsertAlarm(daily(later, id: id))
        await engine.resync(reason: "test")
        XCTAssertFalse(fake.booked.contains(legacy))
        XCTAssertNil(engine.store.state.scheduled[legacy])
        XCTAssertEqual(todayRequests(id).map(\.triggerAtMillis), [later.millis])
    }

    /// 前の版の予約が OS から消えていたら、1回だけ取り直す
    func testLostLegacyReservationIsBookedOnce() async throws {
        let first = try time(minutesFromNow: 120)
        let id = engine.store.upsertAlarm(daily(first))
        let legacy = placeLegacyRow(id, at: first.millis, state: .pending, live: false)

        await engine.resync(reason: "test")

        XCTAssertEqual(todayRequests(id).map(\.triggerAtMillis), [first.millis])
        XCTAssertEqual(fake.booked.filter { $0.hasPrefix(legacy) }, [legacy])
    }
}
