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

    /// 開始時の通知は取り込み、日時で指定した通知と開始より後の通知は取り込まない (#207)
    func testZeroOffsetAlarmIsImported() {
        let ev = EKEvent(eventStore: store)
        ev.startDate = Date(timeIntervalSince1970: 1_800_000_000)
        ev.endDate = Date(timeIntervalSince1970: 1_800_003_600)
        for alarm in [EKAlarm(relativeOffset: 0), EKAlarm(relativeOffset: -600), EKAlarm(relativeOffset: 600), EKAlarm(absoluteDate: ev.startDate)] {
            ev.addAlarm(alarm)
        }
        XCTAssertEqual(EventKitReader.reminderMinutes(of: ev).sorted(), [0, 10])
    }

    func testInstanceThatIsNotDetachedHasNoOrigin() {
        let weekly = dto(EKRecurrenceRule(recurrenceWith: .weekly, interval: 1, end: nil))
        XCTAssertNil(weekly.seriesId)
        XCTAssertNil(weekly.originalStartMillis)
    }

    func testOriginalStartHasTheSameFormAsTheEventStart() throws {
        let tokyo = try XCTUnwrap(TimeZone(identifier: "Asia/Tokyo"))
        // 日本時間 2027-01-16 0:00
        let midnight = Date(timeIntervalSince1970: 1_800_025_200)
        XCTAssertEqual(EventKitReader.originalStartMillis(midnight, allDay: false, zone: tokyo), 1_800_025_200_000)
        XCTAssertEqual(EventKitReader.originalStartMillis(midnight, allDay: true, zone: tokyo), 1_800_057_600_000)
    }

    func testSeriesIdDropsThePartThatNamesOneOccurrence() {
        XCTAssertEqual(EventKitReader.seriesExternalId("abc@google.com/RID=806000400"), "abc@google.com")
        XCTAssertEqual(EventKitReader.seriesExternalId("abc@google.com"), "abc@google.com")
        XCTAssertNil(EventKitReader.seriesExternalId(nil))
    }
}
