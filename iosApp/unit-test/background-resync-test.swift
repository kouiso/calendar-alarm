import XCTest
import BackgroundTasks
import UserNotifications
@testable import iosApp

final class BackgroundResyncTests: XCTestCase {
    private let now = Date(timeIntervalSince1970: 1_800_000_000)

    func testRefreshRequestUsesItsOwnIdentifierAndFifteenMinutes() {
        let req = BackgroundResync.request(.refresh, now: now)
        XCTAssertTrue(req is BGAppRefreshTaskRequest)
        XCTAssertEqual(req.identifier, "jp.calendaralarm.app.refresh")
        XCTAssertEqual(req.earliestBeginDate, now.addingTimeInterval(900))
    }

    /// 識別子を変えると、端末に残っている投入済みの依頼と合わなくなる
    func testProcessingRequestKeepsItsIdentifierAndSixHours() {
        let req = BackgroundResync.request(.processing, now: now)
        XCTAssertTrue(req is BGProcessingTaskRequest)
        XCTAssertEqual(req.identifier, "jp.calendaralarm.app.resync")
        XCTAssertEqual(req.earliestBeginDate, now.addingTimeInterval(21_600))
    }

    /// 許した識別子に無い物を登録すると、OS が起動の所でアプリを落とす
    func testInfoPlistPermitsBothIdentifiersAndModes() throws {
        let bundle = Bundle(for: Engine.self)
        let ids = try XCTUnwrap(bundle.object(forInfoDictionaryKey: "BGTaskSchedulerPermittedIdentifiers") as? [String])
        XCTAssertEqual(Set(ids), Set(BackgroundResync.Kind.allCases.map(BackgroundResync.identifier)))
        let modes = try XCTUnwrap(bundle.object(forInfoDictionaryKey: "UIBackgroundModes") as? [String])
        XCTAssertEqual(Set(modes), ["fetch", "processing"])
    }
}

final class BackgroundRunStateTests: XCTestCase {
    func testFinishOnceIsTrueOnlyTheFirstTime() {
        let state = BackgroundRunState()
        XCTAssertFalse(state.isFinished)
        XCTAssertTrue(state.finishOnce())
        XCTAssertTrue(state.isFinished)
        XCTAssertFalse(state.finishOnce())
    }
}

final class BackgroundRunLogTests: XCTestCase {
    private var suite = ""
    private var log: BackgroundRunLog!

    override func setUpWithError() throws {
        suite = "bg-run-test-\(UUID().uuidString)"
        log = BackgroundRunLog(defaults: try XCTUnwrap(UserDefaults(suiteName: suite)))
    }

    override func tearDown() {
        log.defaults.removePersistentDomain(forName: suite)
    }

    func testStartThenFinishMarksTheRun() {
        XCTAssertEqual(log.entries, [])
        log.start(kind: "refresh", atMillis: 100)
        XCTAssertEqual(log.entries, [BackgroundRun(atMillis: 100, kind: "refresh", finished: false)])
        log.finish(atMillis: 100)
        XCTAssertEqual(log.entries, [BackgroundRun(atMillis: 100, kind: "refresh", finished: true)])
    }

    func testFinishWithUnknownTimeChangesNothing() {
        log.start(kind: "refresh", atMillis: 100)
        log.finish(atMillis: 999)
        XCTAssertEqual(log.entries, [BackgroundRun(atMillis: 100, kind: "refresh", finished: false)])
    }

    /// 同じミリ秒に始まった2つの回を、互いの結果で上書きしない
    func testRunsStartedInTheSameMillisecondAreClosedSeparately() {
        let refresh = log.start(kind: "refresh", atMillis: 100)
        let processing = log.start(kind: "processing", atMillis: 100)
        log.finish(atMillis: refresh)
        log.fail(atMillis: processing, reason: "stale")
        XCTAssertEqual(log.entries.map { $0.kind }, ["refresh", "processing"])
        XCTAssertEqual(log.entries.map { $0.finished }, [true, false])
        XCTAssertEqual(log.entries.map { $0.failure }, [nil, "stale"])
    }

    func testLogKeepsTheNewestTwoHundred() {
        for at in 1...205 { log.start(kind: "refresh", atMillis: Int64(at)) }
        XCTAssertEqual(log.entries.count, 200)
        XCTAssertEqual(log.entries.first?.atMillis, 6)
        XCTAssertEqual(log.entries.last?.atMillis, 205)
    }
}

private final class BackgroundResyncFakeScheduler: AlarmScheduler {
    var usesRealAlarms: Bool { true }
    var authorizationGranted: Bool { true }
    var authorizationUndetermined: Bool { false }
    func requestAuthorization() async {}

    var booked: Set<String> = []
    /// 予約を渡している最中に起きる事 (OS の打ち切り) を再現する
    var whileBooking: (() -> Void)?
    /// OS に渡した時刻
    private(set) var bookedAtMillis: [String: Int64] = [:]
    var refusesBooking = false
    var refusal: Error = SchedulerError.notAuthorized
    /// 予約を渡した所で待たせる
    var holdsBooking = false
    private(set) var isHolding = false

    func schedule(_ inst: AlarmInstanceDTO, sound: String?) async throws -> String? {
        whileBooking?()
        while holdsBooking {
            isHolding = true
            try await Task.sleep(nanoseconds: 1_000_000)
        }
        if refusesBooking { throw refusal }
        bookedAtMillis[inst.id] = inst.triggerAtMillis
        // 取り消された Task の中では、本物の AlarmKit の予約も途中で落ちる
        try Task.checkCancellation()
        booked.insert(inst.id)
        return ReservationUUID.from(inst.id).uuidString
    }

    /// 本物と同じく、断っても呼び出し元には何も返さない
    var refusesCancel = false

    func cancel(instanceId: String, reservationId: String?) async {
        if !refusesCancel { booked.remove(instanceId) }
    }

    /// OS で鳴っている予約
    var ringing: Set<String> = []

    var observedStatesIfReadable: [UUID: ObservedAlarmState]? {
        Dictionary(uniqueKeysWithValues: booked.map { (ReservationUUID.from($0), ringing.contains($0) ? .alerting : .other) })
    }

    var reservedCountIfKnown: Int? { booked.count }

    var hidesReservations = false
    /// 予約の消えた行を聞かれた時に起きる事
    var whileUnreserved: (() -> Void)?

    var liveReservationIdsIfReadable: Set<UUID>? { hidesReservations ? nil : Set(booked.map(ReservationUUID.from)) }

    func hasReservation(instanceId: String) async -> Bool { booked.contains(instanceId) }

    func unreservedPendingIds(_ scheduled: [String: ScheduledRecord]) async -> Set<String>? {
        whileUnreserved?()
        return ReservationGap.unreserved(scheduled) { booked.contains($0) }
    }
}

