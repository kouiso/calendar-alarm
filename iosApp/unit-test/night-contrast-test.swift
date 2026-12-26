import SwiftUI
import XCTest
@testable import iosApp

/// 文字と地の色の明るさの差が、読める線 (4.5) を下回らない (#349 #351 #353)
@MainActor
final class NightContrastTests: XCTestCase {
    private func rgb(_ color: Color, _ style: UIUserInterfaceStyle) -> [Double] {
        var (r, g, b, a) = (CGFloat(0), CGFloat(0), CGFloat(0), CGFloat(0))
        UIColor(color).resolvedColor(with: UITraitCollection(userInterfaceStyle: style)).getRed(&r, green: &g, blue: &b, alpha: &a)
        return [r, g, b].map(Double.init)
    }

    private func luminance(_ rgb: [Double]) -> Double {
        let linear = rgb.map { $0 <= 0.04045 ? $0 / 12.92 : pow(($0 + 0.055) / 1.055, 2.4) }
        return 0.2126 * linear[0] + 0.7152 * linear[1] + 0.0722 * linear[2]
    }

    func testTextReadableOnBackgroundAndCard() {
        for style in [UIUserInterfaceStyle.dark, .light] {
            for (textName, text) in [("onNight", NightTheme.onNight), ("muted", NightTheme.muted)] {
                for (groundName, ground) in [("nightBg", NightTheme.nightBg), ("nightSurface", NightTheme.nightSurface)] {
                    let pair = [luminance(rgb(text, style)), luminance(rgb(ground, style))].sorted()
                    XCTAssertGreaterThanOrEqual((pair[1] + 0.05) / (pair[0] + 0.05), 4.5, "\(textName) \(groundName) \(style.rawValue)")
                }
            }
        }
    }

    func testColorsMatchTheBoard() {
        let board: [(String, Color, UInt32, UInt32)] = [
            ("nightBg", NightTheme.nightBg, 0x0A0C11, 0xF4F5F8), ("nightSurface", NightTheme.nightSurface, 0x12151C, 0xFFFFFF),
            ("onNight", NightTheme.onNight, 0xECEEF3, 0x14171F), ("muted", NightTheme.muted, 0x9AA3B2, 0x5B6372),
        ]
        for (name, color, dark, light) in board {
            for (style, hex) in [(UIUserInterfaceStyle.dark, dark), (.light, light)] {
                let actual = rgb(color, style).reduce(UInt32(0)) { $0 << 8 | UInt32(($1 * 255).rounded()) }
                XCTAssertEqual(actual, hex, "\(name) \(style.rawValue)")
            }
        }
    }
}
