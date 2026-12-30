import SwiftUI

/// アプリを開いた時に、足りない許可を1つずつ自動で頼む (局長決定 2026-10-17 の1。Android の PermissionAsker と同じ流れ)。
/// 1画面に1つだけ出し、残りの数は数えない。設定アプリから戻っても未許可なら一度だけ
/// 「まだオフのまま」で頼み直し、「あとで」を押されたらこの起動中はもう頼まない。
/// 断られた後は設定の権限画面 (PermissionsView) から全部許可・個別に直せる。
@MainActor
final class PermissionAsker: ObservableObject {
    enum Action { case cta, later }

    @Published var current: AppPermission?
    @Published var showReady = false

    private var stopped = false
    private var asked: AppPermission?
    private var retried: Set<AppPermission> = []
    private var askedAny = false
    private var readyShown = false
    // OS のダイアログを閉じた時も前面復帰が来るので、判定の重なりを防ぐ
    private var busy = false

    /// 頼み直し (一度頼んだのにまだオフ) の表示にするか。
    func isRetry(_ p: AppPermission) -> Bool { asked == p }

    /// 今の許可状態を読み直して、次に頼む許可を決める。
    func advance(center: PermissionCenter, engine: Engine) async {
        guard !busy else { return }
        busy = true
        defer { busy = false }
        await center.refresh(engine)
        if stopped { current = nil; return }
        let states = center.states
        let retry = asked.map { states[$0] != .granted } ?? false
        if retry, let a = asked, retried.contains(a) {
            // 頼み直しても戻ってきた = 断られた。ここで止めて権限画面に任せる
            stopped = true
            current = nil
            return
        }
        let next = retry ? asked : PermissionPlan.next(states, declined: [])
        if next == nil {
            current = nil
            if askedAny && !readyShown {
                readyShown = true
                showReady = true
            }
            return
        }
        if !retry { asked = nil }
        current = next
    }

    func handle(_ action: Action, for p: AppPermission, center: PermissionCenter, engine: Engine) async {
        switch action {
        case .later:
            stopped = true
            current = nil
        case .cta:
            if asked == p { retried.insert(p) }
            asked = p
            askedAny = true
            current = nil
            let opensSettings = center.states[p] == .denied
            await center.request(p, engine)
            // 設定アプリを開いた時は、戻ってきた時の前面復帰で判定する (今判定すると戻る前に「断られた」扱いになる)
            if !opensSettings { await advance(center: center, engine: engine) }
        }
    }
}

extension PermissionAsker {
    /// 準備完了のシートの「10秒後に鳴らしてみる」。シートを閉じてから予約し、断られたら知らせる
    func ringTest(engine: Engine, toast: ToastCenter) async {
        showReady = false
        let booking = await engine.bookTimer(durationMillis: TestRingButton.delayMillis, label: String(localized: "テスト鳴動"))
        if let message = TestRingButton.message(for: booking) { toast.show(message) }
    }
}

/// 許可を頼むシートの印の色。頼み直しは注意、全部そろったら完了の色にする
enum AskTone {
    case accent, warn, ok

    func icon(_ palette: AppPalette) -> Color {
        switch self {
        case .accent: return palette.accent
        case .warn: return NightTheme.statusWarn
        case .ok: return NightTheme.statusOk
        }
    }

    func ring(_ palette: AppPalette) -> Color {
        let color = UIColor(icon(palette))
        let (dark, light): (CGFloat, CGFloat) = self == .accent ? (0.30, 0.26) : (0.32, 0.28)
        return Color(UIColor { trait in
            color.resolvedColor(with: trait).withAlphaComponent(trait.userInterfaceStyle == .dark ? dark : light)
        })
    }
}

/// 許可を頼むシートと準備完了のシートの形 (板 d68/ask.dc.html の .sheet、#351)
struct AskSheetLayout: View {
    /// 外からの試験が部品を探す名前の頭
    let id: String
    let systemImage: String
    let tone: AskTone
    let palette: AppPalette
    let title: Text
    let message: Text
    let cta: LocalizedStringKey
    let later: LocalizedStringKey
    let onCta: () -> Void
    let onLater: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            NightSheetHandle()
            // NOTE: 頼むシートは引いて閉じられない。大きい文字でもボタンに届くよう、中身を送れるようにする
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    NightIconRings(systemImage: systemImage, ring: tone.ring(palette), icon: tone.icon(palette))
                    title.font(NightTheme.font(21, weight: .semibold)).foregroundStyle(NightTheme.onNight)
                    message.font(NightTheme.font(14)).lineSpacing(3).foregroundStyle(NightTheme.muted)
                    Button(action: onCta) { Text(cta) }
                        .buttonStyle(NightButtonStyle(palette: palette))
                        .accessibilityIdentifier("\(id).cta")
                        .padding(.top, 4)
                    Button(action: onLater) {
                        Text(later)
                            .font(NightTheme.font(14, weight: .medium))
                            .foregroundStyle(NightTheme.muted)
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("\(id).later")
                }
                .padding(.horizontal, 22).padding(.bottom, 26)
            }
            .scrollBounceBehavior(.basedOnSize)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .background(NightTheme.nightSurface.ignoresSafeArea())
        .presentationDetents([.medium])
        .presentationCornerRadius(28)
        .presentationBackground(NightTheme.nightSurface)
        // OS のつまみは色と大きさを変えられないので、板のつまみを中に描く
        .presentationDragIndicator(.hidden)
    }
}

/// 1つの許可を頼むシート。
struct PermissionAskSheet: View {
    let permission: AppPermission
    let retry: Bool
    /// 一度断られていて、OS のダイアログでは頼めない (設定アプリで直す) か
    let needsSettings: Bool
    let palette: AppPalette
    let onAction: (PermissionAsker.Action) -> Void

    var body: some View {
        // 頼む文言は AppPermission が日本語の文字列で持つので、その文字列を鍵にして訳を引く
        AskSheetLayout(
            id: "permission", systemImage: permission.icon, tone: retry ? .warn : .accent, palette: palette,
            title: Text(retry ? "まだオフのまま" : LocalizedStringKey(permission.askTitle)),
            message: Text(retry
                ? "設定の「\(NSLocalizedString(permission.label, comment: ""))」をオンにすると、\(NSLocalizedString(permission.reason, comment: ""))。"
                : LocalizedStringKey(permission.askBody)),
            cta: retry ? "もう一度設定を開く" : (needsSettings ? "設定でオンにする" : "許可する"),
            later: "あとで",
            onCta: { onAction(.cta) },
            onLater: { onAction(.later) }
        )
        // 選ばずに閉じると「あとで」と区別できないので、どちらかを押してもらう
        .interactiveDismissDisabled(true)
    }
}

/// 全部そろった時に、一度鳴らして止まるか確かめてもらうシート。
struct ReadySheet: View {
    let palette: AppPalette
    let onTest: () -> Void
    let onClose: () -> Void

    var body: some View {
        AskSheetLayout(
            id: "ready", systemImage: "checkmark", tone: .ok, palette: palette,
            title: Text("これで、鳴ってすぐ止められる"),
            message: Text("一度鳴らして、止まるか確かめておくと安心。"),
            cta: "10秒後に鳴らしてみる", later: "閉じる", onCta: onTest, onLater: onClose
        )
    }
}
