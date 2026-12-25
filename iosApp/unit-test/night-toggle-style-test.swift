import SwiftUI
import XCTest
@testable import iosApp

/// #402: スイッチの寸法と色が、板の CSS (.sw) と同じ
// WHY: スタイルの寸法は MainActor の物なので、試験もそこで動かさないと読めない
@MainActor
final class NightToggleStyleTests: XCTestCase {
    private func rgb(_ color: Color, _ style: UIUserInterfaceStyle) -> [CGFloat] {
        var (r, g, b, a): (CGFloat, CGFloat, CGFloat, CGFloat) = (0, 0, 0, 0)
        UIColor(color).resolvedColor(with: UITraitCollection(userInterfaceStyle: style))
            .getRed(&r, green: &g, blue: &b, alpha: &a)
        return [r, g, b]
    }

    private func assertColor(
        _ color: Color, _ style: UIUserInterfaceStyle, _ hex: UInt32, _ name: String, line: UInt = #line
    ) {
        let expected = [hex >> 16, hex >> 8, hex].map { CGFloat($0 & 0xFF) / 255 }
        for (actual, want) in zip(rgb(color, style), expected) {
            XCTAssertEqual(actual, want, accuracy: 1.0 / 255, name, line: line)
        }
    }

    private func ratio(_ a: Color, _ b: Color, _ style: UIUserInterfaceStyle) -> Double {
        func luminance(_ color: Color) -> Double {
            let linear = rgb(color, style).map { value -> Double in
                let v = Double(value)
                return v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4)
            }
            return 0.2126 * linear[0] + 0.7152 * linear[1] + 0.0722 * linear[2]
        }
        let (x, y) = (luminance(a), luminance(b))
        return (max(x, y) + 0.05) / (min(x, y) + 0.05)
    }

    func testGeometryMatchesBoard() {
        XCTAssertEqual(
            NightToggleStyle.geometry(isOn: false),
            .init(width: 52, height: 32, border: 2, thumb: 16, thumbCenterX: 16)
        )
        XCTAssertEqual(
            NightToggleStyle.geometry(isOn: true),
            .init(width: 52, height: 32, border: 0, thumb: 24, thumbCenterX: 36)
        )
        XCTAssertEqual(NightToggleStyle.disabledOpacity, 0.4)
        XCTAssertGreaterThanOrEqual(NightToggleStyle.minTouchHeight, 44)
    }

    func testColorsMatchBoard() {
        assertColor(NightTheme.out, .dark, 0x7B8494, "out dark")
        assertColor(NightTheme.out, .light, 0x737B8A, "out light")
        assertColor(AppPalette.amber.onAccent, .dark, 0x4A2800, "onAccent dark")
        assertColor(AppPalette.amber.onAccent, .light, 0xFFFFFF, "onAccent light")
    }

    func testOutlineAndTrackStandOutFromEverySurface() {
        for style in [UIUserInterfaceStyle.dark, .light] {
            for surface in [NightTheme.nightBg, NightTheme.nightSurface, NightTheme.nightSurfaceHigh] {
                XCTAssertGreaterThanOrEqual(ratio(NightTheme.out, surface, style), 3)
                for palette in AppPalette.allCases {
                    XCTAssertGreaterThanOrEqual(ratio(palette.accent, surface, style), 3, palette.rawValue)
                }
            }
            for palette in AppPalette.allCases {
                XCTAssertGreaterThanOrEqual(ratio(palette.onAccent, palette.accent, style), 3, palette.rawValue)
            }
        }
    }
}
