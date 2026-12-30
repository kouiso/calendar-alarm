import XCTest
@testable import iosApp

/// 画面の日付と時刻が端末の地域と12/24時間の設定に従う事 (#294)
final class DateTextTests: XCTestCase {
    /// 端末の暦が和暦でも、保存する日付は西暦のまま (#240)
    func testFixedDatesIgnoreTheDeviceCalendar() throws {
        let f = DateText.fixed("yyyy-MM-dd'T'HH:mm", timeZone: .gmt)
        XCTAssertEqual(f.calendar.identifier, .gregorian)
        XCTAssertEqual(f.locale.identifier, "en_US_POSIX")
        let date = try XCTUnwrap(f.date(from: "2026-12-26T18:05"))
        XCTAssertEqual(date.timeIntervalSince1970, 1_798_308_300)
        XCTAssertEqual(f.string(from: date), "2026-12-26T18:05")
    }

    private let japan = Locale(identifier: "ja_JP")
    private let us = Locale(identifier: "en_US")
    private let uk = Locale(identifier: "en_GB")
    private let tokyo = TimeZone(identifier: "Asia/Tokyo")!
    /// 2026-11-16 (月) 15:05 と 09:05 の日本時間
    private let afternoon: Int64 = 1_794_809_100_000
    private let morning: Int64 = 1_794_787_500_000

    /// NOTE: 時刻と AM/PM の間は、行の分かれない空白 (U+00A0) が入る
    private func text(_ kind: DateKind, _ millis: Int64, _ locale: Locale) -> String {
        DateText.string(kind, millis: millis, locale: locale, timeZone: tokyo).replacingOccurrences(of: "\u{00a0}", with: " ")
    }

    private func clock(_ minuteOfDay: Int, _ locale: Locale) -> String {
        PreviewClock.clock(minuteOfDay, locale: locale).replacingOccurrences(of: "\u{00a0}", with: " ")
    }

    func testJapanese24HourKeepsTheOldText() {
        XCTAssertEqual(text(.time, morning, japan), "9:05")
        XCTAssertEqual(text(.timePadded, morning, japan), "09:05")
        XCTAssertEqual(text(.monthDayWeekday, morning, japan), "11月16日 (月)")
        XCTAssertEqual(text(.monthDay, morning, japan), "11月16日")
        XCTAssertEqual(text(.shortDateWeekday, morning, japan), "11/16 (月)")
        XCTAssertEqual(text(.dayWeekday, morning, japan), "16(月)")
        XCTAssertEqual(text(.shortDate, morning, japan), "11/16")
        XCTAssertEqual(text(.hour, morning, japan), "9時")
    }

    func testJapanese12HourPutsTheDayPeriodFirst() {
        let twelve = Locale(identifier: "ja_JP@hours=h12")
        XCTAssertFalse(DateText.is24Hour(locale: twelve))
        XCTAssertEqual(text(.time, afternoon, twelve), "午後3:05")
        XCTAssertEqual(text(.timePadded, afternoon, twelve), "午後3:05")
        XCTAssertEqual(text(.monthDayWeekday, afternoon, twelve), "11月16日 (月)")
    }

    func testUnitedStatesUses12HourAndMonthFirst() {
        XCTAssertEqual(text(.time, afternoon, us), "3:05 PM")
        XCTAssertEqual(text(.hour, afternoon, us), "3 PM")
        XCTAssertEqual(text(.monthDayWeekday, afternoon, us), "Mon, Nov 16")
        XCTAssertEqual(text(.monthDay, afternoon, us), "Nov 16")
        XCTAssertEqual(text(.shortDate, afternoon, us), "11/16")
    }

    func testUnitedKingdomUses24HourAndDayFirst() {
        XCTAssertEqual(text(.time, afternoon, uk), "15:05")
        // NOTE: 曜日の後の読点は ICU の版で変わる
        XCTAssertEqual(text(.monthDayWeekday, afternoon, uk).replacingOccurrences(of: ",", with: ""), "Mon 16 Nov")
        XCTAssertEqual(text(.monthDay, afternoon, uk), "16 Nov")
        XCTAssertEqual(text(.shortDate, afternoon, uk), "16/11")
    }

    func testDateStaysGregorianOnTheJapaneseCalendar() {
        XCTAssertEqual(text(.shortDate, afternoon, Locale(identifier: "ja_JP@calendar=japanese")), "11/16")
        XCTAssertEqual(text(.shortDate, afternoon, Locale(identifier: "en_US@calendar=islamic")), "11/16")
    }

    func testClockWrapsAcrossDays() {
        XCTAssertEqual(clock(530, japan), "8:50")
        XCTAssertEqual(clock(-10, japan), "23:50")
        XCTAssertEqual(clock(1_450, japan), "0:10")
        XCTAssertEqual(clock(530, us), "8:50 AM")
    }

    private func label(_ from: String, _ to: String, allDay: Bool = false, _ locale: Locale) throws -> (start: String, end: String?) {
        let f = DateText.fixed("yyyy-MM-dd HH:mm", timeZone: tokyo)
        let millis = try [from, to].map { Int64(try XCTUnwrap(f.date(from: "2026-10-\($0)")).timeIntervalSince1970 * 1000) }
        let event = CalendarEventDTO(id: "e", calendarId: "c", title: "会議", startMillis: millis[0], endMillis: millis[1], allDay: allDay)
        let label = EventRow.timeLabel(event, locale: locale, timeZone: tokyo)
        return (label.start, label.end?.replacingOccurrences(of: "\u{00a0}", with: " "))
    }

    /// 予定の行は、開始の下に終了も出す (#405)
    func testEventRowShowsStartAndEnd() throws {
        for (from, to, start, end) in [
            ("27 09:00", "27 10:00", "9:00", "~10:00"), ("27 07:05", "27 07:30", "7:05", "~7:30"),
            ("27 09:00", "28 07:59", "9:00", "~7:59"), ("27 23:00", "28 01:00", "23:00", "~1:00"),
        ] {
            let shown = try label(from, to, japan)
            XCTAssertEqual(shown.start, start)
            XCTAssertEqual(shown.end, end)
        }
        XCTAssertEqual(try label("27 09:00", "27 10:00", us).end, "~10:00 AM")
    }

    /// 終日と、23時間以上か長さ 0 の予定は、12時間表記の端末でも「終日」とだけ出す
    func testEventRowShowsAllDayWithoutEnd() throws {
        let allDay = String(localized: "終日", bundle: Bundle(for: Engine.self))
        for (from, to, flag) in [
            ("27 00:00", "28 00:00", false), ("27 09:00", "28 09:00", false), ("27 09:00", "28 08:00", false),
            ("27 13:30", "27 13:30", false), ("27 09:00", "27 10:00", true),
        ] {
            for locale in [japan, us] {
                let shown = try label(from, to, allDay: flag, locale)
                XCTAssertEqual(shown.start, allDay, from)
                XCTAssertNil(shown.end, from)
            }
        }
    }
}
