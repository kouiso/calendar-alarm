import SwiftUI
import XCTest
@testable import iosApp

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
