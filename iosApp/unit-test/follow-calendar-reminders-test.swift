import XCTest
@testable import iosApp

/// 「カレンダーの通知どおり」(#482) の保存と、通知どおりでも選んだ何分前で鳴らすカレンダーの決め方
final class FollowCalendarRemindersTests: XCTestCase {
    func testNewStoreFollowsCalendarReminders() {
        XCTAssertTrue(Store.Persisted().followCalendarReminders)
    }

    func testOldStoreWithoutTheKeyKeepsAppMinutes() throws {
        let state = try JSONDecoder().decode(Store.Persisted.self, from: Data("{}".utf8))
        XCTAssertFalse(state.followCalendarReminders)
    }

    func testSavedChoiceSurvivesReencoding() throws {
        let data = Data(#"{"followCalendarReminders":true}"#.utf8)
        let state = try JSONDecoder().decode(Store.Persisted.self, from: data)
        let saved = try JSONDecoder().decode(Store.Persisted.self, from: JSONEncoder().encode(state))
        XCTAssertTrue(saved.followCalendarReminders)
    }

    func testAppOffsetCalendarsAreChosenCalendarsAndAccountMinutes() throws {
        var s = try JSONDecoder().decode(Store.Persisted.self, from: Data("{}".utf8))
        s.calendarMinutesChosen = ["chosen"]
        s.calendars = [
            CalendarSource(id: "chosen", name: "a", accountName: "x", color: 0, accountId: "acc-x"),
            CalendarSource(id: "by-account", name: "b", accountName: "y", color: 0, accountId: "acc-y"),
            CalendarSource(id: "plain", name: "c", accountName: "z", color: 0, accountId: "acc-z"),
        ]
        s.accountSettings = ["acc-y": AccountSettingDTO(minutesBefore: 10)]
        XCTAssertEqual(Store.appOffsetCalendarIds(s), ["chosen", "by-account"])
    }
}
