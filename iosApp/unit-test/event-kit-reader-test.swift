import EventKit
import XCTest
@testable import iosApp

final class EventKitReaderTests: XCTestCase {
    private let store = EKEventStore()

    private func dto(_ rule: EKRecurrenceRule?) -> CalendarEventDTO {
        let ev = EKEvent(eventStore: store)
        ev.title = "会議"
        ev.startDate = Date(timeIntervalSince1970: 1_800_000_000)
        ev.endDate = Date(timeIntervalSince1970: 1_800_003_600)
        if let rule { ev.addRecurrenceRule(rule) }
        return EventKitReader.dto(from: ev, calendar: EKCalendar(for: .event, eventStore: store))
    }

    func testEventWithRecurrenceRuleIsRecurring() {
        XCTAssertEqual(dto(EKRecurrenceRule(recurrenceWith: .weekly, interval: 1, end: nil)).recurring, true)
    }

    func testDetachedInstanceIsRecurring() {
        XCTAssertTrue(EventKitReader.isRecurring(hasRules: false, isDetached: true))
        XCTAssertFalse(EventKitReader.isRecurring(hasRules: false, isDetached: false))
    }

    func testEventWithoutRecurrenceRuleIsNotRecurring() {
        let single = dto(nil)
        XCTAssertEqual(single.recurring, false)
        XCTAssertEqual(single.startMillis, 1_800_000_000_000)
    }
}
