import UserNotifications
import XCTest
@testable import iosApp

private final class LastImportFakeCalendar: CalendarReading {
    var authorizationGranted = true
    func calendars() -> [CalendarSource] { [] }
    var eventsToReturn: [CalendarEventDTO] = []
    func events(from start: Date, to end: Date) -> [CalendarEventDTO] { eventsToReturn }
}

/// 最後に予定を取り込んだ時刻を残し、画面とウィジェットに出す (#262)
@MainActor
final class LastImportTests: XCTestCase {
    private var storeURL: URL!

    override func setUp() async throws {
        storeURL = FileManager.default.temporaryDirectory.appendingPathComponent("last-import-\(UUID().uuidString).json")
    }

    override func tearDown() async throws {
        try? FileManager.default.removeItem(at: storeURL)
    }

    private func stamp(_ at: String, now: String, locale: String = "ja_JP", zone: String = "Asia/Tokyo") throws -> String {
        let iso = ISO8601DateFormatter()
        let (date, today) = (try XCTUnwrap(iso.date(from: at)), try XCTUnwrap(iso.date(from: now)))
        return DateText.stamp(millis: Int64(date.timeIntervalSince1970 * 1000), nowMillis: Int64(today.timeIntervalSince1970 * 1000),
                              locale: Locale(identifier: locale), timeZone: try XCTUnwrap(TimeZone(identifier: zone)))
    }

    func testStampShowsTheDateOnlyOnAnotherDay() throws {
        XCTAssertEqual(try stamp("2026-11-16T08:12:00+09:00", now: "2026-11-16T20:00:00+09:00"), "8:12")
        XCTAssertEqual(try stamp("2026-11-15T08:12:00+09:00", now: "2026-11-16T20:00:00+09:00"), "11/15 8:12")
        // 同じ2つの時刻でも、端末の時間帯で「今日」かどうかが変わる
        XCTAssertEqual(try stamp("2026-11-15T14:30:00Z", now: "2026-11-15T15:10:00Z"), "11/15 23:30")
        XCTAssertEqual(try stamp("2026-11-15T14:30:00Z", now: "2026-11-15T15:10:00Z", zone: "UTC"), "14:30")
        XCTAssertEqual(try stamp("2026-11-16T08:12:00+09:00", now: "2026-11-16T20:00:00+09:00", locale: "en_US"), "8:12\u{00a0}AM")
    }

    func testStoreFromAnOlderVersionHasNoImportTime() throws {
        XCTAssertNil(try JSONDecoder().decode(Store.Persisted.self, from: Data("{}".utf8)).lastImportedAtMillis)
    }

    func testImportTimeSurvivesSaving() throws {
        let store = Store(fileURL: storeURL)
        store.setLastEvents([], importedAtMillis: 123)
        XCTAssertTrue(store.flush())
        XCTAssertEqual(Store(fileURL: storeURL).state.lastImportedAtMillis, 123)
    }

    func testWidgetGetsTheImportTimeEvenWithoutAnAlarm() {
        XCTAssertEqual(Store.widgetPayload(next: nil, importedAtMillis: 123) as? [String: Int64], ["importedAtMillis": 123])
        XCTAssertTrue(Store.widgetPayload(next: nil, importedAtMillis: nil).isEmpty)
    }

    func testResyncStampsTheTimeOnlyWhenTheCalendarIsReadable() async {
        let calendar = LastImportFakeCalendar()
        let store = Store(fileURL: storeURL)
        let engine = Engine(scheduler: FakeScheduler(), store: store, notifications: FakeNotificationCenter(), calendar: calendar)
        engine.clockMillis = { 1_800_000_000_000 }
        await engine.resync(reason: "test")
        XCTAssertEqual(store.state.lastImportedAtMillis, 1_800_000_000_000)

        calendar.authorizationGranted = false
        engine.clockMillis = { 1_800_000_060_000 }
        await engine.resync(reason: "test")
        XCTAssertEqual(store.state.lastImportedAtMillis, 1_800_000_000_000)
    }

    func testReminderIsSetADayAfterTheImport() throws {
        let request = Engine.importReminder(importedAtMillis: 1_800_000_000_000)
        let trigger = try XCTUnwrap(request.trigger as? UNCalendarNotificationTrigger)
        XCTAssertFalse(trigger.repeats)
        XCTAssertEqual(Calendar.current.date(from: trigger.dateComponents), Date(timeIntervalSince1970: 1_800_086_400))
        XCTAssertEqual(request.content.title, "Events aren't being imported")
        XCTAssertNil(request.content.sound)
    }

