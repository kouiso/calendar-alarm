import XCTest
@testable import iosApp

/// 鳴らない行の理由 (#334)。期待する値は shared の SilenceReasonTest と同じ決まり
final class SilenceReasonTests: XCTestCase {
    private func event(_ title: String = "会議", allDay: Bool = false, invite: String? = nil, availability: String? = nil,
                       reminders: [Int] = []) -> CalendarEventDTO {
        CalendarEventDTO(id: "1", calendarId: "c", title: title, startMillis: 0, endMillis: 3_600_000, allDay: allDay,
                         inviteStatus: invite, calendarReminderMinutes: reminders, availability: availability)
    }

    private func reason(_ ev: CalendarEventDTO, _ rule: AlarmRuleDTO = .init(), action: String? = nil, never: [String] = [],
                        types: EventTypeFilter = .init(), muteAll: Bool = false, accountOff: Bool = false) -> SilenceReason? {
        let ov = action.map { EventOverrideDTO(action: $0, minutesBefore: nil, extraOffsets: nil) }
        return silenceReason(ev, rule, ov, TitleCodeSettings(neverCodes: never), invite: .init(), types: types,
                             importReminders: true, muteAll: muteAll, accountOff: accountOff)
    }

    func testEachReason() {
        var noFree = EventTypeFilter()
        noFree.free = false
        let silentCalendar = AlarmRuleDTO(startAction: "MUTE", reminderAction: "MUTE")
        XCTAssertNil(reason(event()))
        XCTAssertEqual(reason(event(), .init(enabled: false)), .calendarOff)
        XCTAssertEqual(reason(event(), accountOff: true), .accountOff)
        XCTAssertEqual(reason(event(allDay: true), .init(allDayMinutes: -1)), .allDayOff)
        XCTAssertEqual(reason(event(), action: "MUTE"), .eventOff)
        XCTAssertEqual(reason(event(invite: "DECLINED")), .invite)
        XCTAssertEqual(reason(event("誕生日", allDay: true)), .eventType)
        XCTAssertEqual(reason(event(availability: "FREE"), types: noFree), .freeTime)
        XCTAssertEqual(reason(event("休み 会議"), never: ["休み"]), .titleCode)
        XCTAssertEqual(reason(event(), silentCalendar), .calendarActionOff)
        XCTAssertEqual(reason(event(), muteAll: true), .muteAll)
    }

    func testStrongerReasonWinsAndAlarmOverridePasses() {
        XCTAssertEqual(reason(event(invite: "DECLINED"), .init(enabled: false)), .calendarOff)
        XCTAssertEqual(reason(event("休み 会議"), never: ["休み"], muteAll: true), .titleCode)
        XCTAssertNil(reason(event(invite: "DECLINED"), action: "ALARM"))
        XCTAssertNil(reason(event(), .init(startAction: "NOTIFY"), muteAll: true))
    }

    /// 理由の有無は、一覧の鳴る・鳴らないの判定と必ず一致する
    func testReasonMatchesMuted() {
        for invite in [nil, "ACCEPTED", "DECLINED"] {
            for never in [[], ["休み"]] {
                for action in [nil, "ALARM", "NOTIFY", "MUTE"] {
                    for start in ["ALARM", "NOTIFY", "MUTE"] {
                        for reminders in [[], [10]] {
                            for muteAll in [false, true] {
                                for follow in [false, true] {
                                    let ev = event("休み 会議", invite: invite, reminders: reminders)
                                    let rule = AlarmRuleDTO(startAction: start)
                                    let ov = action.map { EventOverrideDTO(action: $0, minutesBefore: nil, extraOffsets: nil) }
                                    let codes = TitleCodeSettings(neverCodes: never)
                                    let muted = !passesEventFilters(ev, ov, .init(), .init())
                                        || resolvedActionsMuted(ev, rule, ov, codes, importReminders: true, muteAll: muteAll, follow: follow)
                                    let found = silenceReason(ev, rule, ov, codes, invite: .init(), types: .init(), importReminders: true,
                                                              muteAll: muteAll, accountOff: false, follow: follow)
                                    XCTAssertEqual(found != nil, muted, "\(String(describing: invite)) \(never) \(String(describing: action)) \(start) \(reminders) \(muteAll) \(follow)")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    func testLinesHaveEnglish() {
        XCTAssertEqual(SilenceReason.allCases.map(\.line), [
            "Calendar is set not to ring", "Account is set not to ring", "All-day events are set not to ring",
            "Turned off for this event", "Excluded by your invite response", "Excluded by event type",
            "Excluded because it's marked free", "Silenced by a title code", "Calendar is set to \"Don't ring\"", nil,
        ])
    }
}
