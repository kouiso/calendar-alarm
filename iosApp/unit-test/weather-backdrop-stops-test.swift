import SwiftUI
import XCTest
@testable import iosApp

/// 鳴動画面の天気の下地 (#417。板 p152 列1)
final class WeatherBackdropStopsTests: XCTestCase {
    private func assertStops(code: Int, isDay: Bool, _ expected: [UInt32], line: UInt = #line) {
        let stops = WeatherBackdropView.baseStops(code: code, isDay: isDay)
        XCTAssertEqual(stops.map(\.location), [0, 0.38, 0.7], line: line)
        for (stop, hex) in zip(stops, expected) {
            var (r, g, b, a): (CGFloat, CGFloat, CGFloat, CGFloat) = (0, 0, 0, 0)
            XCTAssertTrue(UIColor(stop.color).getRed(&r, green: &g, blue: &b, alpha: &a), line: line)
            for (actual, shift) in [(r, 16), (g, 8), (b, 0)] {
                XCTAssertEqual(actual, CGFloat((hex >> UInt32(shift)) & 0xFF) / 255, accuracy: 0.005, line: line)
            }
        }
    }

    func testClearDayMatchesBoard() {
        assertStops(code: 0, isDay: true, [0x1B2C47, 0x101826, 0x0A0C11])
        assertStops(code: 1, isDay: true, [0x1B2C47, 0x101826, 0x0A0C11])
    }

    func testOtherWeatherFollowsClearDayShape() {
        assertStops(code: 0, isDay: false, [0x0A0F22, 0x05070F, 0x0A0C11])
        assertStops(code: 3, isDay: true, [0x252B3E, 0x141827, 0x0A0C11])
        assertStops(code: 61, isDay: true, [0x1E2A3C, 0x0E1420, 0x0A0C11])
    }
}
