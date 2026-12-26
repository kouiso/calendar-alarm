import SwiftUI
import SharedKit

/// 板 (d68/ring.dc.html) の寸法。Android の RingingSlideSpec と同じ値
enum RingingMetrics {
    static let screenTop: CGFloat = 30
    static let screenBottom: CGFloat = 18
    static let sidePad: CGFloat = 24
    static let pillHeight: CGFloat = 36
    static let dial: CGFloat = 240
    static let dialInner: CGFloat = 192
    static let dialTime: CGFloat = 92
    static let dialToStartsIn: CGFloat = 18
    static let startsInToTitle: CGFloat = 6
    static let weatherTop: CGFloat = 8
    static let actsGap: CGFloat = 10
    static let snoozeHeight: CGFloat = 64
    static let presetHeight: CGFloat = 40
    static let presetGap: CGFloat = 6
    static let trackHeight: CGFloat = 72
    static let thumbSize: CGFloat = 60
    static let thumbPad: CGFloat = 6
    static let stopIcon: CGFloat = 20
}

/// 鳴動画面: 日付の札 + 二重の輪と時刻 + 残り + 題 + 天気の札 + スヌーズ / 開閉式の分数 / スライド停止。常に暗い色で出す。
/// CalendarAlarmApp が alertingIds 非空の間アプリ内全画面オーバーレイとして描画する。
/// AlarmKit のシステムカード UI は OS 描画であり本 View ではない (小さい窓対策は全画面前提のまま保持)。
struct RingingView: View {
    @EnvironmentObject var engine: Engine
    @EnvironmentObject var store: Store
    @State private var now = Date()
    @State private var weather: WeatherService.NowForecast? = nil
    @State private var showSnoozePresets: Bool
    private let ticker = Timer.publish(every: 1, on: .main, in: .common).autoconnect()

    /// 引数は試験の差し替え口。アプリは使わない
    init(startsWithPresetsOpen: Bool = false, initialWeather: WeatherService.NowForecast? = nil) {
        _showSnoozePresets = State(initialValue: startsWithPresetsOpen)
        _weather = State(initialValue: initialWeather)
    }

    private var accent: Color {
        AppPalette.byId(store.state.themeId).accent
    }

    /// 表示する鳴動。Set の順序は不定なので、最も古い発火 (同時刻なら id 順) に固定し、
    /// 別の鳴動が加わっても表示中の鳴動が勝手に入れ替わらないようにする
    private var current: AlarmInstanceDTO? {
        engine.alertingIds.compactMap { store.state.scheduled[$0]?.instance }
            .min { ($0.triggerAtMillis, $0.id) < ($1.triggerAtMillis, $1.id) }
    }

