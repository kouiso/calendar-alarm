import SwiftUI

/// アラームタブ: 単発/曜日繰り返しアラーム一覧 + 新規作成。
struct AlarmsView: View {
    @EnvironmentObject var engine: Engine
    @EnvironmentObject var store: Store
    @EnvironmentObject var toast: ToastCenter
    @State private var editing: StandaloneAlarmDTO? = nil
    @State private var editingNew = false
    @State private var deleteTarget: StandaloneAlarmDTO? = nil
    @State private var noticeTask: Task<Void, Never>? = nil
    /// 開いたまま日付が変わったら「明日」を「今日」に直すため、1分ごとに描き直す
    @State private var clockTick = Date()
    private static let minuteTimer = Timer.publish(every: 60, on: .main, in: .common).autoconnect()

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 0) {
                    HStack(spacing: 0) {
                        NightPageTitle(title: Text("アラーム"))
                        Button {
                            editing = store.newAlarmDraft
                            editingNew = true
                        } label: {
                            Image(systemName: "plus")
                                .font(.system(size: 17, weight: .semibold))
                                .foregroundStyle(palette.onAccent)
                                .frame(width: 44, height: 44)
                                .background(palette.accent, in: Circle())
                        }
                        .accessibilityLabel("アラーム追加")
                        .padding(.top, 26).padding(.bottom, 8).padding(.trailing, 20)
                    }
                    LazyVStack(spacing: 12) {
                        if store.state.muteAll {
                            MuteAllBanner {
                                store.setMuteAll(false)
                            }
                        }
                        if let next = nextAlarmInstance {
                            NextAlarmStrip(instance: next, accent: palette.accent)
                        }
                        let nowMillis = minuteNow
                        ForEach(store.state.standaloneAlarms.sorted { ($0.hour, $0.minute) < ($1.hour, $1.minute) }) { a in
                            alarmRow(a, nowMillis: nowMillis)
                        }
                        if store.state.standaloneAlarms.isEmpty {
                            VStack(spacing: 12) {
                                NightIconRings(systemImage: "alarm", ring: NightTheme.border, icon: NightTheme.muted)
                                Text("アラームなし")
                                    .font(NightTheme.font(15, weight: .medium))
                                    .foregroundStyle(NightTheme.onNight)
                            }
                            .frame(maxWidth: .infinity).padding(.top, 80)
                        }
                    }
                    .padding(.horizontal, 16).padding(.top, 6).padding(.bottom, 16)
                }
            }
            .background(NightTheme.nightBg)
            .onReceive(Self.minuteTimer) { clockTick = $0 }
        }
        .sheet(item: $editing) { a in
            AlarmEditView(alarm: a, isNew: editingNew, onSaved: { announceSaved($0) })
                .showsToast(toast)
        }
        .alert("このアラームを削除する?", isPresented: .constant(deleteTarget != nil), presenting: deleteTarget) { a in
            Button("削除", role: .destructive) {
                store.deleteAlarm(id: a.id)
                deleteTarget = nil
                Task { await engine.resync(reason: "alarm delete") }
            }
            Button("やめる", role: .cancel) { deleteTarget = nil }
        }
    }

    private var palette: AppPalette { AppPalette.byId(store.state.themeId) }
    /// 最も近い pending のスタンドアロンアラームインスタンス (「次」の帯用)
    private var nextAlarmInstance: AlarmInstanceDTO? {
        store.state.scheduled.values
            .filter { $0.instance.standaloneAlarmId != nil && $0.isBooked(after: minuteNow) }
            .map { $0.instance }
            .min { $0.triggerAtMillis < $1.triggerAtMillis }
    }

    /// 今の時刻。clockTick を読んで1分ごとに取り直す
    private var minuteNow: Int64 {
        _ = clockTick
        return Engine.nowMillis
    }

    private func alarmRow(_ a: StandaloneAlarmDTO, nowMillis: Int64) -> some View {
        let muted = store.state.muteAll && a.enabled
        return NightCard(padding: EdgeInsets(top: 14, leading: 16, bottom: 14, trailing: 8)) {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 0) {
                    rowTime(a, dimmed: !a.enabled || muted)
                    rowRepeat(a, dimmed: !a.enabled || muted).padding(.top, 6)
                    if !a.label.isEmpty {
                        Text(a.label).font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                    }
                    rowStatus(a, muted: muted, nowMillis: nowMillis)
                }
                .accessibilityElement(children: .combine)
                .accessibilityAddTraits(.isButton)
                .frame(maxWidth: .infinity, alignment: .leading)
                VStack(spacing: 2) {
                    Toggle("", isOn: Binding(get: { a.enabled }, set: { on in
                        store.setAlarmEnabled(id: a.id, on)
                        Task { await engine.resync(reason: "alarm toggle") }
                    })).labelsHidden()
                        .toggleStyle(NightToggleStyle(palette: palette))
                        .accessibilityLabel(Text(verbatim: "\(DateText.clock(minuteOfDay: a.hour * 60 + a.minute)) \(a.label)"))
                    Button { deleteTarget = a } label: {
                        Image(systemName: "trash").foregroundStyle(NightTheme.muted).font(.system(size: 14))
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }
                    .accessibilityLabel("削除")
                }
            }
        }
        .contentShape(RoundedRectangle(cornerRadius: 20))
        .onTapGesture { editing = a; editingNew = false }
    }

    @ViewBuilder private func rowStatus(_ a: StandaloneAlarmDTO, muted: Bool, nowMillis: Int64) -> some View {
        let next = muted ? nil : nextInstance(a)
        if !a.exceptions.isEmpty || muted || next != nil {
            HStack(spacing: 8) {
                if !a.exceptions.isEmpty { NightBadge(text: Text("休止 \(a.exceptions.count)")) }
                Group {
                    if muted {
                        Text("ミュート中")
                    } else if let next {
                        Text(NextRingDay.rowText(NextRingDay.of(triggerAtMillis: next.triggerAtMillis, nowMillis: nowMillis)))
                    }
                }
                .font(NightTheme.font(11)).foregroundStyle(NightTheme.muted)
            }
            .padding(.top, 4)
        }
    }

    private func rowTime(_ a: StandaloneAlarmDTO, dimmed: Bool) -> some View {
        Text(DateText.clock(minuteOfDay: a.hour * 60 + a.minute))
            .nightType(NightType.heroTime)
            .lineLimit(1)
            .minimumScaleFactor(0.3)
            .foregroundStyle(dimmed ? NightTheme.muted : NightTheme.onNight)
    }

    private func rowRepeat(_ a: StandaloneAlarmDTO, dimmed: Bool) -> some View {
        Text(Self.repeatLabel(a))
            .nightType(NightType.repeatLabel)
            .foregroundStyle(dimmed ? NightTheme.muted : palette.accent)
    }

    static func repeatLabel(_ a: StandaloneAlarmDTO) -> String {
        switch a.effectiveRepeatMode {
        case "ONCE": return String(localized: "1回のみ")
        case "MONTHLY": return String(localized: "毎月")
        case "INTERVAL_DAYS": return String(localized: "\(a.repeatInterval)日ごと")
        case "INTERVAL_WEEKS": return String(localized: "\(a.repeatInterval)週ごと")
        case "INTERVAL_MONTHS": return String(localized: "\(a.repeatInterval)ヶ月ごと")
        default:
            // 曜日空のWEEKLYはONCEとして鳴る (展開側と同じ意味)
            if a.daysOfWeek.isEmpty { return String(localized: "1回のみ") }
            if a.daysOfWeek.count == 7 { return String(localized: "毎日") }
            let order = ["SUNDAY", "MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY"]
            // 曜日名は表から引いた後に訳す。日本語は「月水金」、英語は「Mon Wed Fri」と区切って並べる
            let separator = Bundle.main.preferredLocalizations.first == "en" ? " " : ""
            let days = order.filter { a.daysOfWeek.contains($0) }
                .map { Self.weekdayShort($0) }
                .joined(separator: separator)
            return String(localized: "毎週 \(days)")
        }
    }

    /// 曜日の短い名前 (日本語は「月」)。「月」は月表示のタブと同じ字になるので、曜日は専用の鍵で訳を引く
    nonisolated static func weekdayShort(_ day: String) -> String {
        NSLocalizedString("weekday-short-\(day)", comment: "曜日の短い名前。day は SUNDAY〜SATURDAY")
    }

    /// 次に鳴る行。OS に予約できなかった行 (予約 id が空) は鳴らないので出さない
    private func nextInstance(_ a: StandaloneAlarmDTO) -> AlarmInstanceDTO? {
        store.state.scheduled.values
            .filter { $0.instance.standaloneAlarmId == a.id && $0.isBooked(after: Engine.nowMillis) }
            .map { $0.instance }
            .sorted { $0.triggerAtMillis < $1.triggerAtMillis }
            .first
    }

    /// 保存したアラームを予約し直し、次に鳴る日時を下に3秒出す
    private func announceSaved(_ alarmId: Int64) {
        // NOTE: 「1回のみ」は予約の間に鳴り終わるとオフになるので、保存した時の値を先に読む
        let enabled = store.state.standaloneAlarms.first { $0.id == alarmId }?.enabled ?? false
        noticeTask?.cancel()
        noticeTask = Task {
            let resync = await engine.resync(reason: "alarm save")
            if Task.isCancelled { return }
            // WHY: この画面だけの帯を別に出すと、取り込み直しの結果の帯と同じ所に重なる
            toast.show(text: AlarmSavedNotice.of(alarmId: alarmId, enabled: enabled, engine: engine, after: resync).text)
        }
    }
}

