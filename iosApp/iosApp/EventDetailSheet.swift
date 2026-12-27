import SwiftUI

/// 予定詳細シート: ベルトグル + タイミング選択 + 追加リマインダーチップ + 場所/天気。
/// Android EventDetailSheet と同じ構成 (アイコン主導・説明文なし)。
struct EventDetailSheet: View {
    @EnvironmentObject var engine: Engine
    @EnvironmentObject var store: Store
    @EnvironmentObject var toast: ToastCenter
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var typeSize

    let display: DisplayEvent
    let weather: [WeatherService.Forecast]?
    let weatherAt: Date?

    private var palette: AppPalette { AppPalette.byId(store.state.themeId) }

    // LocalizedStringKey にして、Text が Localizable.xcstrings の英訳を引けるようにする
    private let timingOptions: [(LocalizedStringKey, Int)] = [("開始時", 0), ("5分前", 5), ("10分前", 10), ("15分前", 15), ("30分前", 30), ("1時間前", 60)]
    private let extraOptions = [5, 10, 15, 30, 60]

    private var ev: CalendarEventDTO { display.event }
    private var ov: EventOverrideDTO { store.state.overrides[ev.instanceKey] ?? EventOverrideDTO() }
    private var rule: AlarmRuleDTO { store.rule(for: ev.calendarId) }

    /// 3状態アクション。未指定ならルールの開始アクションを表示
    private var action: EventAction {
        ov.action.flatMap(EventAction.init(rawValue:)) ??
            EventAction(rawValue: rule.startAction) ?? .alarm
    }
    private var muted: Bool { action == .mute }
    private var minutes: Int { ov.minutesBefore ?? rule.minutesBefore }
    /// チップに出す追加リマインダー。予定ごとの指定が無ければ、共通リマインダー込みで実際に効く分 (#143)。
    /// 時刻や動作だけ変える時は触らないので、共通リマインダーは焼き付かない
    private var extras: [Int] { ov.extraOffsets ?? withCommonReminders(rule, store.state.extraReminderOffsets).extraOffsets }

    var body: some View {
        VStack(spacing: 0) {
            ZStack(alignment: .top) {
                NightSheetHandle()
                Button { dismiss() } label: {
                    Image(systemName: "xmark.circle.fill").foregroundStyle(NightTheme.muted)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityLabel("閉じる")
                .frame(maxWidth: .infinity, alignment: .trailing)
                .padding(.trailing, 10)
            }
            ScrollView {
                VStack(alignment: .leading, spacing: 10) {
                    // タイトルを主役にして一番上に置く。天気はその下の小さいカード (#51 PR3)
                    header
                    if let f = eventForecast { weatherCard(f) }
                    actionPicker
                    if !muted { timingPicker }
                    // この予定が鳴る時刻と出どころ (#482)。予定一覧より長く、4行まで出す
                    if !display.muted, let line = ringTimesText(display.ringTimes) {
                        Text(line)
                            .font(NightTheme.font(12))
                            .foregroundStyle(palette.accent)
                            .lineLimit(4)
                    }
                    // 受け継いだ時刻のチップが増えても画面からはみ出さないよう横にスクロールさせる
                    ScrollView(.horizontal, showsIndicators: false) { extraChips }
                    if !ev.location.isEmpty { locationRow }
                    if store.state.overrides[ev.instanceKey] != nil {
                        resetButton
                    }
                }
                .padding(.horizontal, 22).padding(.bottom, 26)
            }
        }
        .showsToast(toast)
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.hidden)
        .presentationCornerRadius(28)
        .presentationBackground(NightTheme.nightSurface)
    }

    /// 触った項目だけを保存して再同期する
    private func save(_ change: (inout EventOverrideDTO) -> Void) {
        store.updateOverride(instanceKey: ev.instanceKey, change)
        resync(reason: "override")
    }

    private func resync(reason: String) {
        Task {
            if await !engine.resyncAfterEventChange(ev.instanceKey, reason: reason) { toast.show(eventChangeNotBookedMessage) }
        }
    }

