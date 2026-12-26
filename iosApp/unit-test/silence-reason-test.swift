import XCTest
@testable import iosApp

/// 鳴らない行の理由 (#334)。期待する値は shared の SilenceReasonTest と同じ決まり
final class SilenceReasonTests: XCTestCase {
    private func event(_ title: String = "会議", allDay: Bool = false, invite: String? = nil, availability: String? = nil,
                       reminders: [Int] = []) -> CalendarEventDTO {
        CalendarEventDTO(id: "1", calendarId: "c", title: title, startMillis: 0, endMillis: 3_600_000, allDay: allDay,
                         inviteStatus: invite, calendarReminderMinutes: reminders, availability: availability)
    }

    private func filtered(_ ev: CalendarEventDTO, _ ov: EventOverrideDTO?, _ types: EventTypeFilter = .init()) -> SilenceReason? {
        let result = SharedDomain.eventFilters(FilterRequest(events: [ev], overrides: ov.map { [ev.instanceKey: $0] } ?? [:],
                                                             inviteFilter: .init(), eventTypeFilter: types))
        XCTAssertNotNil(result)
        return result?.blocked[ev.instanceKey]
    }

    private func reason(_ ev: CalendarEventDTO, _ rule: AlarmRuleDTO = .init(), action: String? = nil, never: [String] = [],
                        types: EventTypeFilter = .init(), muteAll: Bool = false, accountOff: Bool = false) -> SilenceReason? {
        let ov = action.map { EventOverrideDTO(action: $0, minutesBefore: nil, extraOffsets: nil) }
        return silenceReason(ev, rule, ov, TitleCodeSettings(neverCodes: never), filtered: filtered(ev, ov, types),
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
                                    let blocked = filtered(ev, ov)
                                    let muted = blocked != nil
                                        || resolvedActionsMuted(ev, rule, ov, codes, importReminders: true, muteAll: muteAll, follow: follow)
                                    let found = silenceReason(ev, rule, ov, codes, filtered: blocked, importReminders: true,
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

/// 予定の一覧が、shared の絞り込みの結果どおりに出る (#303)
@MainActor
final class AgendaFilterTests: XCTestCase {
    private var storeURL: URL!
    private let now: Int64 = 1_800_000_000_000

    override func setUp() async throws {
        storeURL = FileManager.default.temporaryDirectory.appendingPathComponent("agenda-filter-\(UUID().uuidString).json")
    }

    override func tearDown() async throws {
        try? FileManager.default.removeItem(at: storeURL)
    }

    private func event(_ index: Int = 0, type: String? = nil) -> CalendarEventDTO {
        let start = now + 3_600_000 + Int64(index) * 1_800_000
        return CalendarEventDTO(id: "e\(index)", calendarId: "c1", title: "会議", startMillis: start, endMillis: start + 1_800_000,
                                allDay: false, googleEventType: type)
    }

    func testTypeFilterMutesTheRowUntilTheEventIsSetToAlarm() throws {
        let store = Store(fileURL: storeURL)
        let birthday = event(type: "birthday")
        store.mutate { $0.lastEvents = [birthday] }
        let row = try XCTUnwrap(store.displayEvents(nowMillis: now).first)
        XCTAssertTrue(row.muted)
        XCTAssertTrue(row.defaultSilenced)
        XCTAssertEqual(row.silenceReason, .eventType)

        store.mutate { $0.overrides[birthday.instanceKey] = EventOverrideDTO(action: "ALARM") }
        let alarm = try XCTUnwrap(store.displayEvents(nowMillis: now).first)
        XCTAssertFalse(alarm.muted)
        XCTAssertTrue(alarm.defaultSilenced)
        XCTAssertNil(alarm.silenceReason)
    }

    /// WHY: 一覧は描き直しのたびに作り直す。shared との往復が重くなると画面が引っかかる
    func testTwoHundredEventsStayFast() {
        let store = Store(fileURL: storeURL)
        store.mutate { $0.lastEvents = (0..<200).map { self.event($0) } }
        let began = Date()
        for _ in 0..<10 { XCTAssertEqual(store.displayEvents(nowMillis: now).count, 200) }
        let seconds = Date().timeIntervalSince(began)
        print("displayEvents 200 events x10: \(Int(seconds * 1000)) ms")
        XCTAssertLessThan(seconds, 1)
    }
}
