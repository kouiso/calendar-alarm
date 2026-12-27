import SwiftUI

/// 「鳴る時刻」の線の点の出どころ。名前はこの順に並べる
enum RingTimeSource: CaseIterable {
    case app, google, event

    func name(bundle: Bundle = .main) -> String {
        switch self {
        case .app: String(localized: "アプリ", bundle: bundle)
        case .google: String(localized: "Google", bundle: bundle)
        // NOTE: 「予定」の鍵は下タブの名前が使っていて、英語が Agenda になる
        case .event: String(localized: "予定（出どころ）", bundle: bundle)
        }
    }
}

/// 「鳴る時刻」の線に置く点。minuteOfDay は例の予定 (9:00) に当てはめた時刻
struct RingTimePoint: Equatable, Identifiable {
    let minuteOfDay: Int
    let sources: [RingTimeSource]

    var id: Int { minuteOfDay }

    func names(bundle: Bundle = .main) -> String {
        sources.map { $0.name(bundle: bundle) }
            .joined(separator: String(localized: "・（出どころの区切り）", bundle: bundle))
    }
}

/// 設定の「鳴らす時刻」の計算 (#207)。Android の SettingsScreen.kt と同じ決まり
enum RingTimePreview {
    /// 線に置く点を早い順に返す。同じ時刻は1つにまとめ、最後は必ず予定の点になる。
    /// minutesBefore が nil なら、アプリの時刻では鳴らさない (「カレンダーの通知どおり」, #482)
    static func points(minutesBefore: Int?, followCalendar: Bool) -> [RingTimePoint] {
        let event = SettingsPreviewBridge.sampleEventMinute
        var sources: [Int: [RingTimeSource]] = [:]
        if let minutesBefore { sources[event - minutesBefore, default: []].append(.app) }
        if followCalendar { sources[event - SettingsPreviewBridge.sampleGoogleReminderMinutes, default: []].append(.google) }
        sources[event, default: []].append(.event)
        return sources.keys.sorted().map { RingTimePoint(minuteOfDay: $0, sources: sources[$0] ?? []) }
    }

    /// 既定の動作の時刻が、設定のせいで鳴らないか。「すべてミュート」が止めるのはアラームだけ (AlarmExpander と同じ)
    static func silenced(action: String, muteAll: Bool) -> Bool {
        action == EventAction.mute.rawValue || (muteAll && action == EventAction.alarm.rawValue)
    }

    /// 点を置く位置。左からの割合。予定の点はいつも右端の近くに置く
    static func fractions(count: Int) -> [CGFloat] { Array([0.2, 0.56, 0.92].suffix(count)) }

    /// 「予定ごとに1つ」の札。
    /// WHY: 前の版は30分前も選べた。保存した値の札が無いと、今の設定が画面から読めない
    static func choices(saved: Int) -> [Int] {
        let base = [0, 5, 10, 15]
        return base.contains(saved) ? base : base + [saved]
    }

    /// 「（前日 9:00 にも鳴る）」に入れる時刻の文字。追加リマインダーが無ければ nil
    static func extraTimesText(_ offsets: [Int], bundle: Bundle = .main, locale: Locale = .current) -> String? {
        guard !offsets.isEmpty else { return nil }
        return offsets.sorted().map { offset in
            let minute = SettingsPreviewBridge.sampleEventMinute - offset
            let clock = PreviewClock.clock(minute, locale: locale)
            // WHY: 分を 1440 で割ると、10時間前 (前の日の 23:00) が当日の時刻に見える。0時をまたいだ回数で数える
            let days = minute >= 0 ? 0 : (1439 - minute) / 1440
            switch days {
            case 0: return clock
            case 1: return String(localized: "前日 \(clock)", bundle: bundle)
            default: return String(localized: "\(days)日前 \(clock)", bundle: bundle)
            }
        }
        .joined(separator: String(localized: "・（時刻の区切り）", bundle: bundle))
    }

    /// 線の上の1文
    static func sampleText(extraOffsets: [Int], bundle: Bundle = .main, locale: Locale = .current) -> String {
        let clock = PreviewClock.clock(SettingsPreviewBridge.sampleEventMinute, locale: locale)
        let event = String(localized: "\(clock) の予定なら", bundle: bundle)
        guard let extra = extraTimesText(extraOffsets, bundle: bundle, locale: locale) else { return event }
        return event + String(localized: "（\(extra) にも鳴る）", bundle: bundle)
    }

    /// 線の中身の読み上げ。
    /// WHY: 予定だけの点は鳴る時刻ではない。名前を並べるだけだと、開始時にも鳴ると聞こえる
    static func spokenText(_ points: [RingTimePoint], bundle: Bundle = .main, locale: Locale = .current) -> String {
        points.map { point in
            let clock = PreviewClock.clock(point.minuteOfDay, locale: locale)
            return point.sources == [.event]
                ? String(localized: "\(clock) の予定", bundle: bundle)
                : String(localized: "\(clock) に鳴る（\(point.names(bundle: bundle))）", bundle: bundle)
        }
        .joined(separator: String(localized: "・（時刻の区切り）", bundle: bundle))
    }
}

