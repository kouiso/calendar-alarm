import XCTest
import SwiftUI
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
    /// この回数だけ断った後に開く。nil は locked を変えるまで断り続ける
    var refusalsLeft: Int?

    func read(_ url: URL) throws -> Data {
        if let left = refusalsLeft {
            locked = left > 0
            refusalsLeft = max(left - 1, 0)
        }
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
        store.addExtraReminderOffset(30)
        store.removeExtraReminderOffset(30)
        store.setAccountSetting("acc", AccountSettingDTO())
        store.setCalendarRule("c1", AlarmRuleDTO())
        store.setCalendarMinutes("c1", 10)
        store.setTitleCodes(TitleCodeSettings())

        XCTAssertEqual(reasons, [
            "default", "follow calendar", "default", "mute all", "default action", "default action",
            "invite filter", "event type filter", "event type filter", "free events", "import reminders",
            "common reminders", "common reminders", "account setting", "cal pref", "cal pref", "title codes",
        ])
    }

    func testNonScheduleSettingsDoNotNotify() {
        let store = Store(fileURL: storeURL)
        var reasons: [String] = []
        store.onScheduleSettingsChanged = { reasons.append($0) }

        store.setThemeId("ocean")
        store.setWeatherEnabled(false)
        store.setShowWeekNumbers(true)
        store.toggleSnoozePreset(45)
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

    /// 読めただけでは保存データに触らない。書けなかった記録は、読み直しを挟んでも次の保存に1回だけ載せる
    func testReadingAfterUnlockDoesNotRewriteTheFile() throws {
        let before = try placeSavedData(timer: "tm:unread-test")
        let file = LockedFile()
        let store = Store(fileURL: storeURL, read: file.read)
        store.setThemeId("ocean")

        file.locked = false
        XCTAssertTrue(store.loadIfUnread())
        store.reload()
        store.flush()
        XCTAssertEqual(try Data(contentsOf: storeURL), before, "読んだだけで保存データを書き直した")

        store.setShowWeekNumbers(true)
        store.setWeatherEnabled(false)
        let state = try XCTUnwrap(store.savedState())
        XCTAssertEqual(state.audit.filter { $0.type == "STORE_UNREAD" }.count, 1)
    }

    /// 変更の途中で本物を読めた時、読む前の空の値から作った一覧で本物を上書きしない
    func testChangeThatFirstReadsTheFileKeepsTheOtherSavedValues() throws {
        let saved = Store(fileURL: storeURL)
        saved.mutate {
            $0.eventTypeFilter.absence.toggle()
            $0.extraReminderOffsets = [10, 60]
            $0.timerPresets = [TimerPresetDTO(label: "saved", seconds: 90)]
        }
        saved.flush()
        let absence = saved.state.eventTypeFilter.absence
        let birthday = saved.state.eventTypeFilter.birthday
        func change(_ f: (Store) -> Void) throws -> Store.Persisted {
            let file = LockedFile()
            let store = Store(fileURL: storeURL, read: file.read)
            file.locked = false
            f(store)
            return try XCTUnwrap(store.savedState())
        }

        let toggled = try change { $0.toggleEventType(.birthday) }.eventTypeFilter
        XCTAssertEqual(toggled.birthday, !birthday)
        XCTAssertEqual(toggled.absence, absence)
        XCTAssertEqual(try change { $0.addExtraReminderOffset(30) }.extraReminderOffsets, [10, 30, 60])
        XCTAssertEqual(try change { $0.removeExtraReminderOffset(10) }.extraReminderOffsets, [30, 60])
        XCTAssertEqual(try change { $0.addTimerPreset(TimerPresetDTO(label: "new", seconds: 60)) }.timerPresets.map { $0.label },
                       ["saved", "new"])
        XCTAssertEqual(try change { $0.removeTimerPreset(TimerPresetDTO(label: "saved", seconds: 90)) }.timerPresets.map { $0.label },
                       ["new"])
    }

    /// 空の状態で決めた番号は、本物の別のアラームの番号と重なる。その番号で本物の行を消さない
    func testAlarmSavedWhileUnreadDoesNotEraseRowsOfTheRealAlarm() throws {
        let saved = Store(fileURL: storeURL)
        let realId = saved.upsertAlarm(StandaloneAlarmDTO(id: 0, hour: 7, minute: 30, label: "saved", repeatMode: "ONCE"))
        let rowId = "sa:\(realId):test"
        saved.putScheduled(ScheduledRecord(
            instance: AlarmInstanceDTO(id: rowId, triggerAtMillis: Engine.nowMillis - 60_000, title: "saved",
                                       kind: "STANDALONE", standaloneAlarmId: realId),
            state: .dismissed, alarmKitId: nil))
        saved.flush()
        let file = LockedFile()
        let store = Store(fileURL: storeURL, read: file.read)

        // 番号を決める時は読めず、その直後から読める
        file.refusalsLeft = 1
        let id = store.upsertAlarm(StandaloneAlarmDTO(id: 0, hour: 8, minute: 0, label: "new", repeatMode: "ONCE"))
        XCTAssertEqual(id, realId, "番号が重ならないと、この試験は何も確かめない")

        XCTAssertTrue(store.loadIfUnread())
        XCTAssertEqual(store.state.scheduled[rowId]?.state, .dismissed)
        XCTAssertEqual(store.state.standaloneAlarms.map { $0.label }, ["saved"])
    }

    /// 行を残せない予約は、アプリから取り消せないまま鳴る
    func testTimerIsNotBookedWhileUnread() async throws {
        _ = try placeSavedData(timer: "tm:unread-test")
        let file = LockedFile()
        let fake = ResyncWiringFakeScheduler()
        let engine = Engine(scheduler: fake, store: Store(fileURL: storeURL, read: file.read), notifications: FakeNotificationCenter())
        engine.bootMillis = nil

        let whileUnread = await engine.scheduleTimer(durationMillis: 3_600_000, label: "test")
        XCTAssertFalse(whileUnread)
        XCTAssertEqual(fake.booked, [])

        file.locked = false
        let afterUnlock = await engine.scheduleTimer(durationMillis: 3_600_000, label: "test")
        XCTAssertTrue(afterUnlock)
        XCTAssertEqual(fake.booked.count, 1)
        XCTAssertEqual(engine.store.savedState()?.scheduled["tm:unread-test"]?.state, .pending)
    }

    /// 根元の画面は、読めない間は案内だけを出し、ロックが外れた知らせで普通の画面に替わる
    func testRootShowsOnlyTheNoticeUntilTheFileCanBeRead() async throws {
        let saved = Store(fileURL: storeURL)
        // NOTE: 普通の画面が天気を取りに行かないようにする
        saved.setWeatherEnabled(false)
        saved.setWeatherHeaderEnabled(false)
        saved.flush()
        let file = LockedFile()
        let fake = ResyncWiringFakeScheduler()
        let engine = Engine(scheduler: fake, store: Store(fileURL: storeURL, read: file.read), notifications: FakeNotificationCenter())
        engine.bootMillis = nil
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.frame = CGRect(x: 0, y: 0, width: 393, height: 852)
        window.windowLevel = .alert + 1
        window.overrideUserInterfaceStyle = .light
        defer { window.isHidden = true }

        window.rootViewController = UIHostingController(rootView: StoreUnreadView().nightFont())
        window.makeKeyAndVisible()
        try await Task.sleep(nanoseconds: 1_000_000_000)
        let notice = try pixels(of: window)

        window.rootViewController = UIHostingController(rootView: RootView()
            .environmentObject(engine).environmentObject(engine.store).environmentObject(PermissionCenter()).nightFont())
        try await Task.sleep(nanoseconds: 1_000_000_000)
        XCTAssertLessThan(differingShare(try pixels(of: window), notice), 0.001, "読めない間に、案内でない画面が出ている")

        file.locked = false
        NotificationCenter.default.post(name: UIApplication.protectedDataDidBecomeAvailableNotification, object: nil)
        let deadline = Date().addingTimeInterval(10)
        var share = 0.0
        while share < 0.01, Date() < deadline {
            try await Task.sleep(nanoseconds: 100_000_000)
            share = differingShare(try pixels(of: window), notice)
        }
        XCTAssertFalse(engine.store.isUnread)
        XCTAssertGreaterThanOrEqual(share, 0.01, "読めるようになっても案内のまま")
    }

    /// 共有されたメールの本文は、保存データを読めない間は消さずに残し、読めた後に1回だけ渡す
    func testSharedMailWaitsUntilTheSavedDataCanBeRead() throws {
        _ = try placeSavedData(timer: "tm:unread-test")
        let locked = LockedFile()
        let store = Store(fileURL: storeURL, read: locked.read)
        let mail = dir.appendingPathComponent("mail-share.txt")
        try Data("mail body".utf8).write(to: mail)
        var inbox = SharedMailInbox(file: mail)

        XCTAssertNil(inbox.opened(isUnread: store.isUnread))
        XCTAssertEqual(try String(contentsOf: mail, encoding: .utf8), "mail body", "読めない間に本文を消した")

        locked.locked = false
        XCTAssertTrue(store.loadIfUnread())
        XCTAssertEqual(inbox.becameReadable(), "mail body")
        XCTAssertFalse(FileManager.default.fileExists(atPath: mail.path))

        // 開かれていないのに、読めただけで本文を取らない
        try Data("next".utf8).write(to: mail)
        XCTAssertNil(inbox.becameReadable())
        XCTAssertEqual(inbox.opened(isUnread: store.isUnread), "next")
    }

    private func pixels(of window: UIWindow) throws -> [UInt8] {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let image = UIGraphicsImageRenderer(bounds: window.bounds, format: format).image { _ in
            window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
        }
        let cg = try XCTUnwrap(image.cgImage)
        var data = [UInt8](repeating: 0, count: cg.width * cg.height * 4)
        let context = try XCTUnwrap(CGContext(
            data: &data, width: cg.width, height: cg.height, bitsPerComponent: 8, bytesPerRow: cg.width * 4,
            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        context.draw(cg, in: CGRect(x: 0, y: 0, width: cg.width, height: cg.height))
        return data
    }

    /// 色が目に見えて違う画素の割合
    private func differingShare(_ a: [UInt8], _ b: [UInt8]) -> Double {
        guard a.count == b.count, !a.isEmpty else { return 1 }
        var differing = 0
        for i in stride(from: 0, to: a.count, by: 4)
        where (0..<3).contains(where: { abs(Int(a[i + $0]) - Int(b[i + $0])) > 24 }) { differing += 1 }
        return Double(differing) / Double(a.count / 4)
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
