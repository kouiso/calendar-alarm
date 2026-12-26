import SwiftUI
import XCTest
@testable import iosApp

/// アラームのタブと編集の部品の形 (#341。板 d68/tabs.dc.html)
@MainActor
final class AlarmsShapeTests: XCTestCase {
    private func size<V: View>(_ view: V, width: CGFloat = 328) -> CGSize {
        UIHostingController(rootView: view).sizeThatFits(in: CGSize(width: width, height: .greatestFiniteMagnitude))
    }

    private func instance(title: String) throws -> AlarmInstanceDTO {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .current
        let at = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 10, day: 28, hour: 7)))
        return AlarmInstanceDTO(id: "a", triggerAtMillis: Int64(at.timeIntervalSince1970 * 1000), title: title, kind: "STANDALONE")
    }

    func testNextStripText() throws {
        let locale = Locale(identifier: "ja_JP")
        let when = DateText.is24Hour(locale: locale) ? "10/28(水) 7:00" : "10/28(水) 午前7:00"
        let expected = String(localized: "次のアラーム \(when) \("起床")", bundle: Bundle(for: Engine.self))
        XCTAssertEqual(NextAlarmStrip.text(try instance(title: "起床"), locale: locale), expected)
        XCTAssertTrue(expected.contains(when))
    }

    func testDayCircleIsThirtySix() {
        for label in ["月", "Mon"] {
            let actual = size(NightDayCircle(label: label, selected: true, palette: .amber) {})
            XCTAssertEqual(actual.width, 36, accuracy: 2, label)
            XCTAssertEqual(actual.height, 36, accuracy: 1, label)
        }
    }

    func testBadgeIsTwentyTwoHigh() {
        XCTAssertEqual(size(NightBadge(text: Text(verbatim: "休止 1"))).height, 22, accuracy: 1)
    }
}