/// 設定の「鳴らす時刻」(板 d68/settings.dc.html の列2, #207)。
/// カード3枚: カレンダーの通知に従う / このアプリで足す時刻 / 鳴る時刻
struct RingTimeSection: View {
    let followCalendar: Bool
    /// 「カレンダーの通知どおり」(#482)。アプリの何分前では鳴らさない
    let calendarOnly: Bool
    let minutesBefore: Int
    let extraOffsets: [Int]
    let palette: AppPalette
    /// 「鳴らさない」や「すべてミュート」で鳴らない時刻。線に出すと、鳴ると読める
    var startSilenced = false
    var reminderSilenced = false
    /// WHY: String で組み立てる文は画面の locale で訳が変わらない。撮影の試験が日本語と英語の両方を描けるよう渡せるようにする
    var bundle: Bundle = .main
    var locale: Locale = .current
    let onFollowCalendarChange: (Bool) -> Void
    let onCalendarOnly: () -> Void
    let onMinutesBeforeChange: (Int) -> Void
    let onRemoveExtra: (Int) -> Void
    let onAddExtra: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            followCard
            appCard
            RingTimePreviewCard(
                followCalendar: followCalendar, calendarOnly: calendarOnly, minutesBefore: minutesBefore, extraOffsets: extraOffsets,
                palette: palette, startSilenced: startSilenced, reminderSilenced: reminderSilenced, bundle: bundle, locale: locale)
        }
    }

    private var followCard: some View {
        NightCard {
            VStack(alignment: .leading, spacing: 6) {
                Toggle(isOn: Binding(get: { followCalendar }, set: { onFollowCalendarChange($0) })) {
                    title("カレンダーの通知に従う")
                }
                .toggleStyle(NightToggleStyle(palette: palette, showsLabel: true))
                note("予定に付いている「○分前」の通知の時刻で鳴ります。")
            }
        }
    }

    private var appCard: some View {
        NightCard {
            VStack(alignment: .leading, spacing: 10) {
                VStack(alignment: .leading, spacing: 0) {
                    title("このアプリで足す時刻").accessibilityAddTraits(.isHeader)
                    note("カレンダーの通知とは別に、この時刻でも鳴ります。")
                }
                note("予定ごとに1つ")
                _FlowLayout(spacing: 8) {
                    ForEach(RingTimePreview.choices(saved: minutesBefore), id: \.self) { minutes in
                        chip(minutes == 0 ? Text("開始時") : Text(verbatim: reminderOffsetLabel(minutes, bundle: bundle)),
                             selected: !calendarOnly && minutes == minutesBefore) { onMinutesBeforeChange(minutes) }
                    }
                    chip(Text("カレンダーの通知どおり"), selected: calendarOnly, action: onCalendarOnly)
                }
                if calendarOnly {
                    note("各予定のカレンダーの通知の時刻にだけ鳴ります。通知の無い予定は開始時刻に鳴ります。カレンダーや予定ごとに「何分前」を選んだ物は、その時刻で鳴ります")
                }
                note("全部の予定に足す（いくつでも）")
                _FlowLayout(spacing: 8) {
                    ForEach(extraOffsets, id: \.self) { extraChip($0) }
                    Button(action: onAddExtra) { NightChipLabel(text: Text("追加"), palette: palette) }
                        .buttonStyle(.plain)
                }
            }
        }
    }

    private func title(_ key: LocalizedStringKey) -> some View {
        Text(key)
            .nightType(NightType.rowTitle)
            .foregroundStyle(NightTheme.onNight)
            .fixedSize(horizontal: false, vertical: true)
    }

    private func chip(_ text: Text, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) { NightChipLabel(text: text, selected: selected, palette: palette) }
            .buttonStyle(.plain)
            .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private func extraChip(_ minutes: Int) -> some View {
        let label = reminderOffsetLabel(minutes, bundle: bundle)
        return Button { onRemoveExtra(minutes) } label: {
            HStack(spacing: 6) {
                Text(verbatim: label)
                Image(systemName: "xmark")
            }
            .font(NightTheme.font(13, weight: .semibold))
            .foregroundStyle(palette.accent)
            .padding(.leading, 14).padding(.trailing, 10).frame(minHeight: 44)
            .background(NightTheme.soft(palette.accent), in: RoundedRectangle(cornerRadius: 20))
        }
        .buttonStyle(.plain)
        // WHY: × の印は読み上げに出ない。押すと消える事を言葉で伝える
        .accessibilityLabel(Text(verbatim: String(localized: "\(label) を消す", bundle: bundle)))
    }
}

