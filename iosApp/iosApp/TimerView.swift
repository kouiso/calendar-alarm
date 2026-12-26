import SwiftUI

/// タイマー + ストップウォッチ (Android TimerView と同等)。
struct TimerView: View {
    @EnvironmentObject var engine: Engine
    @EnvironmentObject var store: Store

    enum Mode: String, CaseIterable { case timer = "タイマー", stopwatch = "ストップウォッチ" }
    @State private var mode: Mode

    init(mode: Mode = .timer) {
        _mode = State(initialValue: mode)
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 0) {
                    NightPageTitle(title: Text("タイマー"))
                    VStack(spacing: 22) {
                        // Night UI カスタムセグメント
                        NightSegment(labels: Mode.allCases.map { NSLocalizedString($0.rawValue, comment: "タイマー画面の切り替え") }, selected: Binding(
                            get: { mode == .timer ? 0 : 1 },
                            set: { mode = $0 == 0 ? .timer : .stopwatch }))
                        if mode == .timer { TimerFace() } else { StopwatchFace() }
                    }
                    .padding(.horizontal, 16).padding(.top, 6).padding(.bottom, 16)
                }
            }
            .scrollIndicators(.hidden)
            .background(NightTheme.nightBg.ignoresSafeArea())
        }
    }
}

/// タイマー: 分ピッカー + 開始/取消。鳴動は AlarmKit/通知経由。
struct TimerFace: View {
    /// 選べる分数 (#415)。板と Android と同じ
    static let minuteChoices = Array(1...90)

    @EnvironmentObject var engine: Engine
    @EnvironmentObject var store: Store
    @State private var minutes = 5
    // プリセット選択時の秒数 (分入力とは別系統。90秒等の非分プリセット用)
    @State private var presetSeconds: Int? = nil
    @State private var label = ""
    @State private var showAddPreset = false
    @State private var newPresetLabel = ""
    @State private var running: AlarmInstanceDTO? = nil
    @State private var remaining: Int = 0
    private let ticker = Timer.publish(every: 1, on: .main, in: .common).autoconnect()

    private var palette: AppPalette { AppPalette.byId(store.state.themeId) }

    var body: some View {
        VStack(spacing: 22) {
            NightClockFace {
                if let r = running {
                    VStack(spacing: 4) {
                        Text(Self.mmss(remaining))
                            .font(NightTheme.numFont(48, weight: .light)).monospacedDigit().tracking(-0.03 * 48)
                            .foregroundStyle(NightTheme.onNight)
                        Text(r.title).font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                            .lineLimit(2).multilineTextAlignment(.center).padding(.horizontal, 40)
                    }
                } else {
                    MinuteWheel(values: Self.minuteChoices, selection: Binding(
                        get: { minutes },
                        // 分数入力を動かしたらプリセット選択を外す
                        set: { minutes = $0; presetSeconds = nil }), palette: palette)
                }
            }

            if running == nil {
                presets
                TextField("ラベル", text: $label)
                    .font(NightTheme.font(15))
                    .padding(.horizontal, 14).frame(minHeight: 44)
                    .overlay(RoundedRectangle(cornerRadius: 14).strokeBorder(NightTheme.border, lineWidth: 1))
                Button("開始") {
                    Task {
                        await engine.scheduleTimer(durationMillis: Int64(presetSeconds ?? minutes * 60) * 1_000, label: label)
                        syncRunning()
                    }
                }
                .buttonStyle(NightButtonStyle(palette: palette, height: 64, fontSize: 20))
            } else {
                Button("取消") {
                    if let r = running { Task { await engine.cancelInstance(r.id); syncRunning() } }
                }
                .buttonStyle(NightOutlineButtonStyle())
            }
        }
        .onReceive(ticker) { _ in syncRemaining() }
        .onAppear { syncRunning() }
    }

    /// 定型タイマープリセット (元アプリの料理/仮眠チップ)。長押しで削除。
    private var presets: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                ForEach(Array(store.state.timerPresets.enumerated()), id: \.offset) { _, p in
                    Button {
                        presetSeconds = p.seconds
                        label = p.displayLabel
                    } label: {
                        NightChipLabel(text: Text(verbatim: "\(p.displayLabel) \(p.durationLabel)"), selected: presetSeconds == p.seconds, palette: palette)
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(presetSeconds == p.seconds ? .isSelected : [])
                    .contextMenu {
                        Button("削除", role: .destructive) { store.removeTimerPreset(p) }
                    }
                }
                Button { showAddPreset = true } label: {
                    NightChipLabel(text: Text(Image(systemName: "plus")), palette: palette)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text("プリセットを追加"))
            }
            .padding(.horizontal, 16)
        }
        .scrollIndicators(.hidden)
        // 札は画面の端まで送れるようにする
        .padding(.horizontal, -16)
        .alert("プリセットを追加", isPresented: $showAddPreset) {
            TextField("名前", text: $newPresetLabel)
            Button("保存") {
                let l = newPresetLabel.trimmingCharacters(in: .whitespaces)
                if !l.isEmpty {
                    store.addTimerPreset(TimerPresetDTO(label: l, seconds: minutes * 60))
                }
                newPresetLabel = ""
            }
            Button("戻る", role: .cancel) { newPresetLabel = "" }
        } message: {
            Text("\(minutes)分のプリセット")
        }
    }

    private func syncRunning() {
        let now = Engine.nowMillis
        running = store.state.scheduled.values
            .filter { $0.instance.kind == "TIMER" && $0.state == .pending && $0.instance.triggerAtMillis > now }
            .map { $0.instance }
            .sorted { $0.triggerAtMillis < $1.triggerAtMillis }
            .first
        syncRemaining()
    }
    private func syncRemaining() {
        if let r = running {
            remaining = max(0, Int((r.triggerAtMillis - Engine.nowMillis) / 1000))
            if remaining == 0 { running = nil }
        }
    }
    static func mmss(_ s: Int) -> String { String(format: "%d:%02d", s / 60, s % 60) }
}

