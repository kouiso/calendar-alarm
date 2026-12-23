import XCTest
@testable import iosApp

/// 周期アラームの起点日が、開いて保存しても動かないこと (#240)
final class RepeatAnchorTests: XCTestCase {
    private func millis(_ iso: String) throws -> Int64 {
        Int64(try date(iso).timeIntervalSince1970 * 1000)
    }

    private func date(_ iso: String) throws -> Date {
        try XCTUnwrap(ISO8601DateFormatter().date(from: iso), iso)
    }

    private func zone(_ id: String) throws -> TimeZone {
        try XCTUnwrap(TimeZone(identifier: id), id)
    }

    /// 編集画面を開いて、そのまま保存した時の値
    private func openAndSave(_ anchor: Int64, zone: TimeZone) -> Int64 {
        RepeatAnchor.anchorMillis(fromPickerDate: RepeatAnchor.pickerDate(fromAnchorMillis: anchor, zone: zone), zone: zone)
    }

    func testLoadThenSaveKeepsTheDayInLosAngeles() throws {
        let anchor = try millis("2026-11-15T00:00:00Z")
        XCTAssertEqual(openAndSave(anchor, zone: try zone("America/Los_Angeles")), anchor)
    }

    func testTwoRoundTripsKeepTheDayInLosAngeles() throws {
        let anchor = try millis("2026-11-15T00:00:00Z")
        let la = try zone("America/Los_Angeles")
        XCTAssertEqual(openAndSave(openAndSave(anchor, zone: la), zone: la), anchor)
    }

    func testLoadThenSaveKeepsTheDayInTokyo() throws {
        let anchor = try millis("2026-11-15T00:00:00Z")
        XCTAssertEqual(openAndSave(anchor, zone: try zone("Asia/Tokyo")), anchor)
    }

    func testRoundTripKeepsTheDayAtTheEdgesOfTheWorld() throws {
        let anchor = try millis("2026-11-15T00:00:00Z")
        for id in ["Pacific/Kiritimati", "Pacific/Pago_Pago", "Asia/Kolkata", "UTC"] {
            XCTAssertEqual(openAndSave(anchor, zone: try zone(id)), anchor, id)
        }
    }

    func testPickerShowsTheSavedDay() throws {
        let la = try zone("America/Los_Angeles")
        let shown = RepeatAnchor.pickerDate(fromAnchorMillis: try millis("2026-11-15T00:00:00Z"), zone: la)
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = la
        let c = calendar.dateComponents([.year, .month, .day, .hour], from: shown)
        XCTAssertEqual([c.year, c.month, c.day, c.hour], [2026, 11, 15, 12])
    }

    func testLateEveningPickStaysOnThatDay() throws {
        let picked = try date("2026-11-16T07:30:00Z")
        XCTAssertEqual(RepeatAnchor.anchorMillis(fromPickerDate: picked, zone: try zone("America/Los_Angeles")),
                       try millis("2026-11-15T00:00:00Z"))
    }

    func testEarlyMorningPickInTokyoStaysOnThatDay() throws {
        let picked = try date("2026-11-14T15:30:00Z")
        XCTAssertEqual(RepeatAnchor.anchorMillis(fromPickerDate: picked, zone: try zone("Asia/Tokyo")),
                       try millis("2026-11-15T00:00:00Z"))
    }
}
