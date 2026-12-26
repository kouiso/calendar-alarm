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

    /// 標準の文字では切り替えの形で横1列に出す。幅 360pt から左右の余白を除いて 316pt
    func testDetailSegmentStaysOnOneRowAtStandardText() {
        for language in ["ja", "en"] {
            let segment = NightSegment(labels: EventAction.allCases.map { Text($0.label) }, selected: .constant(0))
            let actual = size(segment, language: language, type: .large, width: 316)
            XCTAssertEqual(actual.width, 316, accuracy: 1, language)
            XCTAssertEqual(actual.height, 44, accuracy: 1, language)
        }
    }

    /// 大きい文字では札ごと次の行へ送り、幅からはみ出さない
    func testDetailChipsWrapAtLargeText() {
        for language in ["ja", "en"] {
            let chips = EventActionChips(current: .alarm, palette: .amber) { _ in }
            let large = size(chips, language: language, type: .accessibility2, width: 316)
            let oneRow = size(chips, language: language, type: .accessibility2, width: 5000)
            XCTAssertLessThanOrEqual(large.width, 317, language)
            XCTAssertGreaterThan(large.height, oneRow.height, language)
        }
    }
}