/// 端末のカレンダーの予定が混ざると、予約の回数が変わる
private final class BackgroundResyncNoCalendar: CalendarReading {
    var authorizationGranted = true
    var eventsToReturn: [CalendarEventDTO] = []
    func calendars() -> [CalendarSource] { [] }
    func events(from start: Date, to end: Date) -> [CalendarEventDTO] { eventsToReturn }
}

/// 受け口が OS に返した物を、呼ばれた順に覚える
private final class BackgroundTaskProbe: @unchecked Sendable {
    private let lock = NSLock()
    private var log: [String] = []
    var expire: (@Sendable () -> Void)?

    func add(_ event: String) {
        lock.lock()
        defer { lock.unlock() }
        log.append(event)
    }

    var events: [String] {
        lock.lock()
        defer { lock.unlock() }
        return log
    }
}

/// 裏の再同期の流れ (#260)。BGTask は試験で作れないので、受け口の中身を直に呼ぶ
@MainActor
final class BackgroundResyncRunTests: XCTestCase {
    private var suite = ""
    private var log: BackgroundRunLog!
    private var fake: BackgroundResyncFakeScheduler!
    private var calendar: BackgroundResyncNoCalendar!
    private var center: FakeNotificationCenter!
    private var engine: Engine!
    private var dir: URL!
    private var storeURL: URL!

