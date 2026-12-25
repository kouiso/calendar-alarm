import SwiftUI
import XCTest
@testable import iosApp

/// 鳴らし方の3択の言葉 (#224)。設定と予定の詳細が同じ `label` を引く
@MainActor
final class EventActionLabelTests: XCTestCase {
    func testLabelsMatchDesignWords() {
        XCTAssertEqual(EventAction.alarm.label, "アラーム")
        XCTAssertEqual(EventAction.notify.label, "通知のみ")
        XCTAssertEqual(EventAction.mute.label, "鳴らさない")
    }

    /// 札の並びは allCases の順に出る
    func testAllCasesOrderIsAlarmNotifyMute() {
        XCTAssertEqual(EventAction.allCases, [.alarm, .notify, .mute])
    }

    /// 言葉を変えても、保存する値は変えない
    func testRawValuesUnchanged() {
        XCTAssertEqual(EventAction.allCases.map(\.rawValue), ["ALARM", "NOTIFY", "MUTE"])
    }

    func testLabelsHaveEnglish() throws {
        let path = try XCTUnwrap(Bundle(for: Engine.self).path(forResource: "en", ofType: "lproj"), "英語の翻訳がアプリに入っていない")
        let en = try XCTUnwrap(Bundle(path: path))
        XCTAssertEqual(en.localizedString(forKey: "通知のみ", value: "__missing__", table: nil), "Notify only")
        XCTAssertEqual(en.localizedString(forKey: "鳴らさない", value: "__missing__", table: nil), "Don't ring")
        XCTAssertNotEqual(en.localizedString(forKey: "アラーム", value: "__missing__", table: nil), "__missing__")
    }

    /// 幅 360pt の画面でも、3択の札が行の幅に収まる (カードの余白と行の印を除いて 266pt)
    func testChipsFitNarrowScreenInBothLanguagesAndLargeText() {
        let width: CGFloat = 266
        for language in ["ja", "en"] {
            for type in [DynamicTypeSize.large, .accessibility5] {
                let chips = Chips(items: EventAction.allCases, current: .alarm, onSelect: { _ in }, label: { $0.label })
                    .environment(\.locale, Locale(identifier: language))
                    .dynamicTypeSize(type)
                let size = UIHostingController(rootView: chips)
                    .sizeThatFits(in: CGSize(width: width, height: .greatestFiniteMagnitude))
                XCTAssertLessThanOrEqual(size.width, width + 1, "\(language) \(type)")
            }
        }
    }
}