    var body: some View {
        ZStack {
            if let w = weather {
                WeatherBackdropView(code: w.current.weatherCode, isDay: w.current.isDay)
            } else {
                NightTheme.nightBg.ignoresSafeArea()
            }
            // 上部(日付/時刻/件名)は窓に応じてスクロール、下部の操作群(スヌーズ/スライド停止)は
            // 常時到達できるようピン留め — 止め方が画面外に逃げるのを防ぐための構造。
            GeometryReader { geo in
            VStack(spacing: 0) {
                ScrollView {
                    VStack(spacing: 0) {
                        // 日付チップ
                        Text(now, format: .dateTime.month(.defaultDigits).day().weekday(.abbreviated))
                            .font(NightTheme.font(13))
                            .foregroundStyle(NightTheme.muted)
                            .ringingPill()
                            .padding(.top, RingingMetrics.screenTop)
                        // 時刻はチップ直下の固定位置に置く。Spacer 中央配置だと窓が
                        // 小さい時にリングがスクロール領域外へ沈み時刻が見えなくなる
                        Spacer(minLength: 8).frame(maxHeight: 48)
                        // 窓が小さい時だけ高さに応じて縮める (レターボックス等の小窓で隠れない)。
                        ZStack {
                            Circle().stroke(accent.opacity(0.30), lineWidth: 1.5)
                                .frame(width: RingingMetrics.dial, height: RingingMetrics.dial)
                            Circle().stroke(accent.opacity(0.18), lineWidth: 1)
                                .frame(width: RingingMetrics.dialInner, height: RingingMetrics.dialInner)
                            Text(DateText.string(.time, now))
                                .font(NightTheme.numFont(RingingMetrics.dialTime, weight: .ultraLight))
                                .tracking(-0.035 * RingingMetrics.dialTime)
                                .foregroundStyle(NightTheme.onNight)
                                // "10:09 AM" のような12時間表記でも、内側の輪の中に1行で収める
                                .lineLimit(1)
                                .minimumScaleFactor(0.3)
                                .frame(maxWidth: RingingMetrics.dialInner - 12)
                                // WHY: 輪の大きさは変わらないので、文字だけ大きくすると時刻が「5:1…」と切れる
                                .dynamicTypeSize(.large)
                                .onReceive(ticker) { now = $0 }
                        }
                        .scaleEffect(min(1, max(0.55, (geo.size.height - 320) / 420)))
                        .padding(.bottom, RingingMetrics.dialToStartsIn)
                        if let inst = current {
                            // 開始までの残り (eventStartMillis は DTO の eventStartMillis 想定)
                            Text(remainingLabel(inst))
                                .font(NightTheme.font(15, weight: .semibold))
                                .foregroundStyle(accent)
                                .padding(.bottom, RingingMetrics.startsInToTitle)
                            Text(inst.title)
                                .nightType(NightType.ringTitle)
                                .foregroundStyle(NightTheme.onNight)
                                .multilineTextAlignment(.center)
                                .lineLimit(2)
                                .padding(.horizontal, 24)
                            if let w = weather {
                                HStack(spacing: 6) {
                                    Image(systemName: WeatherService.icon(w.current.weatherCode))
                                        .font(NightTheme.font(13))
                                        .foregroundStyle(NightTheme.muted)
                                    Text(verbatim: "\(Int(w.current.temperature))°")
                                        .font(NightTheme.numFont(15, weight: .regular))
                                        .foregroundStyle(NightTheme.onNight)
                                }
                                .ringingPill()
                                .padding(.top, RingingMetrics.weatherTop)
                            }
                        }
                        Spacer(minLength: 8)
                    }
                    .frame(maxWidth: .infinity, minHeight: geo.size.height - 280)
                }
                .scrollBounceBehavior(.basedOnSize)
                if let inst = current {
                    // スヌーズは大きい1ボタンのみ: プリセット常時表示は押し間違いの元なので畳む
                    Button { engine.snooze(inst) } label: {
                        Text("スヌーズ \(inst.snoozeMinutes)分")
                            .nightType(NightType.snooze)
                            .foregroundStyle(NightTheme.onNight)
                            .lineLimit(1).minimumScaleFactor(0.4)
                            .padding(.horizontal, 16)
                            .frame(maxWidth: .infinity).frame(height: RingingMetrics.snoozeHeight)
                            .background(Color.white.opacity(0.08), in: Capsule())
                    }
                    .padding(.horizontal, RingingMetrics.sidePad)
                    // 別分数スヌーズは開閉式: 「スヌーズ時間を選ぶ」タップ時のみチップを展開。
                    // 設定で候補を全部外した時は、押しても何も出ない開閉ボタンを出さない。
                    // 窓が低すぎる時も出さない: チップを開くと固定した操作群が約 290pt になり、
                    // 上の時刻と件名のスクロール領域が潰れるため (窓 320pt だと 1pt まで)。停止の丸はこの判定に関わらず窓に残る
                    let presets = SnoozePresets.onRingingScreen(store.state.snoozePresets)
                    let canChoose = RingingLayout.showsPresetToggle(presets: presets, windowHeight: geo.size.height)
                    if canChoose {
                        Button {
                            withAnimation(.easeInOut(duration: 0.15)) { showSnoozePresets.toggle() }
                        } label: {
                            HStack(spacing: 6) {
                                Text("スヌーズ時間を選ぶ").font(NightTheme.font(14, weight: .medium))
                                Image(systemName: showSnoozePresets ? "chevron.up" : "chevron.down")
                                    .font(.system(size: 13, weight: .semibold))
                                    .frame(width: 16, height: 16)
                                    .accessibilityHidden(true)
                            }
                            .foregroundStyle(NightTheme.muted)
                            .padding(.horizontal, 12)
                            .frame(minHeight: 40)
                        }
                        .padding(.top, RingingMetrics.actsGap)
                    }
                    if showSnoozePresets && canChoose {
                        HStack(spacing: RingingMetrics.presetGap) {
                            ForEach(presets, id: \.self) { m in
                                Button { engine.snooze(inst, minutes: m) } label: {
                                    Text("+\(m)分")
                                        .font(NightTheme.font(13))
                                        .foregroundStyle(NightTheme.onNight)
                                        .lineLimit(1).minimumScaleFactor(0.4)
                                        .padding(.horizontal, 4)
                                        .frame(maxWidth: .infinity).frame(height: RingingMetrics.presetHeight)
                                        .background(Color.white.opacity(0.08), in: RoundedRectangle(cornerRadius: 14))
                                }
                            }
                        }
                        .padding(.horizontal, RingingMetrics.sidePad).padding(.top, RingingMetrics.actsGap)
                    }
                    // 停止はスライド式: 誤タップで止まらないよう左端の丸を右へドラッグ
                    SlideToStop(accent: accent, onAccent: AppPalette.byId(store.state.themeId).onAccent) {
                        engine.dismiss(inst)
                        // dismiss 失敗時 (silence 拒否) は id が alertingIds に残る。
                        // 画面が残る以上、スライダーの丸を戻して再操作させるため成否を返す
                        return !engine.alertingIds.contains(inst.id)
                    }
                    // 鳴動ごとに丸の状態を分ける: 同時に鳴る別アラームへ切り替わった時に
                    // 前の鳴動の「右端に貼り付いた丸」を引き継がない
                    .id(inst.id)
                    .padding(.vertical, RingingMetrics.actsGap)
                    Text("Calendar Alarm")
                        .font(NightTheme.font(12))
                        .foregroundStyle(NightTheme.muted)
                        .padding(.bottom, RingingMetrics.screenBottom)
                }
            }
            }
        }
        .task {
            let loc = store.state.weatherLocation
            guard store.state.weatherOnAlarmScreen, !loc.isEmpty else { return }
            weather = await WeatherService.retrying { await WeatherService().now(for: loc, hours: 1) }
        }
        // 鳴動画面は端末設定に依らず常時ダーク固定 (半睡状態で眩しくしないため)。
        // NightTheme.adaptive は userInterfaceStyle を見るので階層ごと dark に倒す。
        .environment(\.colorScheme, .dark)
    }