struct SavedNoticeCapsule: View {
    let text: String
    let onTap: () -> Void

    var body: some View {
        Button(action: onTap) {
            Text(text)
                .font(NightTheme.font(13))
                .foregroundStyle(NightTheme.nightBg)
                .padding(.horizontal, 18).padding(.vertical, 12)
                // WHY: Capsule は行が増えるほど角が丸くなり、大きい文字で3行になると文字の端が帯の外へ出る
                .background(NightTheme.onNight, in: RoundedRectangle(cornerRadius: 22))
        }
        .buttonStyle(.plain)
        .padding(.horizontal, 16).padding(.bottom, 12)
    }
}

/// 板 .nxt: 次に鳴るアラームの帯
struct NextAlarmStrip: View {
    // WHY: 渡される値は変わらないので、読んでおかないと 12/24時間を切り替えて戻った時に描き直されない
    @Environment(\.locale) private var locale
    @Environment(\.dynamicTypeSize) private var typeSize
    let instance: AlarmInstanceDTO
    let accent: Color

    var body: some View {
        let _ = locale
        Text(Self.text(instance))
            .font(NightTheme.font(14, weight: .medium))
            .foregroundStyle(accent)
            // WHY: 12時間表記や大きい文字では日時が長く、最後にある名前が1行に入らない
            .lineLimit(typeSize.isAccessibilitySize ? nil : DateText.is24Hour() ? 1 : 2)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 18).padding(.vertical, 12)
            .background(NightTheme.soft(accent), in: RoundedRectangle(cornerRadius: 20))
    }

    static func text(_ instance: AlarmInstanceDTO, locale: Locale = .current) -> String {
        let when = DateText.dateTime(.ringDate, millis: instance.triggerAtMillis, time: .time, locale: locale)
        return String(localized: "次のアラーム \(when) \(instance.title)")
    }
}

