import SwiftUI

/// 板の文字の型 (#406)。色は入れない。Android の NightType.kt と同じ値
struct NightTextSpec: Equatable {
    let size: CGFloat
    let weight: Font.Weight
    /// 字間 (pt)。板の em に大きさを掛けた値
    var tracking: CGFloat = 0
    /// true は時刻の書体 (Outfit)
    var numeric = false

    var font: Font { numeric ? NightTheme.numFont(size, weight: weight) : NightTheme.font(size, weight: weight) }
}

enum NightType {
    static let pageTitle = NightTextSpec(size: 27, weight: .semibold)
    static let heroTime = NightTextSpec(size: 44, weight: .light, tracking: -0.88, numeric: true)
    /// 12時間表記の「10:44 PM」を 44 で書くと題の幅が残らないので、板の無いこの表記だけ小さくする
    static let heroTimeTwelveHour = NightTextSpec(size: 26, weight: .light, tracking: -0.52, numeric: true)
    static let eyebrow = NightTextSpec(size: 11, weight: .semibold, tracking: 1.54)
    static let sheetTitle = NightTextSpec(size: 25, weight: .semibold)
    static let rowTitle = NightTextSpec(size: 15, weight: .medium)
    static let ringTitle = NightTextSpec(size: 25, weight: .semibold)
    static let snooze = NightTextSpec(size: 19, weight: .semibold)
    static let repeatLabel = NightTextSpec(size: 14, weight: .medium)
    static let caption = NightTextSpec(size: 11, weight: .regular)
}

extension View {
    func nightType(_ spec: NightTextSpec) -> some View {
        font(spec.font).tracking(spec.tracking)
    }
}
