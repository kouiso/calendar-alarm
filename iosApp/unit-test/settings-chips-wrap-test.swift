import XCTest
import SwiftUI
@testable import iosApp

/// 設定の選ぶ札が、狭い幅や大きい文字でも折り返して全部見えること (#204)
@MainActor
final class SettingsChipsWrapTests: XCTestCase {
    /// 幅 375pt の iPhone で、カードと行の印を除いた札の幅
    private let width: CGFloat = 281
    private let minutes = [-1, 0, 5, 10, 15, 30]

    private func size<V: View>(_ view: V) -> CGSize {
        UIHostingController(rootView: view)
            .sizeThatFits(in: CGSize(width: width, height: .greatestFiniteMagnitude))
    }

    /// NOTE: 字の幅が試験を流す端末の言語で変わらないよう、訳の表に無い短い字を札にする。
    /// 1行の HStack に戻ると、札の中が2行に潰れる (札1枚の約1.6倍の高さ) ので、札2行と間 6pt の高さと合わない
    private func plainChips(_ items: [Int]) -> some View {
        Chips(items: items, current: -1, onSelect: { _ in }, label: { _ in "chip chip" })
    }

    private func minuteChips(_ language: String) -> some View {
        Chips(items: minutes, current: -1, onSelect: { _ in },
              label: { $0 < 0 ? "既定" : ($0 == 0 ? "開始時" : "\($0)分前") })
            .environment(\.locale, Locale(identifier: language))
    }

    func testSixChipsWrapWithinTheWidth() {
        let six = size(plainChips(minutes))
        XCTAssertLessThanOrEqual(six.width, width + 1)
        XCTAssertEqual(six.height, size(plainChips([5])).height * 2 + 6, accuracy: 1)
    }

    func testThreeChipsStayOnOneRow() {
        XCTAssertEqual(size(plainChips([5, 10, 15])).height, size(plainChips([5])).height, accuracy: 1)
    }

    func testMultiChipsWrapWithinTheWidth() {
        func chips(_ items: [Int]) -> some View {
            MultiChips(items: items, isOn: { _ in true }, onToggle: { _ in }, label: { _ in "chip chip" })
        }
        let six = size(chips(minutes))
        XCTAssertLessThanOrEqual(six.width, width + 1)
        XCTAssertEqual(six.height, size(chips([5])).height * 2 + 6, accuracy: 1)
    }

    func testChipsStayInsideTheWidthInBothLanguagesAndLargeText() {
        for language in ["ja", "en"] {
            for type in [DynamicTypeSize.large, .xxxLarge, .accessibility5] {
                XCTAssertLessThanOrEqual(size(minuteChips(language).dynamicTypeSize(type)).width, width + 1, "\(language) \(type)")
            }
        }
    }

    func testSnoozeSectionStaysInsideTheWidthInBothLanguagesAndLargeText() {
        for language in ["ja", "en"] {
            for type in [DynamicTypeSize.large, .accessibility5] {
                for selected in [[], SnoozePresets.defaults, SnoozePresets.choices] {
                    let section = SnoozePresetSection(selected: selected) { _ in }
                        .environment(\.locale, Locale(identifier: language))
                        .dynamicTypeSize(type)
                    XCTAssertLessThanOrEqual(size(section).width, width + 1, "\(language) \(type) \(selected.count)")
                }
            }
        }
    }

    /// 0件の時と上限より多い時は、札の下に説明が1行増える
    func testSnoozeSectionShowsNoteOnlyWhenNeeded() {
        func height(_ selected: [Int]) -> CGFloat {
            size(SnoozePresetSection(selected: selected) { _ in }.environment(\.locale, Locale(identifier: "ja"))).height
        }
        let plain = height(SnoozePresets.defaults)
        XCTAssertGreaterThan(height([]), plain)
        XCTAssertGreaterThan(height(SnoozePresets.choices), plain)
    }

    func testOneChipWiderThanTheRowWrapsItsText() {
        let one = Chips(items: [true], current: true, onSelect: { _ in }, label: { _ in "カレンダーの通知どおり" })
        let normal = size(one)
        let large = size(one.dynamicTypeSize(.accessibility5))
        XCTAssertLessThanOrEqual(large.width, width + 1)
        XCTAssertGreaterThan(large.height, normal.height * 2)
    }
}