/// アラーム編集: アイコン行構成 (曜日/休止日/スヌーズ/音/ラベル)。
struct AlarmEditView: View {
    @EnvironmentObject var store: Store
    @Environment(\.dismiss) private var dismiss

    @State var alarm: StandaloneAlarmDTO
    let isNew: Bool
    /// 保存した id を渡す。予約し直しは、結果を知らせる一覧の側で行う
    var onSaved: (Int64) -> Void = { _ in }
    @State private var newException = Date()
    @State private var anchorDate = Date()
    // NOTE: 開いたまま端末のタイムゾーンが変わっても、出した日と保存する日を同じにするため、開いた時の値を控える
    @State private var anchorZone: TimeZone = .current

    private static let weekdays = ["SUNDAY", "MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY"]

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 10) {
                    // wheel スタイルで常時展開 (compact 展開だと行上に浮いて位置がずれて見える)
                    DatePicker("時刻", selection: Binding(
                        get: { dateFrom(hour: alarm.hour, minute: alarm.minute) },
                        set: { let c = Calendar.current.dateComponents([.hour, .minute], from: $0)
                               alarm.hour = c.hour ?? 8; alarm.minute = c.minute ?? 0 }),
                        displayedComponents: .hourAndMinute)
                        .datePickerStyle(.wheel)
                        .labelsHidden()
                    TextField("ラベル", text: $alarm.label)
                        .font(NightTheme.font(16))
                        .foregroundStyle(NightTheme.onNight)
                        .padding(.horizontal, 14)
                        .frame(minHeight: 52)
                        .overlay(RoundedRectangle(cornerRadius: 14).strokeBorder(NightTheme.border, lineWidth: 1))
                    NightCard { repeatFields }
                    NightListCard {
                        skipRow
                        NightDivider()
                        snoozeRow
                    }
                }
                .padding(.horizontal, 16).padding(.top, 6).padding(.bottom, 16)
            }
            .background(NightTheme.nightBg)
            .navigationTitle(isNew ? "アラーム" : "アラーム編集")
            .navigationBarTitleDisplayMode(.inline)
            .onAppear(perform: loadAnchor)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存") {
                        applyAnchor()
                        let id = store.upsertAlarm(alarm)
                        dismiss()
                        onSaved(id)
                    }
                    .font(NightTheme.font(16, weight: .semibold))
                }
                ToolbarItem(placement: .cancellationAction) {
                    Button { dismiss() } label: { Image(systemName: "xmark") }
                        .accessibilityLabel("閉じる")
                }
            }
        }
    }

    private var palette: AppPalette { AppPalette.byId(store.state.themeId) }

    private static let repeatModes: [(id: String, label: LocalizedStringKey)] = [
        ("ONCE", "1回"), ("WEEKLY", "曜日"), ("MONTHLY", "毎月"),
        ("INTERVAL_DAYS", "日ごと"), ("INTERVAL_WEEKS", "週ごと"), ("INTERVAL_MONTHS", "月ごと"),
    ]

    private func chip(_ text: Text, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) { NightChipLabel(text: text, selected: selected, palette: palette) }
            .buttonStyle(.plain)
            .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private var repeatFields: some View {
        VStack(alignment: .leading, spacing: 8) {
            // 繰返しモード (元アプリ: 1回のみ/曜日/毎月/x日ごと/x週ごと/xヶ月ごと)
            FlowChips(items: Self.repeatModes.map(\.id), spacing: 8) { mode in
                chip(Text(Self.repeatModes.first { $0.id == mode }!.label), selected: alarm.effectiveRepeatMode == mode) {
                    alarm.repeatMode = mode
                }
            }
            if alarm.effectiveRepeatMode == "WEEKLY" {
                FlowChips(items: Self.weekdays) { wd in
                    let on = alarm.daysOfWeek.contains(wd)
                    NightDayCircle(label: AlarmsView.weekdayShort(wd), selected: on, palette: palette) {
                        if on { alarm.daysOfWeek.remove(wd) } else { alarm.daysOfWeek.insert(wd) }
                    }
                }
            }
            // 起点日: 毎月=この「日」、周期=この日から数える
            if ["MONTHLY", "INTERVAL_DAYS", "INTERVAL_WEEKS", "INTERVAL_MONTHS"].contains(alarm.effectiveRepeatMode) {
                DatePicker(alarm.effectiveRepeatMode == "MONTHLY" ? "毎月の日" : "起点日",
                           selection: $anchorDate, displayedComponents: .date)
                    .environment(\.timeZone, anchorZone)
                    .font(NightTheme.font(13))
            }
            if ["INTERVAL_DAYS", "INTERVAL_WEEKS", "INTERVAL_MONTHS"].contains(alarm.effectiveRepeatMode) {
                FlowChips(items: [1, 2, 3, 5, 7, 10, 14, 30], spacing: 8) { n in
                    chip(Text("\(n)"), selected: alarm.repeatInterval == n) { alarm.repeatInterval = n }
                }
            }
        }
    }

    private var skipRow: some View {
        iconRow("calendar.badge.minus") {
            VStack(alignment: .leading, spacing: 8) {
                ViewThatFits(in: .horizontal) {
                    HStack {
                        skipLabel
                        Spacer()
                        skipPicker
                        skipAdd
                    }
                    VStack(alignment: .leading, spacing: 8) {
                        skipLabel
                        _FlowLayout(spacing: 8) {
                            skipPicker
                            skipAdd
                        }
                    }
                }
                if !alarm.exceptions.isEmpty {
                    FlowChips(items: alarm.exceptions.sorted()) { d in
                        Chip(text: d.dropFirst(5).description) {
                            alarm.exceptions.remove(d)
                        }
                    }
                    .padding(.bottom, 8)
                }
            }
        }
    }

    private var snoozeRow: some View {
        iconRow("zzz") {
            FlowChips(items: [5, 10, 15]) { m in
                chip(Text("\(m)分"), selected: alarm.snoozeMinutes == m) { alarm.snoozeMinutes = m }
            }
            .frame(maxWidth: .infinity, alignment: .trailing)
        }
    }

    private var skipLabel: some View {
        Text("休止日").font(NightTheme.font(15)).foregroundStyle(NightTheme.onNight)
    }

    private var skipPicker: some View {
        DatePicker("", selection: $newException, displayedComponents: .date).labelsHidden()
    }

    private var skipAdd: some View {
        Button {
            alarm.exceptions.insert(Self.dateKey(newException))
        } label: { 
            Image(systemName: "plus.circle.fill").foregroundStyle(palette.accent)
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .accessibilityLabel("休止日を足す")
    }

    private func iconRow(_ icon: String, @ViewBuilder content: () -> some View) -> some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: icon).frame(width: 22).frame(minHeight: 44).foregroundStyle(NightTheme.muted)
                .accessibilityHidden(true)
            content()
        }
        .padding(.vertical, 2)
        .frame(minHeight: 48)
    }

    /// 編集画面を開いた時点で起点日を復元する (UTC 日付 → ローカル Date)。
    private func loadAnchor() {
        anchorZone = .current
        if let m = alarm.repeatAnchorMillis {
            anchorDate = RepeatAnchor.pickerDate(fromAnchorMillis: m, zone: anchorZone)
        }
    }

    /// 選択されたローカル日付を「その日付の UTC 0時」millis として保存する。
    /// 展開側 (Kotlin) は UTC の日として読むので、暦日単位で往復させる。
    private func applyAnchor() {
        guard ["MONTHLY", "INTERVAL_DAYS", "INTERVAL_WEEKS", "INTERVAL_MONTHS"]
            .contains(alarm.effectiveRepeatMode) else {
            alarm.repeatAnchorMillis = nil
            return
        }
        alarm.repeatAnchorMillis = RepeatAnchor.anchorMillis(fromPickerDate: anchorDate, zone: anchorZone)
        // 曜日モード以外では曜日指定は意味を持たないので空にする
        if alarm.effectiveRepeatMode != "WEEKLY" { alarm.daysOfWeek = [] }
    }

    private func dateFrom(hour: Int, minute: Int) -> Date {
        var c = DateComponents(); c.hour = hour; c.minute = minute
        return Calendar.current.date(from: c) ?? Date()
    }

    static func dateKey(_ d: Date) -> String { DateText.fixed("yyyy-MM-dd").string(from: d) }
}