    private func remainingLabel(_ inst: AlarmInstanceDTO) -> String {
        if let start = inst.eventStartMillis {
            let remain = Date(timeIntervalSince1970: TimeInterval(start) / 1000).timeIntervalSince(now)
            if remain > 0 { return String(localized: "\(Int((remain + 30) / 60))分後に開始") }
        }
        return String(localized: "まもなく開始")
    }
}

private extension View {
    /// 日付と天気の札 (板 .pill)
    func ringingPill() -> some View {
        padding(.horizontal, 16)
            .frame(minHeight: RingingMetrics.pillHeight)
            .background(Color.white.opacity(0.08), in: Capsule())
            .overlay(Capsule().strokeBorder(Color.white.opacity(0.06), lineWidth: 1))
    }
}

/// 鳴動画面の寸法に関する決まり。下に固定した操作群が背伸びして、上の時刻と件名の領域が潰れるのを防ぐ
enum RingingLayout {
    /// 「スヌーズ時間を選ぶ」を出す窓の最低の高さ (pt)。安全領域を除いた、画面の部品が見る高さで比べる。
    /// 固定した操作群は、開いたチップ込みで約 290pt (RingingWindowRenderTests が測る)。
    /// これを引いても上のスクロール領域に 220pt 以上残る高さにしてある。
    /// これより低い窓では、既定のスヌーズと停止だけを残す
    static let minHeightForPresetPicker: CGFloat = 520

    static func showsPresetPicker(windowHeight: CGFloat) -> Bool {
        windowHeight >= minHeightForPresetPicker
    }

    /// 「スヌーズ時間を選ぶ」の開閉ボタンを出すか。選べる分数が 1 つも無い時は、押しても何も出ない死んだボタンになるので出さない
    static func showsPresetToggle(presets: [Int], windowHeight: CGFloat) -> Bool {
        !presets.isEmpty && showsPresetPicker(windowHeight: windowHeight)
    }
}

