import SwiftUI

/// 予定詳細シート: ベルトグル + タイミング選択 + 追加リマインダーチップ + 場所。
/// Android EventDetailSheet と同じ構成 (アイコン主導・説明文なし)。
struct EventDetailSheet: View {
    @EnvironmentObject var engine: Engine
    @EnvironmentObject var store: Store
    @EnvironmentObject var toast: ToastCenter
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var typeSize

    let display: DisplayEvent

    private var palette: AppPalette { AppPalette.byId(store.state.themeId) }

    private let timingOptions = [0, 5, 10, 15, 30, 60]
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
                    header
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
            FlowChips(items: timingOptions, spacing: 8) { m in
                Button { choose(m) } label: {
                    NightChipLabel(text: Text(verbatim: eventTimingLabel(m)), selected: minutes == m, palette: palette)
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(minutes == m ? .isSelected : [])
            }
        } else {
            VStack(spacing: 6) {
                ForEach([0, 3], id: \.self) { first in
                    let row = Array(timingOptions[first..<first + 3])
                    NightSegment(labels: row.map { Text(verbatim: eventTimingLabel($0)) }, selected: Binding(
                        get: { row.firstIndex(of: minutes) ?? -1 },
                        set: { choose(row[$0]) }))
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

/// 予定の詳細の「何分前」の選択肢の文
func eventTimingLabel(_ minutes: Int, bundle: Bundle = .main) -> String {
    switch minutes {
    case 0: return String(localized: "開始時", bundle: bundle)
    case 5: return String(localized: "5分前", bundle: bundle)
    case 10: return String(localized: "10分前", bundle: bundle)
    case 15: return String(localized: "15分前", bundle: bundle)
    case 30: return String(localized: "30分前", bundle: bundle)
    case 60: return String(localized: "1時間前", bundle: bundle)
    default: return reminderOffsetLabel(minutes, bundle: bundle)
    }
}
