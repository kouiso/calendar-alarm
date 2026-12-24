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

    private func resynced(_ engine: Engine) -> Bool {
        engine.store.state.audit.contains { $0.type == "RESYNC" && $0.detail.hasPrefix("default:") }
    }
}