/// 今の設定で鳴る時刻。設定のトップと「鳴らす時刻」の両方に出す (#211)
struct RingTimePreviewCard: View {
    let followCalendar: Bool
    let calendarOnly: Bool
    let minutesBefore: Int
    let extraOffsets: [Int]
    let palette: AppPalette
    var startSilenced = false
    var reminderSilenced = false
    var bundle: Bundle = .main
    var locale: Locale = .current

    var body: some View {
        NightCard {
            VStack(alignment: .leading, spacing: 4) {
                Text("鳴る時刻")
                    .nightType(NightType.eyebrow)
                    .foregroundStyle(palette.accent)
                    .accessibilityAddTraits(.isHeader)
                Text(verbatim: RingTimePreview.sampleText(extraOffsets: reminderSilenced ? [] : extraOffsets, bundle: bundle, locale: locale))
                    .font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                    .fixedSize(horizontal: false, vertical: true)
                RingTimeLine(
                    points: RingTimePreview.points(minutesBefore: calendarOnly || startSilenced ? nil : minutesBefore,
                                                   followCalendar: followCalendar && !reminderSilenced),
                    palette: palette, bundle: bundle, locale: locale)
                if startSilenced || reminderSilenced {
                    note("「鳴らさない」の設定やミュートで鳴らない時刻は、ここに出しません。")
                }
                note("同じ時刻なら1回だけ鳴ります。")
            }
        }
    }
}

extension RingTimePreviewCard {
    init(state: Store.Persisted) {
        self.init(
            followCalendar: state.importEventReminders || state.followCalendarReminders,
            calendarOnly: state.followCalendarReminders,
            minutesBefore: state.defaultMinutesBefore,
            extraOffsets: state.extraReminderOffsets,
            palette: AppPalette.byId(state.themeId),
            startSilenced: RingTimePreview.silenced(action: state.defaultStartAction, muteAll: state.muteAll),
            reminderSilenced: RingTimePreview.silenced(action: state.defaultReminderAction, muteAll: state.muteAll))
    }
}

/// 板 .m
@MainActor
private func note(_ key: LocalizedStringKey) -> some View {
    Text(key)
        .font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
        .fixedSize(horizontal: false, vertical: true)
}

/// 板 .tl: 例の予定で鳴る時刻を並べた線
private struct RingTimeLine: View {
    @Environment(\.dynamicTypeSize) private var typeSize
    let points: [RingTimePoint]
    let palette: AppPalette
    let bundle: Bundle
    let locale: Locale

    /// 板 --gg
    private static let google = NightTheme.adaptive(dark: 0x8AB4F8, light: 0x1A56C4)

    var body: some View {
        Group {
            // WHY: 大きい文字を線の上に置くと、隣の時刻と名前が重なって読めない。縦に並べる
            if typeSize >= .xxxLarge { list } else { line }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: RingTimePreview.spokenText(points, bundle: bundle, locale: locale)))
    }

    private var line: some View {
        GeometryReader { geo in
            let fractions = RingTimePreview.fractions(count: points.count)
            ZStack(alignment: .topLeading) {
                RoundedRectangle(cornerRadius: 1).fill(NightTheme.border)
                    .frame(width: geo.size.width, height: 2)
                    .position(x: geo.size.width / 2, y: 31)
                ForEach(Array(zip(points, fractions)), id: \.0.id) { point, fraction in
                    let x = geo.size.width * fraction
                    time(point).fixedSize().position(x: x, y: 10)
                    dot(point).position(x: x, y: 31)
                    name(point).fixedSize().position(x: x, y: 53)
                }
            }
        }
        .frame(height: 64)
        .padding(.top, 6).padding(.horizontal, 10)
    }

    private var list: some View {
        VStack(alignment: .leading, spacing: 10) {
            ForEach(points) { point in
                HStack(spacing: 12) {
                    dot(point)
                    VStack(alignment: .leading, spacing: 2) {
                        time(point)
                        name(point)
                    }
                }
            }
        }
        .padding(.vertical, 6)
    }

    private func time(_ point: RingTimePoint) -> some View {
        Text(verbatim: PreviewClock.clock(point.minuteOfDay, locale: locale))
            .font(NightTheme.numFont(15, weight: .medium))
            .foregroundStyle(color(point))
    }

    private func name(_ point: RingTimePoint) -> some View {
        Text(verbatim: point.names(bundle: bundle))
            .font(NightTheme.font(11)).foregroundStyle(NightTheme.muted)
    }

    private func dot(_ point: RingTimePoint) -> some View {
        Circle().fill(color(point))
            .frame(width: 14, height: 14)
            .background(Circle().fill(NightTheme.nightSurface).padding(-4))
    }

    private func color(_ point: RingTimePoint) -> Color {
        if point.sources.contains(.event) { return NightTheme.onNight }
        return point.sources.contains(.app) ? palette.accent : Self.google
    }
}
