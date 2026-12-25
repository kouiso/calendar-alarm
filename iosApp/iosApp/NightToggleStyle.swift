import SwiftUI

/// 板 .sw の形のスイッチ。52×32、OFF は枠とつまみだけで中は透ける
struct NightToggleStyle: ToggleStyle {
    let palette: AppPalette
    /// WHY: labelsHidden() を付けたかどうかはスタイルから確実には読めない。文字の無い行で文字の場所を取ると、
    /// 行の中の Spacer と幅を分け合って見出しが早く折り返すので、文字を出す行だけ true を渡す
    var showsLabel = false

    /// 描かずに確かめられるよう、寸法は値で持つ
    struct Geometry: Equatable {
        let width: CGFloat
        let height: CGFloat
        let border: CGFloat
        let thumb: CGFloat
        let thumbCenterX: CGFloat
    }

    static let minTouchHeight: CGFloat = 44
    static let disabledOpacity = 0.4

    static func geometry(isOn: Bool) -> Geometry {
        Geometry(width: 52, height: 32, border: isOn ? 0 : 2, thumb: isOn ? 24 : 16, thumbCenterX: isOn ? 36 : 16)
    }

    func makeBody(configuration: Configuration) -> some View {
        HStack(spacing: 8) {
            if showsLabel {
                configuration.label
                Spacer(minLength: 0)
            }
            NightToggleTrack(isOn: configuration.$isOn, palette: palette)
        }
        // WHY: 図形だけの部品は読み上げに何も伝えない。システムの Toggle を代わりに読ませ、
        // 役割・オンとオフ・押せない事を端末の言語のまま伝える
        .accessibilityRepresentation {
            Toggle(isOn: configuration.$isOn) { configuration.label }
                .toggleStyle(.switch)
        }
    }
}

private struct NightToggleTrack: View {
    @Binding var isOn: Bool
    let palette: AppPalette
    @Environment(\.isEnabled) private var isEnabled

    var body: some View {
        let shape = NightToggleStyle.geometry(isOn: isOn)
        let extraTouch = (NightToggleStyle.minTouchHeight - shape.height) / 2
        ZStack(alignment: .leading) {
            Capsule().fill(isOn ? palette.accent : Color.clear)
            Capsule().strokeBorder(isOn ? Color.clear : NightTheme.out, lineWidth: shape.border)
            Circle()
                .fill(isOn ? palette.onAccent : NightTheme.out)
                .frame(width: shape.thumb, height: shape.thumb)
                .padding(.leading, shape.thumbCenterX - shape.thumb / 2)
        }
        .frame(width: shape.width, height: shape.height)
        // WHY: まとめずに薄くすると、つまみの下の地が透けて板と違う色になる
        .compositingGroup()
        .opacity(isEnabled ? 1 : NightToggleStyle.disabledOpacity)
        // WHY: 値を変える側を withAnimation で包むと、その値で出し入れする行まで一緒に動く
        .animation(.easeInOut(duration: 0.15), value: isOn)
        // WHY: 見た目の 32 のままだと指で外しやすい。行の高さは変えずに、押せる高さだけ 44 に広げる
        .padding(.vertical, extraTouch)
        .contentShape(Rectangle())
        .onTapGesture { isOn.toggle() }
        .padding(.vertical, -extraTouch)
    }
}