    func testEveryImportSetsTheReminderAgainAndClearsTheOldOne() async {
        let calendar = LastImportFakeCalendar()
        let center = FakeNotificationCenter()
        let engine = Engine(scheduler: FakeScheduler(), store: Store(fileURL: storeURL), notifications: center, calendar: calendar)
        await engine.resync(reason: "test")
        await engine.resync(reason: "test")
        XCTAssertEqual(center.added, [Engine.importReminderId, Engine.importReminderId])
        XCTAssertEqual(center.removedDelivered, [Engine.importReminderId, Engine.importReminderId])

        // 読めなかった回は、前の取り込みから数えた知らせを残す
        calendar.authorizationGranted = false
        await engine.resync(reason: "test")
        XCTAssertEqual(center.added.count, 2)
        XCTAssertFalse(center.removed.contains(Engine.importReminderId))
    }

    func testReminderGivesWayWhenTheSystemListIsFull() async {
        let center = FakeNotificationCenter()
        center.pending = (0..<64).map { "other-\($0)" }
        let engine = Engine(scheduler: FakeScheduler(), store: Store(fileURL: storeURL), notifications: center, calendar: LastImportFakeCalendar())
        await engine.resync(reason: "test")
        XCTAssertFalse(center.added.contains(Engine.importReminderId))
        XCTAssertTrue(center.removed.contains(Engine.importReminderId))
    }

    /// 知らせは24時間後なので、それより遠い予定の通知が先に捨てられる
    func testReminderNeverPushesOutAnEventNotification() async {
        let center = FakeNotificationCenter()
        center.keepsNearest64 = true
        let calendar = LastImportFakeCalendar()
        let store = Store(fileURL: storeURL)
        let engine = Engine(scheduler: FakeScheduler(), store: store, notifications: center, calendar: calendar)
        await engine.resync(reason: "test")
        XCTAssertEqual(center.pending, [Engine.importReminderId], "試験の前提: 知らせが先に入っている")

        let first = Engine.nowMillis + 30 * 3_600_000
        func events(_ count: Int) -> [CalendarEventDTO] {
            (0..<count).map {
                let start = first + Int64($0) * 600_000
                return CalendarEventDTO(id: "e\($0)", calendarId: "c1", title: "会議", startMillis: start, endMillis: start + 600_000, allDay: false)
            }
        }
        for count in [64, 63, 64] {
            calendar.eventsToReturn = events(count)
            for event in calendar.eventsToReturn {
                store.updateOverride(instanceKey: event.instanceKey) { $0.action = EventAction.notify.rawValue }
            }
            await engine.resync(reason: "test")
            XCTAssertEqual(center.pending.filter { $0.hasPrefix("notify-") }.count, count)
            XCTAssertEqual(center.pending.contains(Engine.importReminderId), count < 64)
        }
    }

    /// 入れたばかりの予定の通知が一覧に載る前でも、その分の枠を知らせに使わない
    func testReminderCountsNotificationsNotYetListed() async {
        let center = FakeNotificationCenter()
        center.pending = (0..<63).map { "other-\($0)" }
        center.listsLate = true
        let calendar = LastImportFakeCalendar()
        let store = Store(fileURL: storeURL)
        let engine = Engine(scheduler: FakeScheduler(), store: store, notifications: center, calendar: calendar)
        let start = Engine.nowMillis + 30 * 3_600_000
        let event = CalendarEventDTO(id: "e", calendarId: "c1", title: "会議", startMillis: start, endMillis: start + 600_000, allDay: false)
        calendar.eventsToReturn = [event]
        store.updateOverride(instanceKey: event.instanceKey) { $0.action = EventAction.notify.rawValue }
        await engine.resync(reason: "test")
        XCTAssertEqual(center.submitted.map { $0.identifier }, ["notify-ev:\(event.instanceKey):b0"])
        XCTAssertFalse(center.added.contains(Engine.importReminderId))
    }

    /// 捨てられた予定の通知は、知らせが最後の1枠を使っていても入れ直す
    func testLostNotificationIsBookedAgainWhileTheReminderHoldsTheLastSlot() async {
        let center = FakeNotificationCenter()
        center.keepsNearest64 = true
        let calendar = LastImportFakeCalendar()
        let store = Store(fileURL: storeURL)
        let engine = Engine(scheduler: FakeScheduler(), store: store, notifications: center, calendar: calendar)
        let start = Engine.nowMillis + 30 * 3_600_000
        let event = CalendarEventDTO(id: "e", calendarId: "c1", title: "会議", startMillis: start, endMillis: start + 600_000, allDay: false)
        calendar.eventsToReturn = [event]
        store.updateOverride(instanceKey: event.instanceKey) { $0.action = EventAction.notify.rawValue }
        await engine.resync(reason: "test")
        center.pending = (0..<63).map { "other-\($0)" } + [Engine.importReminderId]
        await engine.resync(reason: "test")
        XCTAssertTrue(center.pending.contains("notify-ev:\(event.instanceKey):b0"))
        XCTAssertFalse(center.pending.contains(Engine.importReminderId))
    }
}
