import SwiftUI
import XCTest
@testable import iosApp

/// 板 (design/asset の CSS) の値と、共通の部品の大きさ・色が同じこと (#339 #403)
@MainActor
final class NightPartsTests: XCTestCase {
    private func size<V: View>(_ view: V, width: CGFloat) -> CGSize {
        UIHostingController(rootView: view).sizeThatFits(in: CGSize(width: width, height: .greatestFiniteMagnitude))
    }

    private func rgba(_ color: Color, dark: Bool) -> [CGFloat] {
        var (r, g, b, a): (CGFloat, CGFloat, CGFloat, CGFloat) = (0, 0, 0, 0)
        UIColor(color).resolvedColor(with: UITraitCollection(userInterfaceStyle: dark ? .dark : .light)).getRed(&r, green: &g, blue: &b, alpha: &a)
        return [r * 255, g * 255, b * 255, a]
    }

    private func assertColor(_ color: Color, dark: [CGFloat], light: [CGFloat], line: UInt = #line) {
        for (isDark, expected) in [(true, dark), (false, light)] {
            for (actual, value) in zip(rgba(color, dark: isDark), expected) {
                XCTAssertEqual(actual, value, accuracy: value > 1 ? 1 : 0.01, isDark ? "dark" : "light", line: line)
            }
        }
    }

    /// 148px (右 -9・上 -33) と 104px (右 13・上 -11) の丸。線の幅の半分だけ内側に引く
    func testHeroRingsMatchBoard() {
        XCTAssertEqual(NightHeroRings.rings, [
            .init(fromRight: 65, fromTop: 41, radius: 73.5, opacity: 1),
            .init(fromRight: 65, fromTop: 41, radius: 51.5, opacity: 0.6),
        ])
    }

    func testColorsMatchBoard() {
        assertColor(NightTheme.raised, dark: [0x1A, 0x1F, 0x2A, 1], light: [0xED, 0xEF, 0xF4, 1])
        assertColor(NightTheme.hair, dark: [255, 255, 255, 0.06], light: [0x14, 0x17, 0x1F, 0.07])
        assertColor(NightTheme.statusWarnBackground, dark: [255, 138, 128, 0.12], light: [0xFD, 0xEC, 0xEA, 1])
        assertColor(NightTheme.statusOkBackground, dark: [111, 214, 166, 0.13], light: [24, 115, 75, 0.10])
        assertColor(AppPalette.amber.onAccent, dark: [0x4A, 0x28, 0, 1], light: [255, 255, 255, 1])
    }

    func testBannerIsAtLeastFiftySixHigh() {
        XCTAssertGreaterThanOrEqual(size(StatusBanner(message: "短い", action: "直す"), width: 328).height, 56)
        XCTAssertGreaterThanOrEqual(size(MuteAllBanner {}, width: 328).height, 56)
    }

    func testEventRowIsAtLeastSixtyTwoHigh() {
        let start: Int64 = 1_792_000_000_000
        let event = CalendarEventDTO(id: "e", calendarId: "c", title: "会議", startMillis: start, endMillis: start + 3_600_000, allDay: false)
        let display = DisplayEvent(event: event, calendarName: "", calendarColor: 0, muted: false, effectiveMinutes: 0)
        let row = EventRow(ev: display, calendarColor: .blue)
            .environmentObject(Store(fileURL: FileManager.default.temporaryDirectory.appendingPathComponent("store-\(UUID().uuidString).json")))
        XCTAssertEqual(size(row, width: 296).height, 62, accuracy: 1)
    }

    /// 赤い点は、このままでは鳴らないか、鳴らなかった時だけ
    func testRingStatusDotWarnsOnlyWhenItWillNotRing() {
        func warns(missing: Int = 0, missed: Int = 0, hasNext: Bool = true, allMuted: Bool = false) -> Bool {
            RingStatusSummary(missingPermissions: missing, recentMissed: missed, hasNextAlarm: hasNext, allMuted: allMuted).isWarning
        }
        XCTAssertTrue(warns(missing: 1))
        XCTAssertTrue(warns(allMuted: true))
        XCTAssertTrue(warns(missed: 1))
        XCTAssertFalse(warns())
        XCTAssertFalse(warns(hasNext: false))
    }
}
