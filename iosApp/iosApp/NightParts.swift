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

/// 板 .btn: 画面で一番大事な操作の、全幅のボタン
struct NightButtonStyle: ButtonStyle {
    let palette: AppPalette
    var height: CGFloat = 52
    var fontSize: CGFloat = 16

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(NightTheme.font(fontSize, weight: .semibold))
            .multilineTextAlignment(.center)
            .foregroundStyle(palette.onAccent)
            .padding(.horizontal, 16).padding(.vertical, 8)
            .frame(maxWidth: .infinity, minHeight: height)
            .background(palette.accent, in: RoundedRectangle(cornerRadius: height / 2))
            .opacity(configuration.isPressed ? 0.8 : 1)
    }
}

/// 板 .ob: 枠だけのボタン
struct NightOutlineButtonStyle: ButtonStyle {
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(NightTheme.font(15, weight: .medium))
            .lineLimit(1).minimumScaleFactor(0.6)
            .foregroundStyle(NightTheme.onNight)
            .padding(.horizontal, 10)
            .frame(maxWidth: .infinity, minHeight: 52)
            .overlay(RoundedRectangle(cornerRadius: 26).strokeBorder(NightTheme.out, lineWidth: 1))
            .contentShape(RoundedRectangle(cornerRadius: 26))
            .opacity(isEnabled ? (configuration.isPressed ? 0.6 : 1) : 0.45)
    }
}

/// 板 .c: 選ぶ札
struct NightChipLabel: View {
    let text: Text
    var selected = false
    let palette: AppPalette

    var body: some View {
        text
            .font(NightTheme.font(13, weight: selected ? .semibold : .medium))
            .foregroundStyle(selected ? palette.onAccent : NightTheme.onNight)
            .padding(.horizontal, 15).frame(minHeight: 44)
            .background(selected ? palette.accent : NightTheme.raised, in: RoundedRectangle(cornerRadius: 20))
            .overlay {
                if !selected { RoundedRectangle(cornerRadius: 20).strokeBorder(NightTheme.hair, lineWidth: 1) }
            }
    }
}

/// 板 .top.pl の .h1.lg: タブの画面の題
struct NightPageTitle: View {
    let title: Text

    var body: some View {
        title
            .font(NightTheme.font(27, weight: .semibold))
            .foregroundStyle(NightTheme.onNight)
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityAddTraits(.isHeader)
            .padding(.top, 26).padding(.bottom, 8).padding(.horizontal, 20)
    }
}

/// 板 .card.ls: 行を並べる面
struct NightListCard<Content: View>: View {
    @ViewBuilder let content: Content

    var body: some View {
        VStack(spacing: 0) { content }
            .padding(.vertical, 4).padding(.horizontal, 16)
            .background(NightTheme.nightSurface, in: RoundedRectangle(cornerRadius: 20))
            .overlay(RoundedRectangle(cornerRadius: 20).strokeBorder(NightTheme.hair, lineWidth: 1))
    }
}

/// 板 .sheet::before: シートのつまみ
struct NightSheetHandle: View {
    var body: some View {
        RoundedRectangle(cornerRadius: 2)
            .fill(NightTheme.border)
            .frame(width: 36, height: 4)
            .padding(.top, 12).padding(.bottom, 18)
            .frame(maxWidth: .infinity)
            .accessibilityHidden(true)
    }
}

/// 板 .ico: 二重の輪の中の印
struct NightIconRings: View {
    let systemImage: String
    let ring: Color
    let icon: Color

    var body: some View {
        Image(systemName: systemImage)
            .resizable().scaledToFit()
            .frame(width: 28, height: 28)
            .foregroundStyle(icon)
            .frame(width: 60, height: 60)
            .overlay(Circle().strokeBorder(ring, lineWidth: 1))
            .padding(10)
            .overlay(Circle().strokeBorder(ring.opacity(0.5), lineWidth: 1))
            .accessibilityHidden(true)
    }
}