/// スライド停止の指の判定。閾値と掴める幅は Android と同じ shared の SlideToStopRule を読む
enum SlideToStopLogic {
    /// トラック左端から [startX] の所に指を置いた時、丸を掴んだことにするか
    static func isGrab(startX: CGFloat, thumbSize: CGFloat, pad: CGFloat) -> Bool {
        SlideToStopRule.shared.isGrab(startX: Float(startX), thumbSize: Float(thumbSize), pad: Float(pad))
    }

    /// 指を離した後の丸の位置。止める位置まで引けていて、かつ止められた時だけ右端 (1) に残す。
    /// 止められなかった時は左端 (0) へ戻す: 掴める所は左端なので、右に残すともう一度引けない
    static func releasedProgress(_ progress: CGFloat, stop: () -> Bool) -> CGFloat {
        guard SlideToStopRule.shared.shouldStop(progress: Float(progress)) else { return 0 }
        return stop() ? 1 : 0
    }
}

/// 「スライドして停止」トラック。左端の丸を右へドラッグし、トラック幅の80%を
/// 超えた時点で停止を実行する (誤タップ防止の閾値)。VoiceOver では
/// accessibilityRepresentation で「停止」ボタンとして公開し、ダブルタップで止まる。
private struct SlideToStop: View {
    let accent: Color
    let onAccent: Color
    /// 停止実行。true=停止成功 (画面が閉じる) / false=失敗で鳴動継続 (丸を戻して再操作させる)
    let onStop: () -> Bool
    @State private var progress: CGFloat = 0
    private let thumbSize = RingingMetrics.thumbSize
    private let pad = RingingMetrics.thumbPad

    var body: some View {
        GeometryReader { geo in
            let travel = max(geo.size.width - thumbSize - pad * 2, 1)
            // 式を modifier の引数に直接置くと、Xcode 26 で .font が曖昧と判定される
            let labelOpacity = Double(max(0, 1 - progress * 1.2))
            ZStack(alignment: .leading) {
                Capsule().fill(Color.white.opacity(0.08))
                Capsule().strokeBorder(accent.opacity(0.30), lineWidth: 1)
                Text("スライドして停止")
                    .font(NightTheme.font(17, weight: .semibold))
                    .foregroundStyle(NightTheme.onNight)
                    .lineLimit(1).minimumScaleFactor(0.4)
                    .padding(.horizontal, 12)
                    .frame(maxWidth: .infinity)
                    // 溝の全体の中央に置くと、長い文字が丸の下に潜る
                    .padding(.leading, pad + thumbSize)
                    .opacity(labelOpacity)
                Circle()
                    .fill(accent)
                    .frame(width: thumbSize, height: thumbSize)
                    // 丸の中は停止の■ (デザイン正本: 矢印ではなく停止アイコン)
                    .overlay(
                        RoundedRectangle(cornerRadius: 4)
                            .fill(onAccent)
                            .frame(width: RingingMetrics.stopIcon, height: RingingMetrics.stopIcon)
                    )
                    .padding(.leading, pad)
                    .offset(x: progress * travel)
            }
            .contentShape(Capsule())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { value in
                        // 掴み始めが丸の外 (トラック右側等) なら無効: 画面のどこでも
                        // 横スワイプが効くと意図しない停止につながるため起点を縛る
                        guard SlideToStopLogic.isGrab(startX: value.startLocation.x, thumbSize: thumbSize, pad: pad) else { return }
                        progress = min(max(value.translation.width / travel, 0), 1)
                    }
                    .onEnded { value in
                        // 掴み始めが丸の外のジェスチャー (取り消しで残った progress を含む) では停止しない
                        guard SlideToStopLogic.isGrab(startX: value.startLocation.x, thumbSize: thumbSize, pad: pad) else {
                            withAnimation(.easeOut(duration: 0.15)) { progress = 0 }
                            return
                        }
                        let released = SlideToStopLogic.releasedProgress(progress, stop: onStop)
                        withAnimation(.easeOut(duration: 0.15)) { progress = released }
                    }
            )
        }
        .frame(height: RingingMetrics.trackHeight)
        .padding(.horizontal, RingingMetrics.sidePad)
        .accessibilityRepresentation {
            Button("停止") { _ = onStop() }
        }
    }
}