/// ストップウォッチ (アプリ前面でのみ動く純粋 UI)。
struct StopwatchFace: View {
    struct LapLine: Equatable {
        /// 記録の通し番号。最初のラップが 1
        let number: Int
        let time: TimeInterval
    }

    /// 見せるラップの数 (#415)。Android と同じ
    static let visibleLapLimit = 5

    /// laps は新しい物が先頭
    static func visibleLaps(_ laps: [TimeInterval]) -> [LapLine] {
        laps.prefix(visibleLapLimit).enumerated().map { LapLine(number: laps.count - $0.offset, time: $0.element) }
    }

    init(laps: [TimeInterval] = []) { _laps = State(initialValue: laps) }

    static func lapTitle(_ number: Int) -> String { String(localized: "ラップ \(number):") }

    @EnvironmentObject var store: Store
    @State private var running = false
    @State private var start: Date? = nil
    @State private var elapsed: TimeInterval = 0
    @State private var laps: [TimeInterval]
    private let ticker = Timer.publish(every: 0.05, on: .main, in: .common).autoconnect()

    var body: some View {
        VStack(spacing: 22) {
            NightClockFace {
                Text(Self.fmt(current))
                    .font(NightTheme.numFont(48, weight: .light)).monospacedDigit().tracking(-0.03 * 48)
                    .foregroundStyle(NightTheme.onNight)
                    .lineLimit(1).minimumScaleFactor(0.6).padding(.horizontal, 28)
            }
            .onReceive(ticker) { _ in }

            NightWeightedRow(weights: [1.3, 1, 1], spacing: 10) {
                Button(running ? LocalizedStringKey("停止") : "開始") {
                    if running { elapsed = current; start = nil } else { start = Date() }
                    running.toggle()
                }
                .buttonStyle(NightButtonStyle(palette: AppPalette.byId(store.state.themeId)))
                Button("ラップ") { laps.insert(current, at: 0) }
                    .buttonStyle(NightOutlineButtonStyle())
                    .disabled(!running)
                Button("リセット", action: reset)
                    .buttonStyle(NightOutlineButtonStyle())
            }

            if !laps.isEmpty {
                VStack(alignment: .leading, spacing: 6) {
                    ForEach(Self.visibleLaps(laps), id: \.number) { line in
                        HStack(alignment: .firstTextBaseline, spacing: 4) {
                            Text(Self.lapTitle(line.number)).font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                            Text(Self.fmt(line.time)).font(NightTheme.numFont(15, weight: .regular)).monospacedDigit().foregroundStyle(NightTheme.onNight)
                        }
                        .accessibilityElement(children: .combine)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 6)
            }
        }
    }

    private var current: TimeInterval { elapsed + (start.map { Date().timeIntervalSince($0) } ?? 0) }
    private func reset() { running = false; elapsed = 0; laps = []; start = nil }

    static func fmt(_ t: TimeInterval) -> String {
        let m = Int(t) / 60, s = Int(t) % 60, c = Int((t.truncatingRemainder(dividingBy: 1)) * 100)
        return String(format: "%d:%02d.%02d", m, s, c)
    }
}

/// 文字盤の目盛り。値は板 d68/tabs.dc.html の .clock と同じ
enum NightClockGeometry {
    struct Tick: Equatable {
        let angleDeg: CGFloat
        let inner: CGFloat
        let outer: CGFloat
        let width: CGFloat
        let major: Bool
    }

    static let size: CGFloat = 248
    static let ringRadius: CGFloat = 123
    /// 細い 60本の後に、太い 12本
    static let ticks: [Tick] =
        (0..<60).map { Tick(angleDeg: CGFloat($0) * 6, inner: 108.5, outer: 116, width: 2.3, major: false) }
        + (0..<12).map { Tick(angleDeg: CGFloat($0) * 30, inner: 102.5, outer: 116, width: 3.8, major: true) }
}

/// タイマーとストップウォッチの文字盤
struct NightClockFace<Content: View>: View {
    @ViewBuilder let content: Content