    /// 何分前か追加の時刻を保存する。
    /// WHY: 招待や種類の絞り込みで鳴らない予定は、動作の指定が無いと何分前を選んでも鳴らない。
    /// 指定が既にある時は足さない (「鳴らさない」が消えて鳴る)
    private func saveTimes(_ change: (inout EventOverrideDTO) -> Void) {
        // NOTE: 保存の途中で store を読むと落ちるので、先に読む
        let ruleAction = rule.startAction
        save {
            change(&$0)
            if $0.action == nil && display.defaultSilenced { $0.action = ruleAction }
        }
    }

    private var header: some View {
        VStack(alignment: .leading, spacing: 4) {
            // 予定詳細はタイトルを主役にする (#51 PR3: 28〜34 の太字)
            Text(ev.title).nightType(NightType.sheetTitle).lineLimit(3)
            Text(Self.dateStr(ev)).font(NightTheme.font(14)).foregroundStyle(NightTheme.muted)
            if !display.calendarName.isEmpty {
                HStack(spacing: 6) {
                    Circle().fill(Color(argb: display.calendarColor)).frame(width: 8, height: 8)
                    Text(display.calendarName).font(NightTheme.font(12)).foregroundStyle(.secondary)
                }
            }
        }
    }

    /// アクション3択: アラーム鳴動 / 通知のみ / 鳴らさない (Android版と同じ)
    private var actionPicker: some View {
        EventActionPicker(current: action, palette: palette) { a in save { $0.action = a.rawValue } }
    }