    override func setUp() async throws {
        suite = "bg-run-test-\(UUID().uuidString)"
        log = BackgroundRunLog(defaults: try XCTUnwrap(UserDefaults(suiteName: suite)))
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("bg-resync-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        storeURL = dir.appendingPathComponent("store.json")
        fake = BackgroundResyncFakeScheduler()
        calendar = BackgroundResyncNoCalendar()
        center = FakeNotificationCenter()
        engine = Engine(scheduler: fake, store: Store(fileURL: storeURL), notifications: center, calendar: calendar)
        engine.waitBeforeRecheck = {}
    }

    override func tearDown() async throws {
        log.defaults.removePersistentDomain(forName: suite)
        try? FileManager.default.setAttributes([.posixPermissions: 0o755], ofItemAtPath: dir.path)
        try? FileManager.default.removeItem(at: dir)
    }

    /// 予約が記録だけにある先のタイマー。再同期が拾い直して予約する
    private func addTimer(_ id: String) {
        engine.store.putScheduled(ScheduledRecord(
            instance: AlarmInstanceDTO(id: id, triggerAtMillis: Engine.nowMillis + 3_600_000, title: id, kind: "TIMER"),
            state: .pending))
    }

    private func handle(_ kind: BackgroundResync.Kind, _ probe: BackgroundTaskProbe) async {
        let url = storeURL!
        await BackgroundResync.handle(
            kind: kind,
            makeEngine: { self.engine },
            log: log,
            submitNext: { probe.add("submit \($0.rawValue)") },
            onExpire: { probe.expire = $0 },
            complete: { success in
                let saved = (try? String(contentsOf: url, encoding: .utf8)) ?? ""
                probe.add("complete \(success) saved=\(saved.contains("\(BackgroundResync.resyncReason(kind)): desired="))")
            })
    }

    func testRunRecordsAndResyncsWithItsReason() async {
        await BackgroundResync.resyncAndRecord(kind: .refresh, engine: engine, log: log, isExpired: { false })

        XCTAssertEqual(log.entries.map { $0.kind }, ["refresh"])
        XCTAssertEqual(log.entries.map { $0.finished }, [true])
        XCTAssertTrue(engine.store.state.audit.contains { $0.type == "RESYNC" && $0.detail.hasPrefix("bg refresh:") })
    }

    /// 取り込めなかった回を完了に数えると、診断に「裏で取り込んだ」と出る
    func testRunThatCouldNotReadTheSavedDataIsRecordedAsFailed() async {
        engine.store.setThemeId("ocean")
        engine.store.flush()
        var locked = true
        let store = Store(fileURL: storeURL) { url in
            if locked { throw CocoaError(.fileReadNoPermission) }
            return try Data(contentsOf: url)
        }
        let waking = Engine(scheduler: fake, store: store, notifications: FakeNotificationCenter(), calendar: BackgroundResyncNoCalendar())

        await BackgroundResync.resyncAndRecord(kind: .refresh, engine: waking, log: log, isExpired: { false })
        XCTAssertEqual(log.entries.map { $0.finished }, [false])
        XCTAssertEqual(log.entries.map { $0.failure }, ["unread"])
        XCTAssertNil(DiagnosisPlan.lastBackgroundRun(log.entries))

        locked = false
        await BackgroundResync.resyncAndRecord(kind: .processing, engine: waking, log: log, isExpired: { false })
        XCTAssertEqual(log.entries.map { $0.finished }, [false, true])
        XCTAssertEqual(log.entries.map { $0.failure }, ["unread", nil])
    }

    /// 保存データを読めなかった回は、次の回を入れた上で、失敗と OS に返す
    func testRunThatCouldNotReadTheSavedDataIsReportedAsUnsuccessful() async {
        engine.store.setThemeId("ocean")
        engine.store.flush()
        engine = Engine(scheduler: fake, store: Store(fileURL: storeURL) { _ in throw CocoaError(.fileReadNoPermission) },
                        notifications: FakeNotificationCenter(), calendar: BackgroundResyncNoCalendar())
        let probe = BackgroundTaskProbe()

        await handle(.refresh, probe)

        XCTAssertEqual(probe.events, ["submit refresh", "complete false saved=false"])
        XCTAssertEqual(log.entries.map { $0.failure }, ["unread"])
    }

    /// 手動の取り込み直しが、本物の再同期の結果から正しい言葉を選ぶ (#222)
    func testManualSyncStatusFollowsTheRealOutcome() async {
        func status() async -> ManualSyncStatus {
            ManualSyncStatus().finished(await engine.resyncOutcome(reason: "manual"), at: Date())
        }
        addTimer("tm:manual")
        fake.refusesBooking = true
        let refused = await status()
        XCTAssertEqual(refused.phase, .refused)
        fake.refusesBooking = false
        let booked = await status()
        XCTAssertEqual(booked.phase, .done)
        XCTAssertTrue(booked.changed)
        let same = await status()
        XCTAssertEqual(same.phase, .done)
        XCTAssertFalse(same.changed)
        calendar.authorizationGranted = false
        let denied = await status()
        XCTAssertEqual(denied.phase, .noCalendarPermission)
    }

    private func manualStatus() async -> ManualSyncStatus {
        ManualSyncStatus().finished(await engine.resyncOutcome(reason: "manual"), at: Date())
    }

    /// 3時間後の予定を1件だけ置き、その動作を決める。予定のキーを返す
    /// NOTE: `recurring` は本物の読み取りと同じく必ず入れる。nil だと次の再同期が繰り返しをやめた予定と見て、指定を消す
    private func addEvent(_ action: EventAction) -> String {
        let start = Engine.nowMillis + 3 * 3_600_000
        let event = CalendarEventDTO(id: "e1", calendarId: "c1", title: "会議", startMillis: start, endMillis: start + 3_600_000, allDay: false, recurring: false)
        calendar.eventsToReturn = [event]
        engine.store.updateOverride(instanceKey: event.instanceKey) { $0.action = action.rawValue }
        return event.instanceKey
    }

    /// 断られた通知を届く物として数えると「更新しました」と言い、許可を戻しても二度と予約されない (#222)
    func testRefusedNotificationIsReportedAndBookedOnceAllowed() async {
        let key = addEvent(.notify)
        center.submitError = UNError(.notificationsNotAllowed)
        for _ in 0..<2 {
            let refused = await manualStatus()
            XCTAssertEqual(refused.phase, .refused)
        }
        XCTAssertFalse(engine.store.state.scheduled.keys.contains { $0.hasPrefix("ev:") })
        let reflected = await engine.resyncAfterEventChange(key, reason: "override")
        XCTAssertFalse(reflected)

        center.submitError = nil
        let booked = await manualStatus()
        XCTAssertEqual(booked.phase, .done)
        XCTAssertTrue(booked.changed, "通知だけを予約した回")
        XCTAssertEqual(center.submitted.count, 1)
        let same = await manualStatus()
        XCTAssertFalse(same.changed)
        XCTAssertEqual(center.submitted.count, 1, "受け付けた通知を2度予約しない")
    }

    /// ほかの予定が断られただけなら、変えた予定は反映できている
    func testRefusalOfAnotherAlarmIsNotBlamedOnTheChangedEvent() async {
        let key = addEvent(.notify)
        addTimer("tm:other")
        fake.refusesBooking = true
        let reflected = await engine.resyncAfterEventChange(key, reason: "override")
        XCTAssertTrue(reflected)
        _ = addEvent(.alarm)
        calendar.authorizationGranted = false
        let unread = await engine.resyncAfterEventChange(key, reason: "override")
        XCTAssertFalse(unread, "カレンダーを読めない回")
    }

    /// 主催者が動かした予定を、動く前の一覧から変えた回の答え
    private func changeAfterMove(refused: Bool) async -> Bool {
        let key = addEvent(.alarm)
        let start = Engine.nowMillis + 5 * 3_600_000
        let moved = CalendarEventDTO(id: "e1", calendarId: "c1", title: "会議", startMillis: start, endMillis: start + 3_600_000, allDay: false, recurring: false)
        calendar.eventsToReturn = [moved]
        fake.refusesBooking = refused
        let reflected = await change(key, to: .alarm)
        XCTAssertEqual(Array(engine.store.state.overrides.keys), [moved.instanceKey])
        return reflected
    }

    func testRefusalAfterTheEventMovedIsReported() async {
        let reflected = await changeAfterMove(refused: true)
        XCTAssertFalse(reflected)
    }

    /// 付け替えた回が時計のずれでやり直しになると、やり直しの回には付け替える物が残っていない
    func testRefusalAfterTheEventMovedIsReportedEvenWhenTheResyncStartsOver() async {
        let real = engine.clockMillis
        var calls = 0
        engine.clockMillis = {
            calls += 1
            return calls == 1 ? real() - 60_000 : real()
        }
        let reflected = await changeAfterMove(refused: true)
        XCTAssertTrue(engine.store.state.audit.contains { $0.type == "RESYNC_STALE" })
        XCTAssertFalse(reflected)
    }

    /// 動く前の一覧を開いたまま主催者が動かし、[starts] の順に再同期が付け替えた後で、元のキーの予定を変えた回の答え
    private func refusedChangeAfterMoves(to starts: [Int64], from key: String) async -> Bool {
        fake.refusesBooking = true
        for start in starts {
            calendar.eventsToReturn = [CalendarEventDTO(id: "e1", calendarId: "c1", title: "会議", startMillis: start,
                                                        endMillis: start + 3_600_000, allDay: false, recurring: false)]
            _ = await engine.resync(reason: "event moved")
        }
        return await engine.resyncAfterEventChange(key, reason: "override")
    }

    func testRefusalIsReportedWhenEarlierResyncsCarriedTheOverride() async {
        let key = addEvent(.alarm)
        let start = Engine.nowMillis + 5 * 3_600_000
        let reflected = await refusedChangeAfterMoves(to: [start, start + 3_600_000], from: key)
        XCTAssertFalse(reflected)
    }

    func testRefusalIsReportedWhenTheEventMovedBack() async throws {
        let key = addEvent(.alarm)
        let original = try XCTUnwrap(calendar.eventsToReturn.first).startMillis
        _ = await refusedChangeAfterMoves(to: [original + 3_600_000], from: key)
        engine.store.removeOverride(instanceKey: "c1:e1:\(original + 3_600_000)")
        let reflected = await refusedChangeAfterMoves(to: [original], from: key)
        XCTAssertFalse(reflected)
    }

    func testBookingAfterTheEventMovedIsReflected() async {
        let reflected = await changeAfterMove(refused: false)
        XCTAssertTrue(reflected)
    }

    /// 予定の動作を変えて、その予定の予約まで直せたかを返す
    private func change(_ key: String, to action: EventAction) async -> Bool {
        engine.store.updateOverride(instanceKey: key) { $0.action = action.rawValue }
        return await engine.resyncAfterEventChange(key, reason: "override")
    }

    private func rows(_ key: String) -> [ScheduledRecord] {
        engine.store.state.scheduled.values.filter { $0.instance.id.hasPrefix("ev:\(key):") }
    }

    /// 通知のみの行は受け付けた時に決着した扱いになる。動作を変えた後まで残ると、通知は消えてアラームも入らない (#222)
    func testNotifyTurnedIntoAlarmIsBooked() async {
        let key = addEvent(.notify)
        _ = await manualStatus()
        XCTAssertEqual(center.pending, ["notify-ev:\(key):b0"])
        let reflected = await change(key, to: .alarm)
        XCTAssertTrue(reflected)
        XCTAssertEqual(fake.booked, ["ev:\(key):b0"])
        XCTAssertEqual(center.pending, [])
        XCTAssertEqual(rows(key).map { $0.state }, [.pending])
    }

    func testNotifyTurnedOffAndOnIsBookedAgain() async {
        let key = addEvent(.notify)
        _ = await manualStatus()
        _ = await change(key, to: .mute)
        XCTAssertEqual(center.pending, [])
        let reflected = await change(key, to: .notify)
        XCTAssertTrue(reflected)
        XCTAssertEqual(center.pending, ["notify-ev:\(key):b0"])
    }

    func testNotifyMovedAwayAndBackIsBookedAgain() async {
        let key = addEvent(.notify)
        for minutes in [10, 30, 10] {
            engine.store.updateOverride(instanceKey: key) { $0.minutesBefore = minutes }
            let reflected = await engine.resyncAfterEventChange(key, reason: "override")
            XCTAssertTrue(reflected)
            XCTAssertEqual(center.pending, ["notify-ev:\(key):b\(minutes)"])
        }
    }

    /// 終日の予定は、鳴らす時刻を変えても id が同じになる
    func testNotifyOfAnAllDayEventFollowsTheNewTime() async throws {
        let utc = try XCTUnwrap(TimeZone(identifier: "UTC"))
        engine.currentZone = { utc }
        let day: Int64 = 86_400_000
        let start = (Engine.nowMillis / day + 2) * day
        let event = CalendarEventDTO(id: "e1", calendarId: "c1", title: "祝日", startMillis: start, endMillis: start + day, allDay: true)
        calendar.eventsToReturn = [event]
        engine.store.updateOverride(instanceKey: event.instanceKey) { $0.action = EventAction.notify.rawValue }
        for minutes in [540, 600] {
            engine.store.mutate { $0.calendarRules["c1"] = AlarmRuleDTO(allDayMinutes: minutes) }
            _ = await manualStatus()
            XCTAssertEqual(rows(event.instanceKey).map { $0.instance.triggerAtMillis }, [start + Int64(minutes) * 60_000])
        }
        XCTAssertEqual(center.submitted.count, 2)
        XCTAssertEqual(center.pending.count, 1, "前の時刻の通知は置き換わる")
    }

    func testAlarmTurnedIntoNotifyStopsRinging() async {
        let key = addEvent(.alarm)
        _ = await manualStatus()
        let reflected = await change(key, to: .notify)
        XCTAssertTrue(reflected)
        XCTAssertEqual(fake.booked, [])
        XCTAssertEqual(center.pending, ["notify-ev:\(key):b0"])
        XCTAssertEqual(rows(key).map { $0.state }, [.fired])
        _ = await manualStatus()
        XCTAssertEqual(center.submitted.count, 1)
        XCTAssertFalse(engine.store.state.audit.contains { $0.type == "RESERVATION_LOST" || $0.type == "RECOVER" },
                       "自分で外した予約を、OS が消したと数えない")
    }

    /// 先にアラームを消すと、通知を断られた時にどちらも残らない
    func testAlarmStaysUntilTheNotificationIsAccepted() async {
        let key = addEvent(.alarm)
        _ = await manualStatus()
        center.submitError = UNError(.notificationsNotAllowed)
        for _ in 0..<2 {
            let refused = await change(key, to: .notify)
            XCTAssertFalse(refused)
            XCTAssertEqual(fake.booked, ["ev:\(key):b0"])
            XCTAssertEqual(rows(key).map { $0.state }, [.pending])
        }
        center.submitError = nil
        let accepted = await change(key, to: .notify)
        XCTAssertTrue(accepted)
        XCTAssertEqual(fake.booked, [])
        XCTAssertEqual(center.pending, ["notify-ev:\(key):b0"])
    }

    /// 消せたと数えると、記録に無いアラームが鳴る。通知は、取り消しが遅れて効いた時に両方無くならないように残す
    func testAlarmThatTheSystemKeepsIsNotReportedAsReflected() async {
        let key = addEvent(.alarm)
        _ = await manualStatus()
        fake.refusesCancel = true
        for _ in 0..<2 {
            let reflected = await change(key, to: .notify)
            XCTAssertFalse(reflected)
            XCTAssertEqual(rows(key).map { $0.state }, [.pending])
            XCTAssertEqual(rows(key).map { $0.instance.delivery }, [EventAction.alarm.rawValue])
            XCTAssertEqual(center.pending, ["notify-ev:\(key):b0"], "やり直しても通知は増えない")
        }
        let refused = await manualStatus()
        XCTAssertEqual(refused.phase, .refused)
        XCTAssertFalse(refused.refusedForPermission, "許可のせいではない")
        fake.refusesCancel = false
        let reflected = await change(key, to: .notify)
        XCTAssertTrue(reflected)
        XCTAssertEqual(fake.booked, [])
        XCTAssertEqual(center.pending, ["notify-ev:\(key):b0"])
    }

    /// OS の一覧は遅れて変わることがある。すぐ諦めると、消えたアラームを残っていると取り違える
    func testAlarmThatDisappearsLateIsWaitedFor() async {
        let key = addEvent(.alarm)
        _ = await manualStatus()
        fake.refusesCancel = true
        var waits = 0
        engine.waitBeforeRecheck = { [fake] in
            waits += 1
            if waits == 2 { fake?.booked = [] }
        }
        let reflected = await change(key, to: .notify)
        XCTAssertTrue(reflected)
        XCTAssertEqual(waits, 2)
        XCTAssertEqual(center.pending, ["notify-ev:\(key):b0"])
        XCTAssertEqual(rows(key).map { $0.state }, [.fired])
    }

    /// 取り消しを待つ間に鳴って止められた回も、一覧からは消える。通知のみの行で上書きすると、止めた予定の通知が届く
    func testAlarmDismissedWhileWaitingForTheCancelIsNotNotified() async {
        let key = addEvent(.alarm)
        _ = await manualStatus()
        fake.refusesCancel = true
        engine.waitBeforeRecheck = { [fake, engine] in
            fake?.booked = []
            engine?.store.markState("ev:\(key):b0", .dismissed)
        }
        _ = await change(key, to: .notify)
        XCTAssertEqual(rows(key).map { $0.state }, [.dismissed])
        XCTAssertEqual(center.pending, [])
    }

    /// 一覧を読めない時は消えたと言い切れない。消えた事にすると、残ったアラームの記録が無くなる
    func testUnreadableListIsNotTakenAsCancelled() async {
        let key = addEvent(.alarm)
        _ = await manualStatus()
        fake.hidesReservations = true
        let reflected = await change(key, to: .notify)
        XCTAssertFalse(reflected)
        XCTAssertEqual(rows(key).map { $0.state }, [.pending])
        XCTAssertEqual(center.pending, ["notify-ev:\(key):b0"])
        fake.hidesReservations = false
        _ = await manualStatus()
        XCTAssertEqual(rows(key).map { $0.state }, [.fired])
    }

    /// 取り消しを頼んだ後の回で一覧を取れなくても、前に入れた通知は残す。アラームは後から消えうる
    func testEarlierNotificationStaysWhenTheListCannotBeReadLater() async {
        let key = addEvent(.alarm)
        _ = await manualStatus()
        fake.refusesCancel = true
        _ = await change(key, to: .notify)
        center.hidesPending = true
        let reflected = await change(key, to: .notify)
        XCTAssertFalse(reflected)
        XCTAssertEqual(center.pending, ["notify-ev:\(key):b0"])
    }

    /// 音を変えた時の入れ直しは、取り消しを頼んだアラームを生き返らせない
    func testSoundChangeDoesNotBookACancelledAlarmAgain() async {
        let key = addEvent(.alarm)
        addTimer("tm:other")
        _ = await manualStatus()
        fake.refusesCancel = true
        _ = await change(key, to: .notify)
        fake.booked = []
        for id in ["ev:\(key):b0", "tm:other"] {
            engine.store.mutate { $0.scheduled[id]?.soundFile = "old.caf" }
        }
        await engine.rescheduleForSoundChange()
        XCTAssertEqual(fake.booked, ["tm:other"])
        XCTAssertEqual(engine.store.state.scheduled["ev:\(key):b0"]?.cancelRequested, true)
    }

    /// まとめて通知のみに変えて全部が残っても、待つのは合わせて1秒 (100ミリ秒を10回) まで
    func testWaitingForCancellationsIsLimitedPerResync() async {
        let start = Engine.nowMillis + 3 * 3_600_000
        calendar.eventsToReturn = (0..<20).map {
            CalendarEventDTO(id: "e\($0)", calendarId: "c1", title: "会議", startMillis: start, endMillis: start + 3_600_000, allDay: false, recurring: false)
        }
        _ = await manualStatus()
        XCTAssertEqual(fake.booked.count, 20)
        for event in calendar.eventsToReturn {
            engine.store.updateOverride(instanceKey: event.instanceKey) { $0.action = EventAction.notify.rawValue }
        }
        fake.refusesCancel = true
        var waits = 0
        engine.waitBeforeRecheck = { waits += 1 }
        for run in 1...2 {
            _ = await manualStatus()
            XCTAssertEqual(waits, 10 * run)
            XCTAssertEqual(engine.store.state.scheduled.values.filter { $0.cancelRequested == true }.count, 20)
        }
        // 待ちを使い切った後の行も、1回は見て決める
        fake.refusesCancel = false
        _ = await manualStatus()
        XCTAssertEqual(waits, 20)
        XCTAssertEqual(engine.store.state.scheduled.values.filter { $0.state == .fired }.count, 20)
    }

    func testOldStoreWithoutCancelRequestedStillLoads() throws {
        let json = #"{"scheduled":{"tm:1":{"instance":{"id":"tm:1","triggerAtMillis":1800000000000,"title":"t","kind":"TIMER","snoozeMinutes":10,"minutesBefore":0,"snoozeSeq":0,"delivery":"ALARM","muteUntilUnlock":false},"state":"PENDING","alarmKitId":"x"}}}"#
        try Data(json.utf8).write(to: storeURL)
        let rec = Store(fileURL: storeURL).state.scheduled["tm:1"]
        XCTAssertEqual(rec?.alarmKitId, "x")
        XCTAssertEqual(rec?.state, .pending)
        XCTAssertNil(rec?.cancelRequested)
    }

    /// 見直しを終えた後で取り消しが効いた時。鳴る前でも、時刻を過ぎた後でも、通知だけの行に落ち着く。
    /// 予約を失ったと取り違えると、同じ間に画面で止めたほかのアラームまで鳴り直す
    func testAlarmThatDisappearsAfterTheResyncIsNotMistakenForALoss() async {
        for passed in [false, true] {
            let key = addEvent(.alarm)
            _ = await manualStatus()
            fake.refusesCancel = true
            let reflected = await change(key, to: .notify)
            XCTAssertFalse(reflected)
            let submitted = center.submitted.count
            let now = passed ? Engine.nowMillis + 3 * 3_600_000 + 60_000 : Engine.nowMillis
            engine.bootMillis = now - 6 * 3_600_000
            engine.store.reservedClockMillis = { now - 600_000 }
            engine.store.putScheduled(ScheduledRecord(
                instance: AlarmInstanceDTO(id: "tm:stopped", triggerAtMillis: now - 60_000, title: "t", kind: "TIMER"),
                state: .pending, alarmKitId: "x"), reserved: true)
            fake.booked = []
            engine.clockMillis = { now }
            let before = engine.store.state.audit.count
            _ = await manualStatus()
            XCTAssertEqual(rows(key).map { $0.state }, [.fired], "過ぎた後=\(passed)")
            XCTAssertEqual(center.submitted.count, submitted, "通知を出し直した")
            XCTAssertEqual(engine.store.state.scheduled["tm:stopped"]?.state, .dismissed, "止めたアラームが巻き添えになった")
            let types = engine.store.state.audit.dropFirst(before).map { $0.type }
            XCTAssertFalse(types.contains("RESERVATION_LOST") || types.contains("RECOVER"))
            XCTAssertEqual(types.filter { $0 == "DISMISS_OFFAPP" }.count, 1, "通知の回まで止めた扱いにした")

            engine.store.removeScheduled("ev:\(key):b0")
            engine.store.removeScheduled("tm:stopped")
            fake.refusesCancel = false
        }
    }

    /// 取り消しを頼んだアラームは後から消えうるので、アラームに戻したら入れ直す
    func testAlarmChosenAgainWhileTheCancelIsPendingIsBookedAnew() async {
        let key = addEvent(.alarm)
        _ = await manualStatus()
        fake.refusesCancel = true
        _ = await change(key, to: .notify)
        fake.whileUnreserved = { [fake] in fake?.booked = [] }
        let reflected = await change(key, to: .alarm)
        XCTAssertTrue(reflected)
        XCTAssertEqual(fake.booked, ["ev:\(key):b0"])
        XCTAssertEqual(center.pending, [])
        XCTAssertEqual(rows(key).map { $0.state }, [.pending])
        XCTAssertEqual(rows(key).map { $0.cancelRequested }, [nil])
        XCTAssertFalse(engine.store.state.audit.contains { $0.type == "RECOVER" }, "自分で取り消した予約を、失ったと数えない")
    }

    /// 通知を待つ間に時刻が過ぎた回。OS は過去の時刻のアラームも通知も受け持てない
    func testRowsThatPassWhileWaitingAreBookedFromTheCurrentTime() async {
        let key = addEvent(.alarm)
        _ = await manualStatus()
        var time = Engine.nowMillis
        engine.clockMillis = { time }
        let soon = CalendarEventDTO(id: "e2", calendarId: "c1", title: "朝会", startMillis: time + 10_000, endMillis: time + 3_600_000, allDay: false)
        calendar.eventsToReturn.append(soon)
        engine.store.updateOverride(instanceKey: soon.instanceKey) { $0.action = EventAction.notify.rawValue }
        for (id, at) in [("tm:due", time - 10_000), ("tm:soon", time + 10_000)] {
            engine.store.putScheduled(ScheduledRecord(
                instance: AlarmInstanceDTO(id: id, triggerAtMillis: at, title: id, kind: "TIMER"), state: .pending))
        }
        let first = CalendarEventDTO(id: "e3", calendarId: "c1", title: "体操", startMillis: time + 8_000, endMillis: time + 3_600_000, allDay: false)
        calendar.eventsToReturn.append(first)
        engine.store.updateOverride(instanceKey: first.instanceKey) { $0.action = EventAction.notify.rawValue }
        center.afterSubmit = { if $0.identifier == "notify-ev:\(first.instanceKey):b0" { time += 20_000 } }
        _ = await change(key, to: .notify)
        XCTAssertGreaterThan(fake.bookedAtMillis["tm:due"] ?? 0, time)
        XCTAssertGreaterThan(fake.bookedAtMillis["tm:soon"] ?? 0, time)
        let request = center.submitted.last { $0.identifier == "notify-ev:\(soon.instanceKey):b0" }
        XCTAssertNotNil(request)
        XCTAssertNil(request?.trigger, "過ぎた時刻で頼むと届かない")
    }

    /// 通知を渡している間に鳴り始めたアラームは、アプリへの知らせがまだ届いていなくても止めない
    func testAlarmThatStartsRingingWhileSwitchingIsNotStopped() async {
        let key = addEvent(.alarm)
        _ = await manualStatus()
        let id = "ev:\(key):b0"
        center.whileListing = { [center, fake] in
            if center?.pending.contains("notify-\(id)") == true { fake?.ringing = [id] }
        }
        _ = await change(key, to: .notify)
        XCTAssertEqual(fake.ringing, [id])
        XCTAssertEqual(fake.booked, [id])
        XCTAssertEqual(rows(key).map { $0.instance.delivery }, [EventAction.alarm.rawValue])
        XCTAssertEqual(center.pending, [], "鳴っているのに通知も届く")
    }

    /// OS の予約は64件まで。受け付けたと返した後に、遠い通知を黙って捨てる
    func testAlarmStaysWhenTheSystemDropsTheNotification() async {
        let key = addEvent(.alarm)
        _ = await manualStatus()
        center.whileListing = { [center] in center?.pending.removeAll { $0.hasPrefix("notify-") } }
        let reflected = await change(key, to: .notify)
        XCTAssertFalse(reflected)
        XCTAssertEqual(fake.booked, ["ev:\(key):b0"])
        XCTAssertEqual(rows(key).map { $0.state }, [.pending])
        let waiting = await manualStatus()
        XCTAssertEqual(waiting.phase, .done, "断られたのではなく、枠を待っている")
        center.whileListing = nil
        let accepted = await change(key, to: .notify)
        XCTAssertTrue(accepted)
        XCTAssertEqual(fake.booked, [])
    }

    /// 先にアラームを消した後で早い通知を入れると、OS は入れたばかりの遠い通知を捨て、その回は何も鳴らない
    func testSwitchedAlarmIsNotLostToAnEarlierNotificationOfTheSameResync() async throws {
        for earlierWasAlarm in [false, true] {
            let key = addEvent(.alarm)
            let id = "ev:\(key):b0"
            _ = await manualStatus()
            center.pending = (0..<63).map { "other-\($0)" }
            center.afterSubmit = { [center] _ in
                guard let center, center.pending.count > 64 else { return }
                center.pending.removeAll { $0 == "notify-\(id)" }
            }
            let start = try XCTUnwrap(calendar.eventsToReturn.first).startMillis - 3_600_000
            let earlier = CalendarEventDTO(id: "e0", calendarId: "c1", title: "朝会", startMillis: start, endMillis: start + 60_000, allDay: false)
            calendar.eventsToReturn.append(earlier)
            if earlierWasAlarm { _ = await manualStatus() }
            engine.store.updateOverride(instanceKey: earlier.instanceKey) { $0.action = EventAction.notify.rawValue }
            _ = await change(key, to: .notify)
            XCTAssertTrue(center.pending.contains("notify-ev:\(earlier.instanceKey):b0"))
            XCTAssertTrue(center.pending.contains("notify-\(id)") || fake.booked.contains(id), "通知もアラームも無い")

            center.afterSubmit = nil
            center.pending = []
            for row in engine.store.state.scheduled.keys { engine.store.removeScheduled(row) }
            engine.store.removeOverride(instanceKey: earlier.instanceKey)
            fake.booked = []
        }
    }

    /// 一覧を取れない時は、通知が入ったと確かめられない。鳴る方を残し、通知は下げる
    func testAlarmStaysWhenTheListCannotBeRead() async {
        let key = addEvent(.alarm)
        _ = await manualStatus()
        center.hidesPending = true
        let reflected = await change(key, to: .notify)
        XCTAssertFalse(reflected)
        XCTAssertEqual(fake.booked, ["ev:\(key):b0"])
        XCTAssertEqual(center.pending, [])
    }

    /// 通知のみに変えて空いた枠は、その予定より早い枠待ちが同じ回で使う
    func testSlotFreedByANotificationIsUsedInTheSameResync() async {
        let key = addEvent(.alarm)
        for i in 1..<NotificationScheduler.maxCapacity { addTimer("tm:\(i)") }
        _ = await manualStatus()
        XCTAssertEqual(fake.booked.count, NotificationScheduler.maxCapacity)
        addTimer("tm:late")
        _ = await manualStatus()
        XCTAssertFalse(fake.booked.contains("tm:late"))
        XCTAssertEqual(engine.store.state.capacityWait?.count, 1)

        let reflected = await change(key, to: .notify)
        XCTAssertTrue(reflected)
        XCTAssertTrue(fake.booked.contains("tm:late"))
        XCTAssertEqual(fake.booked.count, NotificationScheduler.maxCapacity)
        XCTAssertNil(engine.store.state.capacityWait)
    }

    /// iOS 26 未満はアラームも通知で鳴らす。識別子が違うので、片方を消してもう片方が残る
    func testActionChangesOnTheNotificationPath() async {
        engine = Engine(scheduler: NotificationScheduler(port: center), store: Store(fileURL: storeURL), notifications: center,
                        calendar: calendar)
        let key = addEvent(.notify)
        _ = await manualStatus()
        for (action, expected) in [(EventAction.alarm, ["ev:\(key):b0"]), (.notify, ["notify-ev:\(key):b0"]), (.mute, []),
                                   (.notify, ["notify-ev:\(key):b0"])] {
            let reflected = await change(key, to: action)
            XCTAssertTrue(reflected)
            XCTAssertEqual(center.pending, expected, action.rawValue)
        }
    }

    /// 前の版は、断られた通知の行も受け付けた物として残していた
    private func addOldRefusedNotification() throws -> (key: String, startMillis: Int64) {
        let key = addEvent(.notify)
        let start = try XCTUnwrap(calendar.eventsToReturn.first).startMillis
        engine.store.putScheduled(ScheduledRecord(
            instance: AlarmInstanceDTO(id: "ev:\(key):b0", triggerAtMillis: start, title: "会議", kind: "EVENT",
                                       delivery: EventAction.notify.rawValue),
            state: .fired))
        return (key, start)
    }

    func testNotificationMissingFromTheSystemIsBookedOnce() async throws {
        let key = try addOldRefusedNotification().key
        for _ in 0..<2 { _ = await manualStatus() }
        XCTAssertEqual(center.submitted.map { $0.identifier }, ["notify-ev:\(key):b0"])

        // NOTE: 一覧を取れない時は空で返る。入れ直しても、同じ識別子なので OS の予約は1つのまま
        center.hidesPending = true
        _ = await manualStatus()
        XCTAssertEqual(center.submitted.count, 2)
        XCTAssertEqual(center.pending, ["notify-ev:\(key):b0"])
    }

    /// 再同期の途中で届いた通知は、始まりの時刻より先の行なのに一覧に無い
    func testNotificationDeliveredDuringTheResyncIsNotSentAgain() async throws {
        let (key, start) = try addOldRefusedNotification()
        var listed = false
        center.whileListing = { listed = true }
        engine.clockMillis = { listed ? start + 500 : start - 2_000 }
        _ = await manualStatus()
        XCTAssertTrue(listed)
        XCTAssertEqual(center.submitted.count, 0)
        XCTAssertEqual(rows(key).map { $0.state }, [.fired])
    }

    /// アラームに変えた回が、待つ間に通知として届いた。前の時刻のまま見ると、もう1度アラームで鳴る
    func testNotificationDeliveredWhileTurningIntoAlarmDoesNotRingAgain() async throws {
        let key = addEvent(.notify)
        _ = await manualStatus()
        let at = try XCTUnwrap(rows(key).first?.instance.triggerAtMillis)
        engine.clockMillis = { at - 2_000 }
        center.whileListing = { [center, engine] in
            center?.pending = []
            engine?.clockMillis = { at + 500 }
        }
        _ = await change(key, to: .alarm)
        XCTAssertEqual(fake.booked, [])
        XCTAssertEqual(rows(key).map { $0.state }, [.fired])
    }

    /// カレンダーを読めない回は予定が1つも出ない。予定が消えたと取り違えると、通知のみの予定だけ鳴らなくなる
    func testNotificationsStayWhileTheCalendarCannotBeRead() async {
        let key = addEvent(.notify)
        _ = await manualStatus()
        for granted in [false, false, true] {
            calendar.authorizationGranted = granted
            _ = await manualStatus()
            XCTAssertEqual(center.pending, ["notify-ev:\(key):b0"])
            XCTAssertEqual(rows(key).map { $0.state }, [.fired])
        }
        XCTAssertEqual(center.submitted.count, 1)
    }

    /// 届いた後に端末の時計を戻すと、行の時刻はまた先になる
    func testDeliveredNotificationIsNotSentAgainAfterTheClockGoesBack() async throws {
        let (key, start) = try addOldRefusedNotification()
        center.deliveredList = [("notify-ev:\(key):b0", start)]
        _ = await manualStatus()
        XCTAssertEqual(center.submitted.count, 0)
    }

    /// OS の予約は64件まで。あふれて捨てられた通知を毎回入れ直すと、そのたびに「更新しました」になる
    func testFullSystemListIsNotRefilledEveryTime() async throws {
        _ = try addOldRefusedNotification()
        center.pending = (0..<64).map { "other-\($0)" }
        let status = await manualStatus()
        XCTAssertFalse(status.changed)
        XCTAssertEqual(center.submitted.count, 0)
    }

    /// 記録は50件まで。断られた件数だけ書くと、ほかの記録が押し出される
    func testRefusedNotificationsLeaveOneRecordPerResync() async {
        let start = Engine.nowMillis + 3 * 3_600_000
        calendar.eventsToReturn = (0..<3).map {
            CalendarEventDTO(id: "e\($0)", calendarId: "c1", title: "会議", startMillis: start, endMillis: start + 3_600_000, allDay: false, recurring: false)
        }
        for event in calendar.eventsToReturn {
            engine.store.updateOverride(instanceKey: event.instanceKey) { $0.action = EventAction.notify.rawValue }
        }
        center.submitError = UNError(.notificationsNotAllowed)
        _ = await manualStatus()
        let errors = engine.store.state.audit.filter { $0.type == "SCHEDULE_ERR" }.map { $0.detail }
        XCTAssertEqual(errors.count, 1)
        XCTAssertTrue(errors.first?.hasPrefix("通知のみ 3件: ") == true, errors.first ?? "")
    }

    /// 枠待ちの予定はまだ予約されていない。反映できたと言うと、鳴ると思い込ませる
    func testEventWaitingForASlotIsNotReportedAsReflected() async {
        for i in 0..<NotificationScheduler.maxCapacity {
            engine.store.putScheduled(ScheduledRecord(
                instance: AlarmInstanceDTO(id: "tm:\(i)", triggerAtMillis: Engine.nowMillis + 3_600_000, title: "t", kind: "TIMER"),
                state: .pending))
        }
        let key = addEvent(.alarm)
        let reflected = await engine.resyncAfterEventChange(key, reason: "override")
        XCTAssertFalse(reflected)
        XCTAssertFalse(fake.booked.contains("ev:\(key):b0"))
        XCTAssertEqual(engine.store.state.capacityWait?.count, 1)
    }

    /// 許可のせいでない失敗に「許可を確かめて」と言うと、直らない所を探させる
    func testOnlyPermissionRefusalsPointToThePermission() async {
        struct Broken: Error {}
        addTimer("tm:reason")
        fake.refusesBooking = true
        let alarmDenied = await manualStatus()
        XCTAssertTrue(alarmDenied.refusedForPermission)
        fake.refusal = Broken()
        let alarmBroken = await manualStatus()
        XCTAssertEqual(alarmBroken.phase, .refused)
        XCTAssertFalse(alarmBroken.refusedForPermission)
        fake.refusesBooking = false

        _ = addEvent(.notify)
        center.submitError = UNError(.notificationsNotAllowed)
        let notifyDenied = await manualStatus()
        XCTAssertTrue(notifyDenied.refusedForPermission)
        center.submitError = Broken()
        let notifyBroken = await manualStatus()
        XCTAssertEqual(notifyBroken.phase, .refused)
        XCTAssertFalse(notifyBroken.refusedForPermission)
        center.submitError = nil
        let recovered = await manualStatus()
        XCTAssertEqual(recovered.phase, .done)
    }

    /// 準備完了のシートの「10秒後に鳴らしてみる」も、断られたら黙って閉じない
    func testRefusedTestFromTheReadySheetIsTold() async {
        let asker = PermissionAsker()
        let toast = ToastCenter()
        asker.showReady = true
        fake.refusesBooking = true
        await asker.ringTest(engine: engine, toast: toast)
        XCTAssertFalse(asker.showReady)
        XCTAssertEqual(toast.text, String(localized: TestRingButton.refusedMessage))

        // 許可のせいでない時に許可を確かめさせると、直らない所を探し続ける
        struct Broken: Error {}
        fake.refusal = Broken()
        await asker.ringTest(engine: engine, toast: toast)
        XCTAssertEqual(toast.text, String(localized: TestRingButton.failedMessage))

        toast.dismiss()
        asker.showReady = true
        fake.refusesBooking = false
        await asker.ringTest(engine: engine, toast: toast)
        XCTAssertFalse(asker.showReady)
        XCTAssertNil(toast.text)
        XCTAssertEqual(fake.booked.filter { $0.hasPrefix("tm:") }.count, 1)
    }

    func testCancellationAloneCountsAsAChange() async {
        _ = addEvent(.alarm)
        _ = await manualStatus()
        XCTAssertEqual(fake.booked.count, 1)
        calendar.eventsToReturn = []
        let cancelled = await manualStatus()
        XCTAssertEqual(cancelled.phase, .done)
        XCTAssertTrue(cancelled.changed)
        XCTAssertEqual(fake.booked.count, 0)
    }

    /// 順番を待つ間に自動の再同期が予約を変えると、手動の回自身は何も変えない
    func testChangeMadeWhileWaitingInTheQueueIsCounted() async throws {
        addTimer("tm:overlap")
        fake.holdsBooking = true
        let automatic = Task { await engine.resync(reason: "automatic") }
        for _ in 0..<2_000 where !fake.isHolding { try await Task.sleep(nanoseconds: 1_000_000) }
        XCTAssertTrue(fake.isHolding)
        let manual = Task { await manualStatus() }
        try await Task.sleep(nanoseconds: 50_000_000)
        fake.holdsBooking = false
        _ = await automatic.value
        let status = await manual.value
        XCTAssertEqual(status.phase, .done)
        XCTAssertTrue(status.changed)
    }

    /// 時計のずれでやり直す前の試行が消した通知も数える
    func testChangeMadeByAStaleAttemptIsCounted() async {
        center.pending = ["notify-ev:gone"]
        var jumped = false
        engine.clockMillis = { [center] in
            guard center?.removed.isEmpty == false, !jumped else { return Engine.nowMillis }
            jumped = true
            return Engine.nowMillis + 60_000
        }
        let status = await manualStatus()
        XCTAssertTrue(jumped)
        XCTAssertEqual(status.phase, .done)
        XCTAssertTrue(status.changed)
    }

    /// 予定を読めない・予約を断られた・保存を書けなかった回を成功と記録すると、診断の「最後に裏で取り込んだ」が嘘になる。
    /// OS には、保存を書けなかった回だけを失敗と返す
    func testRunThatDidNotTakeEffectIsNotRecordedAsFinished() async throws {
        calendar.authorizationGranted = false
        await expectFailedRun("calendar", reportedToOS: true)
        calendar.authorizationGranted = true

        addTimer("tm:bg-refused")
        fake.refusesBooking = true
        await expectFailedRun("refused", reportedToOS: true)
        fake.refusesBooking = false

        try FileManager.default.setAttributes([.posixPermissions: 0o555], ofItemAtPath: dir.path)
        await expectFailedRun("save", reportedToOS: false)
        calendar.authorizationGranted = false
        await expectFailedRun("save", reportedToOS: false)
        calendar.authorizationGranted = true
        XCTAssertNil(DiagnosisPlan.lastBackgroundRun(log.entries))

        try FileManager.default.setAttributes([.posixPermissions: 0o755], ofItemAtPath: dir.path)
        let succeeded = await BackgroundResync.resyncAndRecord(kind: .refresh, engine: engine, log: log, isExpired: { false })
        XCTAssertTrue(succeeded)
        XCTAssertEqual(log.entries.last?.finished, true)
    }

    private func expectFailedRun(_ reason: String, reportedToOS expected: Bool, file: StaticString = #filePath, line: UInt = #line) async {
        let succeeded = await BackgroundResync.resyncAndRecord(kind: .refresh, engine: engine, log: log, isExpired: { false })
        XCTAssertEqual(succeeded, expected, reason, file: file, line: line)
        XCTAssertEqual(log.entries.last?.failure, reason, file: file, line: line)
        XCTAssertEqual(log.entries.last?.finished, false, file: file, line: line)
    }

    /// 裏の受け口は、画面がまだ無くてもアプリで1つの Engine を、ディスクの最新にして使う。
    /// 別に作ると、後から開いた画面の側が古い写しで保存を上書きする
    func testRunUsesTheSharedEngineEvenWithoutAScreen() {
        engine.store.flush()
        let other = Store(fileURL: storeURL)
        other.setDefaultSnooze(45)
        other.flush()
        Engine.sharedIfMade = engine
        defer { Engine.sharedIfMade = nil }
        XCTAssertNil(NotificationPresenter.shared.engine, "試験の前提: 画面は無い")
        let made = Engine.appEngineCount

        XCTAssertTrue(BackgroundResync.engineForRun() === engine)
        XCTAssertTrue(BackgroundResync.engineForRun() === Engine.shared)
        XCTAssertEqual(engine.store.state.defaultSnoozeMinutes, 45)
        XCTAssertEqual(Engine.appEngineCount, made, "受け口が別の Engine を作った")
    }

    /// 次の回の投入が先、保存を書き切ってから完了
    func testNextRunIsSubmittedFirstAndCompletionComesAfterTheSave() async {
        for kind in BackgroundResync.Kind.allCases {
            let probe = BackgroundTaskProbe()
            addTimer("tm:bg-\(kind.rawValue)")
            fake.whileBooking = { probe.add("book") }

            await handle(kind, probe)

            XCTAssertEqual(probe.events, ["submit \(kind.rawValue)", "book", "complete true saved=true"])
        }
        XCTAssertEqual(log.entries.map { $0.finished }, [true, true])
    }

    /// 打ち切りは完了を1回だけ返し、途中の予約は最後まで入れる
    func testExpirationCompletesOnceAndKeepsBookingTheRest() async {
        let probe = BackgroundTaskProbe()
        let ids: Set<String> = ["tm:bg-a", "tm:bg-b", "tm:bg-c"]
        for id in ids { addTimer(id) }
        fake.whileBooking = { probe.expire?() }

        await handle(.refresh, probe)

        XCTAssertEqual(probe.events, ["submit refresh", "complete false saved=false"])
        XCTAssertEqual(fake.booked, ids)
        XCTAssertTrue(ids.allSatisfy { engine.store.state.scheduled[$0]?.alarmKitId != nil })
        XCTAssertEqual(log.entries.map { $0.finished }, [false])
        XCTAssertEqual(engine.store.savedState()?.scheduled.count, 3)
    }
}
