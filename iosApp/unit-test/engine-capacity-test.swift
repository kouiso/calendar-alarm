import XCTest
@testable import iosApp

final class CapacityFakeScheduler: AlarmScheduler {
    var usesRealAlarms: Bool { true }
    var authorizationGranted: Bool { true }
    var authorizationUndetermined: Bool { false }
    func requestAuthorization() async {}

    var booked: Set<String> = []
    var refusedMillis: Int64?
    var refusedAlarmId: Int64?

    struct Refused: Error {}

    func schedule(_ inst: AlarmInstanceDTO, sound: String?) async throws -> String? {
        // NOTE: AlarmKit と同じで、同じ id の予約を取り消してから入れる。断られると前の予約も残らない
        booked.remove(inst.id)
        if inst.triggerAtMillis == refusedMillis { throw Refused() }
        if let refusedAlarmId, inst.standaloneAlarmId == refusedAlarmId { throw Refused() }
        booked.insert(inst.id)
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

    /// 見張りも OS の一覧に載る
    var reservedCountIfKnown: Int? { booked.count + (watch == .present ? 1 : 0) }

    /// 見張りを使う試験だけ .missing から始める
    var watch: ReservationWatchState = .unsupported
    var reservationWatchState: ReservationWatchState { watch }
    func bookReservationWatch(atMillis: Int64) async throws { watch = .present }
}

final class CapacityWaitTests: XCTestCase {
    func testAuditDetailOnlyWhenTheCountChanges() {
        let twelve = CapacityWait(count: 12)
        XCTAssertNil(CapacityWait.auditDetail(previous: nil, waiting: 0))
        XCTAssertEqual(CapacityWait.auditDetail(previous: nil, waiting: 12), "予約待ち 12件")
        XCTAssertNil(CapacityWait.auditDetail(previous: twelve, waiting: 12))
        XCTAssertEqual(CapacityWait.auditDetail(previous: twelve, waiting: 15), "予約待ち 15件")
        XCTAssertNil(CapacityWait.auditDetail(previous: twelve, waiting: 0))
    }

    func testOldStoreWithoutTheKeyHasNoWait() throws {
        let state = try JSONDecoder().decode(Store.Persisted.self, from: Data("{}".utf8))
        XCTAssertNil(state.capacityWait)
    }

    func testWaitSurvivesEncodeAndDecode() throws {
        var state = Store.Persisted()
        state.capacityWait = CapacityWait(count: 7)
        let restored = try JSONDecoder().decode(Store.Persisted.self, from: JSONEncoder().encode(state))
        XCTAssertEqual(restored.capacityWait, CapacityWait(count: 7))
    }

    func testReservedThroughIsTheLastReservationBeforeTheFirstWaiting() {
        XCTAssertEqual(CapacityWait.reservedThrough(reserved: [10, 20, 30], waiting: [40, 50]), 30)
        XCTAssertEqual(CapacityWait.reservedThrough(reserved: [10, 20, 60], waiting: [40]), 20)
        XCTAssertNil(CapacityWait.reservedThrough(reserved: [10], waiting: []))
        XCTAssertNil(CapacityWait.reservedThrough(reserved: [50], waiting: [40]))
    }

    /// 枠の境で同じ時刻の予定が分かれたら、その時刻まで予約済みとは言えない
    func testReservedThroughLeavesOutTheTimeThatIsAlsoWaiting() {
        XCTAssertEqual(CapacityWait.reservedThrough(reserved: [10, 20, 30], waiting: [30, 40]), 20)
        XCTAssertNil(CapacityWait.reservedThrough(reserved: [30], waiting: [30]))
    }

