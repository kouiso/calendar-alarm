import SwiftUI
import XCTest
@testable import iosApp

/// 時刻の書体は、名前の太さで描かれる (#406)
final class NumberFontWeightTests: XCTestCase {
    func testEachNameIsDrawnAtItsOwnWeight() throws {
        let names = ["Outfit-ExtraLight", "Outfit-Light", "Outfit-Regular", "Outfit-Medium", "Outfit-SemiBold"]
        let stems = try names.map { name -> CGFloat in
            let font = try XCTUnwrap(UIFont(name: name, size: 100), name)
            XCTAssertEqual(font.fontName, name)
            var glyph = CTFontGetGlyphWithName(font as CTFont, "bar" as CFString)
            // WHY: 縦棒の字は幅がそのまま線の太さになる
            return CTFontGetBoundingRectsForGlyphs(font as CTFont, .horizontal, &glyph, nil, 1).width
        }
        for (thin, thick) in zip(stems, stems.dropFirst()) {
            XCTAssertGreaterThan(thick, thin + 1, "\(zip(names, stems).map { "\($0)=\($1)" })")
        }
    }
}

/// 文字の型が板の値と同じ (#406)
final class NightTypeTests: XCTestCase {
    func testSpecsMatchBoard() {
        let expected: [(NightTextSpec, CGFloat, Font.Weight, CGFloat, Bool)] = [
            (NightType.pageTitle, 27, .semibold, 0, false),
            (NightType.heroTime, 44, .light, -0.88, true),
            (NightType.eyebrow, 11, .semibold, 1.54, false),
            (NightType.sheetTitle, 25, .semibold, 0, false),
            (NightType.rowTitle, 15, .medium, 0, false),
            (NightType.ringTitle, 25, .semibold, 0, false),
            (NightType.snooze, 19, .semibold, 0, false),
            (NightType.repeatLabel, 14, .medium, 0, false),
            (NightType.caption, 11, .regular, 0, false),
        ]
        for (spec, size, weight, tracking, numeric) in expected {
            XCTAssertEqual(spec, NightTextSpec(size: size, weight: weight, tracking: tracking, numeric: numeric))
        }
    }
}

/// 時間軸の「今」の線に近い目盛りだけを隠す
final class TimelineCoveredHourTests: XCTestCase {
    func testHidesTheTickOnlyWhileTheNowLabelTouchesIt() {
        XCTAssertEqual(DayTimelineViewIOS.coveredHour(nowMinute: 546), 9)
        XCTAssertEqual(DayTimelineViewIOS.coveredHour(nowMinute: 525), 9)
        XCTAssertEqual(DayTimelineViewIOS.coveredHour(nowMinute: 3), 0)
        // 板の 8:42 は 09:00 の目盛りも見せている
        XCTAssertNil(DayTimelineViewIOS.coveredHour(nowMinute: 522))
        XCTAssertNil(DayTimelineViewIOS.coveredHour(nowMinute: 1430))
        // 文字が2倍なら、下地も数字も2倍の高さになる
        XCTAssertEqual(DayTimelineViewIOS.coveredHour(nowMinute: 565, scale: 2), 9)
    }
}
