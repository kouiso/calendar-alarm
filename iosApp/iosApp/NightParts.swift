import SwiftUI

// 板 (design/asset の CSS) の共通の値。複数の画面で使う物をここに集める

extension NightTheme {
    /// --out: 選ぶ部品の OFF の枠とつまみ
    static let out = adaptive(dark: 0x7B8494, light: 0x737B8A)
    /// --hair: 面の境の細い線
    static let hair = Color(UIColor { trait in
        trait.userInterfaceStyle == .dark ? UIColor(white: 1, alpha: 0.06) : UIColor(Color(hex: 0x14171F)).withAlphaComponent(0.07)
    })
    /// --acs: テーマ色の薄い塗り
    static func soft(_ accent: Color) -> Color {
        Color(UIColor { trait in
            UIColor(accent).resolvedColor(with: trait).withAlphaComponent(trait.userInterfaceStyle == .dark ? 0.15 : 0.10)
        })
    }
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
            .nightType(NightType.pageTitle)
            .foregroundStyle(NightTheme.onNight)
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityAddTraits(.isHeader)
            .padding(.top, 26).padding(.bottom, 8).padding(.horizontal, 20)
    }
}

/// 板 .card: 1つのまとまりの面
struct NightCard<Content: View>: View {
    var padding = EdgeInsets(top: 14, leading: 16, bottom: 14, trailing: 16)
    @ViewBuilder let content: Content

    var body: some View {
        content
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(padding)
            .background(NightTheme.nightSurface, in: RoundedRectangle(cornerRadius: 20))
            .overlay(RoundedRectangle(cornerRadius: 20).strokeBorder(NightTheme.hair, lineWidth: 1))
    }
}

/// 板 .d: 曜日の丸
struct NightDayCircle: View {
    let label: String
    let selected: Bool
    let palette: AppPalette
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(label)
                .font(NightTheme.font(13, weight: selected ? .semibold : .medium))
                .foregroundStyle(selected ? palette.onAccent : NightTheme.onNight)
                .padding(4)
                .frame(minWidth: 36, minHeight: 36)
                .background(selected ? palette.accent : NightTheme.raised, in: Capsule())
                // NOTE: 見た目は36のまま、押せる所を44にする
                .contentShape(Rectangle().inset(by: -4))
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

/// 板 .sk: 押せない小さい札
struct NightBadge: View {
    let text: Text

    var body: some View {
        text
            .font(NightTheme.font(11))
            .foregroundStyle(NightTheme.muted)
            .padding(.horizontal, 8)
            .frame(minHeight: 22)
            .overlay(RoundedRectangle(cornerRadius: 11).strokeBorder(NightTheme.border, lineWidth: 1))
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

/// 行の間の線 (板 --div)
struct NightDivider: View {
    var body: some View {
        Rectangle().fill(NightTheme.divider).frame(height: 1).accessibilityHidden(true)
    }
}

/// 板 .hero の右上の二重の輪。位置は欄の右上の角から測る
struct NightHeroRings: View {
    struct Ring: Equatable {
        let fromRight: CGFloat
        let fromTop: CGFloat
        let radius: CGFloat
        let opacity: Double
    }

    static let rings = [
        Ring(fromRight: 65, fromTop: 41, radius: 73.5, opacity: 1),
        Ring(fromRight: 65, fromTop: 41, radius: 51.5, opacity: 0.6),
    ]

    let color: Color

    var body: some View {
        Canvas { context, size in
            for ring in Self.rings {
                let box = CGRect(x: size.width - ring.fromRight - ring.radius, y: ring.fromTop - ring.radius,
                                 width: ring.radius * 2, height: ring.radius * 2)
                context.stroke(Path(ellipseIn: box), with: .color(color.opacity(ring.opacity)), lineWidth: 1)
            }
        }
        .accessibilityHidden(true)
    }
}

/// 板 .hero の面。テーマ色の薄い塗りと輪を、中身の後ろに敷く
private struct NightHeroSurface: ViewModifier {
    @Environment(\.colorScheme) private var scheme
    let accent: Color

    func body(content: Content) -> some View {
        let dark = scheme == .dark
        content
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 18).padding(.vertical, 14)
            .background {
                ZStack {
                    NightTheme.soft(accent)
                    NightHeroRings(color: accent.opacity(dark ? 0.30 : 0.26))
                }
                .clipShape(RoundedRectangle(cornerRadius: 22))
            }
    }
}

extension View {
    func nightHero(accent: Color) -> some View { modifier(NightHeroSurface(accent: accent)) }
}

/// 板 .banner.ng: 足りない事・起きた事を知らせる帯。action は押せる言葉で、押す動きは呼び出し側が付ける
struct NightBanner<Action: View>: View {
    let message: Text
    @ViewBuilder let action: Action

    var body: some View {
        HStack(spacing: 10) {
            message
                .font(NightTheme.font(13, weight: .medium))
                .frame(maxWidth: .infinity, alignment: .leading)
            action
                .font(NightTheme.font(13, weight: .semibold))
                .padding(.horizontal, 10)
                .frame(minHeight: 44)
                .contentShape(Rectangle())
        }
        .foregroundStyle(NightTheme.statusWarn)
        .padding(.leading, 14).padding(.trailing, 10).padding(.vertical, 8)
        .frame(minHeight: 56)
        .background(NightTheme.statusWarnBackground, in: RoundedRectangle(cornerRadius: 16))
        .contentShape(RoundedRectangle(cornerRadius: 16))
    }
}

/// 板 .live: 鳴動の状態の点と1行
struct RingStatusLine: View {
    @Environment(\.dynamicTypeSize) private var typeSize
    let status: RingStatusSummary

    var body: some View {
        HStack(spacing: 10) {
            Circle()
                .fill(status.isWarning ? NightTheme.statusWarn : NightTheme.statusOk)
                .frame(width: 8, height: 8)
                .background(Circle().fill(status.isWarning ? NightTheme.statusWarnBackground : NightTheme.statusOkBackground).padding(-4))
                .padding(.leading, status.isNoAlarm ? 0 : 4)
                .accessibilityHidden(true)
            Text(status.line)
                .font(NightTheme.font(12))
                .foregroundStyle(NightTheme.muted)
                // 大きい文字で2行に収めると「鳴らないことがあ…」と警告の終わりが切れる
                .lineLimit(typeSize >= .xxLarge ? nil : 2)
                .accessibilityLabel("鳴動の状態: \(status.line)")
        }
    }
}