    func testWaitWithoutTheTimeStillLoads() throws {
        let state = try JSONDecoder().decode(Store.Persisted.self, from: Data(#"{"capacityWait":{"count":3}}"#.utf8))
        XCTAssertEqual(state.capacityWait?.count, 3)
        XCTAssertNil(state.capacityWait?.reservedThroughMillis)
        XCTAssertNil(state.capacityWait?.nearerIsWaiting)
    }

    func testNearerIsWaitingOnlyWhenAReservationIsLater() {
        XCTAssertFalse(CapacityWait.isNearerWaiting(reserved: [10, 20], waiting: [20, 30]))
        XCTAssertTrue(CapacityWait.isNearerWaiting(reserved: [10, 40], waiting: [30, 50]))
        XCTAssertFalse(CapacityWait.isNearerWaiting(reserved: [], waiting: [30]))
        XCTAssertFalse(CapacityWait.isNearerWaiting(reserved: [10], waiting: []))
    }
}

@MainActor
final class EngineCapacityTests: XCTestCase {
    private var engine: Engine!
    private var fake: CapacityFakeScheduler!
    private var dir: URL!

    override func setUp() async throws {
        fake = CapacityFakeScheduler()
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("capacity-store-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        engine = Engine(scheduler: fake, store: Store(fileURL: dir.appendingPathComponent("store.json")),
                        notifications: FakeNotificationCenter())
        UserDefaults.standard.removeObject(forKey: OffAppStopLog.key)
        engine.bootMillis = nil
    }

    override func tearDown() async throws {
        UserDefaults.standard.removeObject(forKey: OffAppStopLog.key)
        try? FileManager.default.removeItem(at: dir)
    }

    /// NOTE: 毎日鳴る6つは14日ぶんで84件前後になり、偽物の枠 (通知と同じ55) を必ず超える
    private func addSixDailyAlarms() -> [Int64] {
        (1...6).map { hour in
            engine.store.upsertAlarm(StandaloneAlarmDTO(
                hour: hour, minute: 0,
                daysOfWeek: ["SUNDAY", "MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY"]))
        }
    }

    private var capacityRows: [AuditEntry] {
        engine.store.state.audit.filter { $0.type == "CAPACITY_SKIP" }
    }

    func testOverCapacityWritesOneRowWithTheCount() async throws {
        _ = addSixDailyAlarms()

        await engine.resync(reason: "test")

        XCTAssertEqual(fake.booked.count, NotificationScheduler.maxCapacity)
        let count = try XCTUnwrap(engine.store.state.capacityWait?.count)
        XCTAssertGreaterThanOrEqual(count, 1)
        XCTAssertEqual(capacityRows.map { $0.detail }, ["予約待ち \(count)件"])
    }

    /// #136: 見張りの予約に枠を1つ取られると、一番遠い本物のアラームが予約されない
    func testWatchDoesNotTakeASlotFromTheAlarms() async throws {
        fake.watch = .missing
        _ = addSixDailyAlarms()
        await engine.resync(reason: "test")
        XCTAssertEqual(fake.watch, .present)
        let first = try XCTUnwrap(engine.store.state.scheduled.values
            .filter { $0.isBooked(after: Engine.nowMillis) }
            .min { $0.instance.triggerAtMillis < $1.instance.triggerAtMillis })
        fake.booked.remove(first.instance.id)

        await engine.resync(reason: "test")

        XCTAssertEqual(fake.booked.count, NotificationScheduler.maxCapacity)
    }

    func testSameCountAddsNoRowOnTheNextResync() async throws {
        _ = addSixDailyAlarms()
        await engine.resync(reason: "test")
        let first = try XCTUnwrap(engine.store.state.capacityWait)

        await engine.resync(reason: "test")

        XCTAssertEqual(capacityRows.count, 1)
        XCTAssertEqual(fake.booked.count, NotificationScheduler.maxCapacity)
        XCTAssertEqual(engine.store.state.capacityWait, first)
    }

    func testReservedThroughIsSavedWithTheWait() async throws {
        _ = addSixDailyAlarms()

        await engine.resync(reason: "test")

        let last = try XCTUnwrap(engine.store.state.scheduled.values
            .filter { $0.state == .pending && $0.alarmKitId != nil }
            .map { $0.instance.triggerAtMillis }.max())
        XCTAssertEqual(engine.store.state.capacityWait?.reservedThroughMillis, last)
    }

    /// NOTE: 枠が埋まった後に足したアラームは近い回も待つ。診断の案内どおり1つオフにすると、近い回から入る
    func testAlarmAddedAfterTheLimitIsReportedAsNearerWaiting() async throws {
        let ids = addSixDailyAlarms()
        await engine.resync(reason: "test")
        XCTAssertEqual(engine.store.state.capacityWait?.nearerIsWaiting, false)

        // NOTE: 過ぎて1時間以内の時刻は枠に関係なく今すぐ予約されるので、必ず先の時刻にする
        let hour = Calendar.current.component(.hour, from: Date().addingTimeInterval(3 * 3600))
        let added = engine.store.upsertAlarm(StandaloneAlarmDTO(
            hour: hour, minute: 30,
            daysOfWeek: ["SUNDAY", "MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY"]))
        let full = await engine.resync(reason: "test")

        XCTAssertEqual(engine.store.state.capacityWait?.nearerIsWaiting, true)
        XCTAssertNil(AlarmSavedNotice.nextTriggerAt(alarmId: added, in: engine.store.state.scheduled, after: full))
        XCTAssertTrue(engine.alarmIdsWithOccurrence.contains(added))

        engine.store.setAlarmEnabled(id: try XCTUnwrap(ids.first), false)
        let freed = await engine.resync(reason: "test")

        let next = try XCTUnwrap(AlarmSavedNotice.nextTriggerAt(
            alarmId: added, in: engine.store.state.scheduled, after: freed))
        XCTAssertLessThan(next, Engine.nowMillis + 25 * 3_600_000)
    }

    /// 枠が埋まった後に近い曜日を足すと、前から予約済みの遠い回だけが残る。遠い回を「次に鳴る」と知らせない
    func testNoticeDoesNotSkipANearerDayThatIsWaiting() async throws {
        let names = ["SUNDAY", "MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY"]
        let today = Calendar.current.component(.weekday, from: Date()) - 1
        var alarm = StandaloneAlarmDTO(hour: 12, minute: 30, daysOfWeek: [names[(today + 3) % 7]], repeatMode: "WEEKLY")
        alarm.id = engine.store.upsertAlarm(alarm)
        _ = addSixDailyAlarms()
        let before = await engine.resync(reason: "test")
        guard case .rings = AlarmSavedNotice.of(alarmId: alarm.id, enabled: true, engine: engine, after: before) else {
            return XCTFail("足す前の回が予約できていない")
        }

        alarm.daysOfWeek.insert(names[(today + 1) % 7])
        _ = engine.store.upsertAlarm(alarm)
        let after = await engine.resync(reason: "alarm save")

        XCTAssertEqual(AlarmSavedNotice.of(alarmId: alarm.id, enabled: true, engine: engine, after: after), .notBooked)
    }

    func testReservedThroughStopsBeforeARefusedBooking() async throws {
        _ = addSixDailyAlarms()
        await engine.resync(reason: "test")
        let booked = engine.store.state.scheduled.values.map { $0.instance.triggerAtMillis }.sorted()
        let refused = booked[10]

        fake.booked = []
        engine.store.mutate { $0.scheduled = [:] }
        fake.refusedMillis = refused
        await engine.resync(reason: "test")

        XCTAssertEqual(engine.store.state.capacityWait?.reservedThroughMillis, booked[9])
        XCTAssertEqual(engine.store.state.capacityWait?.nearerIsWaiting, false)
    }

    /// 枠が埋まっていても、時刻だけ変わった予約は入れ直す。待たせると前の時刻で鳴る
    func testTimeChangeIsRebookedEvenWhenTheSlotsAreFull() async throws {
        _ = addSixDailyAlarms()
        await engine.resync(reason: "test")
        let wait = try XCTUnwrap(engine.store.state.capacityWait)
        let booked = engine.store.state.scheduled.filter { $0.value.isBooked(after: Engine.nowMillis) }
        XCTAssertFalse(booked.isEmpty)
        engine.store.mutate {
            for id in booked.keys { $0.scheduled[id]?.instance.triggerAtMillis += 3_600_000 }
        }

        await engine.resync(reason: "time zone")

        for (id, before) in booked {
            XCTAssertEqual(engine.store.state.scheduled[id]?.instance.triggerAtMillis, before.instance.triggerAtMillis)
        }
        XCTAssertEqual(fake.booked.count, NotificationScheduler.maxCapacity)
        XCTAssertEqual(engine.store.state.capacityWait, wait)
    }

    /// 入れ直しを断られると前の予約も消える。空いた枠は、同じ回の resync で待っている回に回す
    func testRefusedRebookingGivesItsSlotToAWaitingAlarm() async throws {
        _ = addSixDailyAlarms()
        await engine.resync(reason: "test")
        let wait = try XCTUnwrap(engine.store.state.capacityWait)
        let first = try XCTUnwrap(engine.store.state.scheduled.values
            .filter { $0.isBooked(after: Engine.nowMillis) }
            .min { $0.instance.triggerAtMillis < $1.instance.triggerAtMillis })
        engine.store.mutate { $0.scheduled[first.instance.id]?.instance.triggerAtMillis += 3_600_000 }
        fake.refusedMillis = first.instance.triggerAtMillis

        await engine.resync(reason: "time zone")

        XCTAssertNil(engine.store.state.scheduled[first.instance.id]?.alarmKitId, "OS から消えた予約を、予約済みと数えた")
        XCTAssertFalse(fake.booked.contains(first.instance.id))
        XCTAssertEqual(fake.booked.count, NotificationScheduler.maxCapacity, "空いた枠を使っていない")
        XCTAssertEqual(engine.store.state.capacityWait?.count, wait.count - 1)
    }

    /// すぐ鳴らす回の予約を断られたら、それより後まで予約済みとは言えない
    func testReservedThroughStopsBeforeARefusedImmediateRing() async throws {
        _ = addSixDailyAlarms()
        let c = Calendar.current.dateComponents([.hour, .minute], from: Date())
        fake.refusedAlarmId = engine.store.upsertAlarm(StandaloneAlarmDTO(
            hour: try XCTUnwrap(c.hour), minute: try XCTUnwrap(c.minute), repeatMode: "ONCE"))

        await engine.resync(reason: "test")

        let wait = try XCTUnwrap(engine.store.state.capacityWait)
        XCTAssertNil(wait.reservedThroughMillis)
        XCTAssertEqual(wait.nearerIsWaiting, false)
    }

    func testWaitClearsWhenEverythingFits() async {
        let ids = addSixDailyAlarms()
        await engine.resync(reason: "test")
        XCTAssertNotNil(engine.store.state.capacityWait)

        for id in ids.dropFirst() { engine.store.deleteAlarm(id: id) }
        await engine.resync(reason: "test")

        XCTAssertNil(engine.store.state.capacityWait)
        XCTAssertEqual(capacityRows.count, 1)
    }
}