/// 休止日チップ等の簡易フロー (横並び→折返し)
struct FlowChips<Item: Hashable, Content: View>: View {
    let items: [Item]
    var spacing: CGFloat = 6
    @ViewBuilder let content: (Item) -> Content
    var body: some View {
        // iOS16+ Layout プロトコルで簡易フロー。件数は最大でも数十なので Lazy 不要。
        _FlowLayout(spacing: spacing) {
            ForEach(items, id: \.self) { content($0) }
        }
    }
}

struct _FlowLayout: Layout {
    var spacing: CGFloat = 6

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        layout(proposal: proposal, subviews: subviews).size
    }
    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        _ = layout(proposal: proposal, subviews: subviews, in: bounds)
    }
    private func layout(proposal: ProposedViewSize, subviews: Subviews, in bounds: CGRect? = nil) -> (size: CGSize, done: Bool) {
        let maxW = bounds?.width ?? proposal.width ?? .infinity
        var x: CGFloat = 0, y: CGFloat = 0, lineH: CGFloat = 0
        var maxX: CGFloat = 0
        for v in subviews {
            var size = ProposedViewSize.unspecified
            var s = v.sizeThatFits(size)
            // WHY: 大きい文字では札1枚でも幅を超える。幅を渡して札の中で改行させないと、右端が画面の外に隠れる (#204)
            if s.width > maxW {
                size = ProposedViewSize(width: maxW, height: nil)
                s = CGSize(width: maxW, height: v.sizeThatFits(size).height)
            }
            // NOTE: 置く時の幅は測った時の幅と同じ値で来る。端数の差で改行の位置が変わらないよう 0.5 の余裕を置く
            if x + s.width > maxW + 0.5 && x > 0 { x = 0; y += lineH + spacing; lineH = 0 }
            if let b = bounds { v.place(at: CGPoint(x: b.minX + x, y: b.minY + y), proposal: size) }
            maxX = max(maxX, x + s.width); x += s.width + spacing; lineH = max(lineH, s.height)
        }
        return (CGSize(width: maxX, height: y + lineH), true)
    }
}

