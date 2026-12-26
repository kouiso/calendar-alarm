import XCTest
@testable import iosApp

/// 予定の一覧の日付の見出し (#404)
final class AgendaDayHeaderTests: XCTestCase {
    private let japan = Locale(identifier: "ja_JP")

    private func tokyo() throws -> Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try XCTUnwrap(TimeZone(identifier: "Asia/Tokyo"))
        return calendar
    }

    private func header(_ key: String, now: String, locale: Locale) throws -> AgendaDayHeader {
        let calendar = try tokyo()
        let date = try XCTUnwrap(DateText.fixed("yyyy-MM-dd HH:mm", timeZone: calendar.timeZone).date(from: now))
        return .make(dayKey: key, now: date, calendar: calendar, locale: locale)
    }

    func testEveryDayHasADate() throws {
        XCTAssertEqual(try header("2026-10-27", now: "2026-10-27 23:59", locale: japan), .init(date: "10/27(火)", relative: .today))
        XCTAssertEqual(try header("2026-10-28", now: "2026-10-27 23:59", locale: japan), .init(date: "10/28(水)", relative: .tomorrow))
        XCTAssertEqual(try header("2026-10-29", now: "2026-10-27 23:59", locale: japan), .init(date: "10/29(木)", relative: nil))
        XCTAssertEqual(try header("2027-01-01", now: "2026-12-31 08:00", locale: japan), .init(date: "1/1(金)", relative: .tomorrow))
    }

    func testDateFollowsTheRegion() throws {
        let text = try header("2026-10-27", now: "2026-10-20 08:00", locale: Locale(identifier: "en_US")).date
        XCTAssertTrue(text.contains("10/27") && text.contains("Tue"), text)
    }

    func testUnreadableKeyIsShownAsIs() throws {
        XCTAssertEqual(try header("?", now: "2026-10-27 08:00", locale: japan), .init(date: "?", relative: nil))
    }

    func testWordsAreTranslated() {
        XCTAssertEqual(AgendaDayHeader(date: "", relative: .today).relativeText, "Today")
        XCTAssertEqual(AgendaDayHeader(date: "", relative: .tomorrow).relativeText, "Tomorrow")
    }
}
