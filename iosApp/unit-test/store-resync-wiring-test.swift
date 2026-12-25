import XCTest
@testable import iosApp

private final class ResyncWiringFakeScheduler: AlarmScheduler {
    var usesRealAlarms: Bool { true }
    var authorizationGranted: Bool { true }
    var authorizationUndetermined: Bool { false }
    func requestAuthorization() async {}

    var booked: Set<String> = []

    func schedule(_ inst: AlarmInstanceDTO, sound: String?) async throws -> String? {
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
}

/// ロック解除前の保存データ。ファイルはあるのに開けない。
/// ファイルの権限で作ると、root で流した時に開けてしまう
private final class LockedFile {
    var locked = true

    func read(_ url: URL) throws -> Data {
        if locked { throw CocoaError(.fileReadNoPermission) }
        return try Data(contentsOf: url)
    }
}

@MainActor
final class StoreResyncWiringTests: XCTestCase {
    private var dir: URL!
    private var storeURL: URL!
    private var savedSoundDefault: String?

    override func setUp() async throws {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("wiring-store-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        storeURL = dir.appendingPathComponent("store.json")
        // NOTE: setAlarmSound はアプリ全体の既定の音を書き換えるので、他のテストへ漏らさない
        savedSoundDefault = AlarmSoundLibrary.currentDefault
    }

    override func tearDown() async throws {
        AlarmSoundLibrary.currentDefault = savedSoundDefault
        try? FileManager.default.removeItem(at: dir)
    }

    func testEveryScheduleSettingNotifiesOnceWithItsReason() {
        let store = Store(fileURL: storeURL)
        var reasons: [String] = []
        store.onScheduleSettingsChanged = { reasons.append($0) }

        store.setDefaultMinutes(15)
        store.setFollowCalendarReminders(true)
        store.setDefaultSnooze(5)
        store.setMuteAll(true)
        store.setDefaultStartAction(.notify)
        store.setDefaultReminderAction(.notify)
        store.toggleInviteStatus(.tentative)
        store.toggleEventType(.birthday)
        store.setEventTypeFilter(EventTypeFilter())
        store.setRingFree(false)
        store.setImportEventReminders(false)
        store.setExtraReminderOffsets([30])
        store.setAccountSetting("acc", AccountSettingDTO())
        store.setCalendarRule("c1", AlarmRuleDTO())
        store.setCalendarMinutes("c1", 10)
        store.setTitleCodes(TitleCodeSettings())

        XCTAssertEqual(reasons, [
            "default", "follow calendar", "default", "mute all", "default action", "default action",
            "invite filter", "event type filter", "event type filter", "free events", "import reminders",
            "common reminders", "account setting", "cal pref", "cal pref", "title codes",
        ])
    }

    func testNonScheduleSettingsDoNotNotify() {
        let store = Store(fileURL: storeURL)
        var reasons: [String] = []
        store.onScheduleSettingsChanged = { reasons.append($0) }

        store.setThemeId("ocean")
        store.setWeatherEnabled(false)
        store.setShowWeekNumbers(true)
        store.toggleSnoozePreset(20)
        store.setAlarmSound(file: "wiring-test.caf", label: "wiring-test")

        XCTAssertEqual(reasons, [])
    }

    func testChangingDefaultMinutesReschedulesWithoutCallingResync() async throws {
        let fake = ResyncWiringFakeScheduler()
        let engine = Engine(scheduler: fake, store: Store(fileURL: storeURL), notifications: FakeNotificationCenter())
        engine.bootMillis = nil
        let id = "tm:wiring-test"
        fake.booked = [id]
        engine.store.putScheduled(ScheduledRecord(
            instance: AlarmInstanceDTO(id: id, triggerAtMillis: Engine.nowMillis + 2 * 3_600_000, title: id, kind: "TIMER"),
            state: .pending, alarmKitId: ReservationUUID.from(id).uuidString))

        engine.store.setDefaultMinutes(15)

        let deadline = Date().addingTimeInterval(5)
        while !resynced(engine), Date() < deadline {
            try await Task.sleep(nanoseconds: 20_000_000)
        }
        XCTAssertTrue(resynced(engine), "設定を変えても再同期が走らない")
        XCTAssertEqual(engine.store.state.scheduled[id]?.state, .pending)
    }

    // MARK: - 保存データを読めない間 (再起動後の初めてのロック解除より前)

    /// アラーム1つ・タイマー1つ・設定1つが入った保存データを置き、その中身を返す
    private func placeSavedData(timer id: String) throws -> Data {
        let saved = Store(fileURL: storeURL)
        _ = saved.upsertAlarm(StandaloneAlarmDTO(id: 0, hour: 7, minute: 30, label: "saved"))
        saved.putScheduled(ScheduledRecord(
            instance: AlarmInstanceDTO(id: id, triggerAtMillis: Engine.nowMillis + 2 * 3_600_000, title: id, kind: "TIMER"),
            state: .pending, alarmKitId: ReservationUUID.from(id).uuidString))
        saved.setDefaultMinutes(42)
        saved.flush()
        return try Data(contentsOf: storeURL)
    }

    func testResyncWhileUnreadTouchesNeitherTheFileNorReservations() async throws {
        let id = "tm:unread-test"
        let before = try placeSavedData(timer: id)
        let file = LockedFile()
        let fake = ResyncWiringFakeScheduler()
        fake.booked = [id]
        let engine = Engine(scheduler: fake, store: Store(fileURL: storeURL, read: file.read), notifications: FakeNotificationCenter())
        engine.bootMillis = nil

        let result = await engine.resync(reason: "bg")
        engine.store.flush()

        XCTAssertNil(result)
        XCTAssertTrue(engine.store.isUnread)
        XCTAssertEqual(try Data(contentsOf: storeURL), before, "読めていないのに保存データを書き換えた")
        XCTAssertEqual(fake.booked, [id])

        file.locked = false
        let next = await engine.resync(reason: "bg")

        XCTAssertNotNil(next)
        XCTAssertTrue(fake.booked.contains(id), "読めるようになった後の再同期がタイマーを取り消した")
        let state = try XCTUnwrap(engine.store.savedState())
        XCTAssertEqual(state.standaloneAlarms.map { $0.label }, ["saved"])
        XCTAssertEqual(state.defaultMinutesBefore, 42)
        XCTAssertEqual(state.scheduled[id]?.state, .pending)
    }

    /// 書けなかった事を黙って捨てない。読めるようになった後の変更は、本物の保存データに足す
    func testChangeWhileUnreadIsNotWrittenAndIsReportedOnceReadable() throws {
        let before = try placeSavedData(timer: "tm:unread-test")
        let file = LockedFile()
        let store = Store(fileURL: storeURL, read: file.read)
        let skippedAtLaunch = store.skippedSaves

        store.setThemeId("ocean")
        store.flush()

        XCTAssertEqual(try Data(contentsOf: storeURL), before)
        XCTAssertEqual(store.skippedSaves, skippedAtLaunch + 1)

        file.locked = false
        store.setShowWeekNumbers(true)

        XCTAssertFalse(store.isUnread)
        XCTAssertEqual(store.skippedSaves, 0)
        let state = try XCTUnwrap(store.savedState())
        XCTAssertTrue(state.showWeekNumbers)
        XCTAssertEqual(state.standaloneAlarms.map { $0.label }, ["saved"])
        XCTAssertEqual(state.defaultMinutesBefore, 42)
        XCTAssertTrue(state.audit.contains { $0.type == "STORE_UNREAD" })
    }

    /// 1度読めた後に読めなくなっても、手元の状態は本物なので保存を続ける
    func testLaterReadFailureKeepsSaving() throws {
        _ = try placeSavedData(timer: "tm:unread-test")
        let file = LockedFile()
        file.locked = false
        let store = Store(fileURL: storeURL, read: file.read)
        file.locked = true
        store.reload()
        XCTAssertFalse(store.isUnread)

        store.setDefaultMinutes(5)
        file.locked = false

        XCTAssertEqual(store.savedState()?.defaultMinutesBefore, 5)
        XCTAssertEqual(store.savedState()?.standaloneAlarms.count, 1)
    }

    func testFirstLaunchWithoutAFileStartsEmptyAndSaves() async throws {
        let fake = ResyncWiringFakeScheduler()
        let engine = Engine(scheduler: fake, store: Store(fileURL: storeURL), notifications: FakeNotificationCenter())
        engine.bootMillis = nil
        XCTAssertFalse(engine.store.isUnread)

        let result = await engine.resync(reason: "app start")

        XCTAssertNotNil(result)
        XCTAssertEqual(engine.store.savedState()?.audit.contains { $0.type == "RESYNC" }, true)
    }

    /// 開けるが中身が壊れている時は、読めない時と違って空から始めて書く
    func testBrokenFileIsNotTreatedAsUnread() throws {
        try Data("not json".utf8).write(to: storeURL)
        let store = Store(fileURL: storeURL)
        XCTAssertFalse(store.isUnread)

        store.setDefaultMinutes(5)

        XCTAssertEqual(store.savedState()?.defaultMinutesBefore, 5)
    }

    private func resynced(_ engine: Engine) -> Bool {
        engine.store.state.audit.contains { $0.type == "RESYNC" && $0.detail.hasPrefix("default:") }
    }
}
