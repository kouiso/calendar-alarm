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

    // 予定一覧の鳴る／鳴らないの判定を shared `planRings` と合わせる (#482)
    private func event(reminders: [Int]) -> CalendarEventDTO {
        var e = CalendarEventDTO(id: "e", calendarId: "c", title: "t",
                                 startMillis: 1_800_000_000_000, endMillis: 1_800_003_600_000, allDay: false)
        e.calendarReminderMinutes = reminders
        return e
    }

    func testFollowWithCalendarReminderHasNoStartRing() {
        let rule = AlarmRuleDTO(startAction: EventAction.alarm.rawValue, reminderAction: EventAction.mute.rawValue)
        // カレンダーの通知 (5分前) がある予定は開始を鳴らさず、通知の動作が鳴らないなら何も鳴らない
        XCTAssertTrue(resolvedActionsMuted(event(reminders: [5]), rule, nil, TitleCodeSettings(),
                                           importReminders: false, follow: true))
        // 通知どおりでなければ、アプリの何分前 (開始) が鳴る
        XCTAssertFalse(resolvedActionsMuted(event(reminders: [5]), rule, nil, TitleCodeSettings(),
                                            importReminders: false, follow: false))
    }

    func testFollowWithoutCalendarReminderRingsAtStart() {
        let rule = AlarmRuleDTO(startAction: EventAction.alarm.rawValue, reminderAction: EventAction.mute.rawValue)
        XCTAssertFalse(resolvedActionsMuted(event(reminders: []), rule, nil, TitleCodeSettings(),
                                            importReminders: false, follow: true))
    }

    func testFollowUsesCalendarRemindersEvenWhenImportIsOff() {
        let actions = resolvedRingActions(event(reminders: [10]), AlarmRuleDTO(), nil, TitleCodeSettings(),
                                          importReminders: false, follow: true)
        XCTAssertEqual(actions.reminder, EventAction.alarm.rawValue)
    }
}
