import XCTest
@testable import iosApp

final class ThemePaletteSelectionTests: XCTestCase {
    func testDefaultSelectsAmber() {
        XCTAssertEqual(AppPalette.selected(forThemeId: "default"), .amber)
    }

    func testUnknownSelectsAmber() {
        XCTAssertEqual(AppPalette.selected(forThemeId: "unknown"), .amber)
    }

    func testEveryPaletteRoundTrips() {
        for p in AppPalette.allCases {
            XCTAssertEqual(AppPalette.selected(forThemeId: p.themeIdToSave), p)
        }
    }

    func testIndigoSavesIndigo() {
        XCTAssertEqual(AppPalette.indigo.themeIdToSave, "indigo")
    }
}
