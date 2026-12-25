import SwiftUI
import XCTest
@testable import iosApp

/// 鳴らし方の3択の言葉 (#224)。設定と予定の詳細が同じ `label` を引く
@MainActor
final class EventActionLabelTests: XCTestCase {
    func testLabelsMatchDesignWords() {
        XCTAssertEqual(EventAction.alarm.label, "アラーム（鳴らし方）")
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
        XCTAssertEqual(en.localizedString(forKey: "アラーム（鳴らし方）", value: "__missing__", table: nil), "Alarm")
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

    private func size<V: View>(_ view: V, language: String, type: DynamicTypeSize, width: CGFloat) -> CGSize {
        UIHostingController(rootView: view.environment(\.locale, Locale(identifier: language)).dynamicTypeSize(type))
            .sizeThatFits(in: CGSize(width: width, height: .greatestFiniteMagnitude))
    }

    /// 予定の詳細の3択は、標準の文字では横1列に並べた時と同じ大きさのまま (幅 360pt から余白と印を除いて 284pt)
    func testDetailChipsStayOnOneRowAtStandardText() {
        for language in ["ja", "en"] {
            let row = HStack(spacing: 8) {
                ForEach(EventAction.allCases, id: \.self) { a in
                    Text(a.label).font(NightTheme.font(12, weight: .medium)).padding(.horizontal, 12).padding(.vertical, 7)
                }
            }
            let expected = size(row, language: language, type: .large, width: 284)
            let actual = size(EventActionChips(current: .alarm) { _ in }, language: language, type: .large, width: 284)
            XCTAssertEqual(actual.width, expected.width, accuracy: 1, language)
            XCTAssertEqual(actual.height, expected.height, accuracy: 1, language)
        }
    }

    /// 大きい文字では札ごと次の行へ送り、幅からはみ出さない
    func testDetailChipsWrapAtLargeText() {
        for language in ["ja", "en"] {
            let chips = EventActionChips(current: .alarm) { _ in }
            let large = size(chips, language: language, type: .accessibility2, width: 284)
            let oneRow = size(chips, language: language, type: .accessibility2, width: 5000)
            XCTAssertLessThanOrEqual(large.width, 285, language)
            XCTAssertGreaterThan(large.height, oneRow.height, language)
        }
    }
}