    var body: some View {
        ZStack {
            Canvas { ctx, size in
                let c = CGPoint(x: size.width / 2, y: size.height / 2)
                let r = NightClockGeometry.ringRadius
                ctx.stroke(Path(ellipseIn: CGRect(x: c.x - r, y: c.y - r, width: r * 2, height: r * 2)),
                           with: .color(NightTheme.divider), lineWidth: 2)
                for tick in NightClockGeometry.ticks {
                    let a = (tick.angleDeg - 90) * .pi / 180
                    var path = Path()
                    path.move(to: CGPoint(x: c.x + cos(a) * tick.inner, y: c.y + sin(a) * tick.inner))
                    path.addLine(to: CGPoint(x: c.x + cos(a) * tick.outer, y: c.y + sin(a) * tick.outer))
                    ctx.stroke(path, with: .color(tick.major ? NightTheme.muted : NightTheme.out.opacity(0.5)), lineWidth: tick.width)
                }
            }
            .accessibilityHidden(true)
            content
        }
        .frame(width: NightClockGeometry.size, height: NightClockGeometry.size)
    }
}

/// 分数を回して選ぶ所 (板 .wh)
struct MinuteWheel: View {
    let values: [Int]
    @Binding var selection: Int
    let palette: AppPalette
    @State private var scrolled: Int?

    static let rowHeight: CGFloat = 44

    init(values: [Int], selection: Binding<Int>, palette: AppPalette) {
        self.values = values
        _selection = selection
        self.palette = palette
        _scrolled = State(initialValue: selection.wrappedValue)
    }

    var body: some View {
        ScrollView(.vertical) {
            LazyVStack(spacing: 0) {
                ForEach(values, id: \.self) { value in
                    row(value).frame(maxWidth: .infinity).frame(height: Self.rowHeight)
                }
            }
            .scrollTargetLayout()
            .padding(.vertical, Self.rowHeight)
        }
        .scrollTargetBehavior(WheelRowSnap(rowHeight: Self.rowHeight))
        .scrollPosition(id: $scrolled, anchor: .center)
        .scrollIndicators(.hidden)
        .frame(width: 150, height: Self.rowHeight * 3)
        .onChange(of: scrolled) { _, value in
            if let value, value != selection { selection = value }
        }
        // WHY: 送る面のままだと、読み上げで1つずつ行をなぞる事になる。システムのホイールと同じく上下で変えられるようにする
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text("分"))
        .accessibilityValue(Text("\(selection)分"))
        .accessibilityAdjustableAction { direction in
            guard let i = values.firstIndex(of: selection) else { return }
            let next = direction == .increment ? i + 1 : i - 1
            if values.indices.contains(next) { scrolled = values[next] }
        }
    }

    @ViewBuilder private func row(_ value: Int) -> some View {
        if value == scrolled {
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                Text(verbatim: "\(value)").font(NightTheme.numFont(56, weight: .light)).foregroundStyle(NightTheme.onNight)
                Text("分").font(NightTheme.font(18, weight: .medium)).foregroundStyle(palette.accent)
            }
            .fixedSize()
        } else {
            Text(verbatim: "\(value)").font(NightTheme.numFont(24, weight: .regular)).foregroundStyle(NightTheme.muted)
        }
    }
}

/// ホイールの行を真ん中で止める。
/// WHY: 上下の余りを contentMargins で作ると、初めの位置が余りの分だけ下へずれる。余りを中身の側に持たせ、行の高さの倍数で止める
struct WheelRowSnap: ScrollTargetBehavior {
    let rowHeight: CGFloat

    func updateTarget(_ target: inout ScrollTarget, context: TargetContext) {
        guard target.anchor != .center else { return }
        target.rect.origin.y = Self.snapped(target.rect.origin.y, rowHeight: rowHeight)
    }

    static func snapped(_ y: CGFloat, rowHeight: CGFloat) -> CGFloat { (y / rowHeight).rounded() * rowHeight }
}

/// 幅を決まった比で分ける横並び。高さは一番高い子にそろえる
struct NightWeightedRow: Layout {
    let weights: [CGFloat]
    let spacing: CGFloat

    static func widths(total: CGFloat, weights: [CGFloat], spacing: CGFloat) -> [CGFloat] {
        let unit = max(0, total - spacing * CGFloat(weights.count - 1)) / weights.reduce(0, +)
        return weights.map { $0 * unit }
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let total = proposal.replacingUnspecifiedDimensions().width
        let widths = Self.widths(total: total, weights: weights, spacing: spacing)
        let heights = zip(subviews, widths).map { $0.sizeThatFits(.init(width: $1, height: nil)).height }
        return CGSize(width: total, height: heights.max() ?? 0)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var x = bounds.minX
        for (subview, width) in zip(subviews, Self.widths(total: bounds.width, weights: weights, spacing: spacing)) {
            subview.place(at: CGPoint(x: x, y: bounds.minY), proposal: .init(width: width, height: bounds.height))
            x += width + spacing
        }
    }
}