/// 削除可能な小チップ (休止日表示用)
struct Chip: View {
    let text: String
    let onRemove: () -> Void
    var body: some View {
        HStack(spacing: 4) {
            Text(text).font(NightTheme.font(12))
            Button(action: onRemove) {
                Image(systemName: "xmark.circle.fill").font(.system(size: 12))
                    .contentShape(Rectangle().inset(by: -16))
            }
            .accessibilityLabel("削除")
            .accessibilityValue(text)
        }
        .padding(.horizontal, 8).padding(.vertical, 4)
        .background(Color(uiColor: .tertiarySystemGroupedBackground), in: Capsule())
        .foregroundStyle(.secondary)
    }
}

/// 周期アラームの起点日の変換 (#240)。保存の形は「その日付の UTC 0時」のミリ秒
enum RepeatAnchor {
    /// 保存値 → DatePicker に渡す Date (同じ年月日の、zone の正午)
    static func pickerDate(fromAnchorMillis millis: Int64, zone: TimeZone = .current) -> Date {
        let saved = Date(timeIntervalSince1970: TimeInterval(millis) / 1000)
        var comps = gregorian(.gmt).dateComponents([.year, .month, .day], from: saved)
        // NOTE: 夏時間で 0:00 が無い日でも年月日がずれないよう、0時ではなく正午にする
        comps.hour = 12
        return gregorian(zone).date(from: comps) ?? saved
    }

    /// DatePicker の Date → 保存値 (zone で読んだ年月日の UTC 0時)
    static func anchorMillis(fromPickerDate date: Date, zone: TimeZone = .current) -> Int64 {
        let comps = gregorian(zone).dateComponents([.year, .month, .day], from: date)
        let day = gregorian(.gmt).date(from: comps) ?? date
        return Int64(day.timeIntervalSince1970 * 1000)
    }

    // NOTE: Calendar.current だと、端末の暦が和暦の時に年が元号の年になる
    private static func gregorian(_ zone: TimeZone) -> Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = zone
        return calendar
    }
}
