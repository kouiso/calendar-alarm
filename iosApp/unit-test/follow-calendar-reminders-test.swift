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

    /// 行の鳴る・鳴らないは、設定と予定ごとの指定のどの組でも、予約の展開と同じになる
    @MainActor
    func testShownRingStateMatchesTheExpansionForEveryCombination() throws {
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("shown-\(UUID().uuidString).json")
        defer { try? FileManager.default.removeItem(at: file) }
        let store = Store(fileURL: file)
        let now = Engine.nowMillis
        let actions = [EventAction.alarm, .notify, .mute].map(\.rawValue)
        var events: [CalendarEventDTO] = []
        var overrides: [String: EventOverrideDTO] = [:]
        for invite in [nil, "DECLINED"] as [String?] {
            for reminders in [[], [5]] {
                for action in [nil] + actions.map(Optional.some) {
                    for minutes in [nil, 30] as [Int?] {
                        for extras in [nil, [], [10]] as [[Int]?] {
                            var e = CalendarEventDTO(id: "e\(events.count)", calendarId: "c", title: "t",
                                                     startMillis: now + 3 * 3_600_000, endMillis: now + 4 * 3_600_000, allDay: false)
                            e.inviteStatus = invite
                            e.calendarReminderMinutes = reminders
                            events.append(e)
                            if action != nil || minutes != nil || extras != nil {
                                overrides[e.instanceKey] = EventOverrideDTO(action: action, minutesBefore: minutes, extraOffsets: extras)
                            }
                        }
                    }
                }
            }
        }
        for start in actions {
            for reminder in actions {
                for flags in 0..<8 {
                    let (follow, importing, muteAll) = (flags & 1 != 0, flags & 2 != 0, flags & 4 != 0)
                    store.mutate {
                        $0.lastEvents = events
                        $0.overrides = overrides
                        $0.defaultStartAction = start
                        $0.defaultReminderAction = reminder
                        $0.followCalendarReminders = follow
                        $0.importEventReminders = importing
                        $0.muteAll = muteAll
                    }
                    let s = store.state
                    let expanded = try XCTUnwrap(SharedDomain.expand(ExpandRequest(
                        events: events, calendarRules: store.effectiveCalendarRules(), overrides: overrides,
                        nowMillis: now, horizonMillis: now + 14 * 86_400_000, zoneId: TimeZone.current.identifier,
                        defaultMinutesBefore: s.defaultMinutesBefore, defaultStartAction: start, defaultReminderAction: reminder,
                        titleCodes: s.titleCodes, inviteFilter: s.inviteFilter, eventTypeFilter: s.eventTypeFilter,
                        importEventReminders: importing, muteAll: muteAll, commonExtraOffsets: s.extraReminderOffsets,
                        followCalendarReminders: follow, appOffsetCalendarIds: Store.appOffsetCalendarIds(s))))
                    let ringing = Set(expanded.instances.compactMap(\.eventId))
                    let shown = store.displayEvents(nowMillis: now)
                    XCTAssertEqual(shown.count, events.count)
                    let wrong = shown.filter { $0.muted == ringing.contains($0.event.instanceKey) }
                    XCTAssertEqual(wrong.count, 0, """
                        start=\(start) reminder=\(reminder) follow=\(follow) import=\(importing) muteAll=\(muteAll) \
                        \(wrong.first.map { "\($0.event) \(String(describing: overrides[$0.event.instanceKey]))" } ?? "")
                        """)
                }
            }
        }
    }

    func testFollowUsesCalendarRemindersEvenWhenImportIsOff() {
        let actions = resolvedRingActions(event(reminders: [10]), AlarmRuleDTO(), nil, TitleCodeSettings(),
                                          importReminders: false, follow: true)
        XCTAssertEqual(actions.reminder, EventAction.alarm.rawValue)
    }

    // 予定一覧の「鳴る: …」の一行 (#482)
    func testRingTimesTextListsClockAndSource() {
        let tokyo = TimeZone(identifier: "Asia/Tokyo")!
        // 2026-10-05 09:55 / 10:00 JST
        let times = [
            RingTimeDTO(triggerAtMillis: 1_791_161_700_000, minutesBefore: 5, source: "CALENDAR_REMINDER"),
            RingTimeDTO(triggerAtMillis: 1_791_162_000_000, minutesBefore: 0, source: "START_WITHOUT_CALENDAR_REMINDER"),
        ]
        let text = ringTimesText(times, timeZone: tokyo)
        XCTAssertNotNil(text)
        XCTAssertTrue(text!.contains("9:55"))
        XCTAssertTrue(text!.contains("10:00"))
    }

    func testRingTimesTextIsNilWithoutTimes() {
        XCTAssertNil(ringTimesText([]))
    }
}
