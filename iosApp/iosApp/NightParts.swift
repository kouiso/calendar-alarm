import SwiftUI

// 板 (design/asset の CSS) の共通の値。複数の画面で使う物をここに集める

extension NightTheme {
    /// --out: 選ぶ部品の OFF の枠とつまみ
    static let out = adaptive(dark: 0x7B8494, light: 0x737B8A)
    /// --hair: 面の境の細い線
    static let hair = Color(UIColor { trait in
        trait.userInterfaceStyle == .dark ? UIColor(white: 1, alpha: 0.06) : UIColor(Color(hex: 0x14171F)).withAlphaComponent(0.07)
    })
}

extension AppPalette {
    /// --onac: accent の上に載せる色。Android 版 Palettes.kt の onPrimary と同値
    var onAccent: Color {
        switch self {
        case .indigo: return NightTheme.adaptive(dark: 0x26247A, light: 0xFFFFFF)
        case .amber: return NightTheme.adaptive(dark: 0x4A2800, light: 0xFFFFFF)
        case .forest: return NightTheme.adaptive(dark: 0x0E3900, light: 0xFFFFFF)
        case .ocean: return NightTheme.adaptive(dark: 0x003350, light: 0xFFFFFF)
        case .rose: return NightTheme.adaptive(dark: 0x66013A, light: 0xFFFFFF)
        case .violet: return NightTheme.adaptive(dark: 0x431F66, light: 0xFFFFFF)
        case .mono: return NightTheme.adaptive(dark: 0x2C2C2C, light: 0xFFFFFF)
        case .sky: return NightTheme.adaptive(dark: 0x003258, light: 0xFFFFFF)
        case .orange: return NightTheme.adaptive(dark: 0x4C2700, light: 0xFFFFFF)
        case .sakura: return NightTheme.adaptive(dark: 0x5E1133, light: 0xFFFFFF)
        }
    }
}