    @ViewBuilder private var timingPicker: some View {
        let choose = { (m: Int) in saveTimes { $0.minutesBefore = m } }
        if typeSize.isAccessibilitySize {
            FlowChips(items: timingOptions.map(\.1), spacing: 8) { m in
                Button { choose(m) } label: {
                    NightChipLabel(text: Text(timingOptions.first { $0.1 == m }!.0), selected: minutes == m, palette: palette)
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(minutes == m ? .isSelected : [])
            }
        } else {
            VStack(spacing: 6) {
                ForEach([0, 3], id: \.self) { first in
                    let row = Array(timingOptions[first..<first + 3])
                    NightSegment(labels: row.map { Text($0.0) }, selected: Binding(
                        get: { row.firstIndex { $0.1 == minutes } ?? -1 },
                        set: { choose(row[$0].1) }))
                }
            }
        }
    }

    private var extraChips: some View {
        HStack(spacing: 8) {
            // 共通リマインダーなどで受け継いだ、決まった候補に無い時刻もチップに出す (#143)。
            // 出さないと、その予定だけ外すことができない
            ForEach(Array(Set(extraOptions + extras)).sorted(), id: \.self) { m in
                let on = extras.contains(m)
                Button {
                    let inherited = extras
                    saveTimes {
                        var e = $0.extraOffsets ?? inherited
                        if on { e.removeAll { $0 == m } } else if e.count < 5, !e.contains(m) { e.append(m); e.sort() }
                        $0.extraOffsets = e
                    }
                } label: {
                    NightChipLabel(text: Text("+" + reminderOffsetLabel(m)), selected: on, palette: palette)
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(on ? .isSelected : [])
            }
        }
    }

    private var locationRow: some View {
        HStack(spacing: 8) {
            Image(systemName: "mappin").foregroundStyle(.secondary)
            Text(ev.location).font(NightTheme.font(13)).foregroundStyle(.secondary).lineLimit(2)
        }
    }

    /// 予定の日の予報。予報は今日から3日分あり、先頭 (今日) ではなく予定の日の分を使う。
    /// 予定の日が予報の範囲の外なら天気は出さない。
    /// 取得時に気温が欠けた日は .nan が入っていて、Int(.nan) は落ちるので出さない
    private var eventForecast: WeatherService.Forecast? {
        let start = Date(timeIntervalSince1970: TimeInterval(ev.displayStartMillis) / 1000)
        guard let f = WeatherService.forecast(on: start, allDay: ev.allDay, in: weather),
              f.tempMax.isFinite, f.tempMin.isFinite else { return nil }
        return f
    }

    /// 小さい天気カード: アイコン40 + 気温34 + 天気・降水 + 「地点・HH:mm の予報」 (#51 PR3)。
    /// HH:mm は予報を取った時刻 (日ごとの予報なので、予定の時刻の予報ではない)
    private func weatherCard(_ f: WeatherService.Forecast) -> some View {
        // WHY: 大きい文字で絵と気温の右に並べると、残りの幅が1文字分になり、言葉が縦に割れる。下の段に置く (#296)
        let layout = typeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
            : AnyLayout(HStackLayout(spacing: 14))
        return layout {
            HStack(spacing: 12) {
                Image(systemName: WeatherService.icon(f.weatherCode))
                    .symbolRenderingMode(.multicolor)
                    .font(.system(size: 40))
                    // WHY: 多色の雲は白で、明るい画面の白い札の上では見えない (#296)
                    .shadow(color: .black.opacity(0.4), radius: 1)
                Text("\(Int(f.tempMax))°")
                    .font(NightTheme.numFont(34, weight: .light))
            }
            VStack(alignment: .leading, spacing: 2) {
                _FlowLayout(spacing: 8) {
                    Text(SharedDomain.weatherDescription(f.weatherCode))
                    Text("\(Int(f.tempMax))°/\(Int(f.tempMin))°")
                    if let p = f.precipitationProbability { Text("降水\(p)%") }
                }
                .font(NightTheme.font(13, weight: .medium))
                Text("\(ev.location)・\(weatherAt.map { DateText.string(.timePadded, $0) } ?? "--:--") の予報")
                    .font(NightTheme.font(11))
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
                    // NOTE: 地名が長い時は真ん中を省く。末尾を省くと、いつの予報かが消える
                    .truncationMode(.middle)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, 16).padding(.vertical, 12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(NightTheme.raised, in: RoundedRectangle(cornerRadius: 18))
    }

    private var resetButton: some View {
        Button {
            store.removeOverride(instanceKey: ev.instanceKey)
            resync(reason: "override clear")
        } label: {
            Text("既定に戻す")
                .font(NightTheme.font(14, weight: .medium))
                .foregroundStyle(palette.accent)
                .frame(minHeight: 44)
                .contentShape(Rectangle())
        }
    }

    static func dateStr(_ ev: CalendarEventDTO) -> String {
        ev.allDay
            ? "\(DateText.string(.monthDayWeekday, millis: ev.displayStartMillis)) \(String(localized: "終日"))"
            : DateText.dateTime(.monthDayWeekday, millis: ev.startMillis)
    }
}

/// 鳴らし方の3択。設定と予定の詳細で同じ形にする
struct EventActionPicker: View {
    @Environment(\.dynamicTypeSize) private var typeSize
    let current: EventAction
    let palette: AppPalette
    let onSelect: (EventAction) -> Void

    var body: some View {
        // WHY: 大きい文字では3つが横1列に入らず、言葉が切れる
        if typeSize.isAccessibilitySize {
            EventActionChips(current: current, palette: palette, onSelect: onSelect)
        } else {
            NightSegment(labels: EventAction.allCases.map { Text($0.label) }, selected: Binding(
                get: { EventAction.allCases.firstIndex(of: current) ?? -1 },
                set: { onSelect(EventAction.allCases[$0]) }))
        }
    }
}

/// 予定の詳細の3択を、大きい文字の時に出す形。1行に入らない時は、札ごと次の行へ送る (#224)
struct EventActionChips: View {
    let current: EventAction
    let palette: AppPalette
    let onSelect: (EventAction) -> Void

    var body: some View {
        FlowChips(items: EventAction.allCases, spacing: 8) { a in
            Button { onSelect(a) } label: {
                NightChipLabel(text: Text(a.label), selected: current == a, palette: palette)
            }
            .buttonStyle(.plain)
            .accessibilityAddTraits(current == a ? .isSelected : [])
        }
    }
}
