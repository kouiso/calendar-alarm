import SwiftUI

/// 予定タブ: 日付カード + 次アラーム帯 + イベント行 (アイコン主導、説明文なし)。
struct AgendaView: View {
    @EnvironmentObject var engine: Engine
    @EnvironmentObject var store: Store
    @EnvironmentObject var center: PermissionCenter
    @EnvironmentObject var manualSync: ManualSync
    @EnvironmentObject var toast: ToastCenter
    @State private var selected: DisplayEvent?
    @State private var weatherByLoc: [String: [WeatherService.Forecast]] = [:]
    /// 予報を取った時刻 (予定詳細の「地点・HH:mm の予報」)
    @State private var weatherAtByLoc: [String: Date] = [:]
    @State private var nowForecast: WeatherService.NowForecast? = nil
    @State private var viewMode: AgendaViewMode = .list
    @State private var searchText = ""
    @State private var searchOpen = false
    @State private var focusDate = Date()
    /// 開いたままでも24時間を過ぎた見逃しを外すため、1分ごとに数え直す
    @State private var clockTick = Date()
    private static let minuteTimer = Timer.publish(every: 60, on: .main, in: .common).autoconnect()

    var body: some View {
        NavigationStack {
            ScrollViewReader { pageScroll in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 16) {
                        // Night UI: 日付 H1
                        Text(Self.todayLabel)
                            .font(NightTheme.font(30, weight: .semibold))
                            .padding(.top, 6)
                        // 次のアラーム欄は小さくし、その下に鳴動の状態を1行出す (#51 PR2)
                        AgendaNextAlarmCard(instance: nextAlarm, accent: accent, statusLine: ringStatus.line,
                                            showEvent: store.state.showNextEvent)
                        if ringStatus.showPermissionBanner {
                            NavigationLink { PermissionsView() } label: {
                                StatusBanner(message: "許可が\(ringStatus.missingPermissions)つ足りません。鳴らない・止められないことがあります", action: "直す")
                            }
                            .buttonStyle(.plain)
                        }
                        if store.state.muteAll {
                            MuteAllBanner {
                                store.setMuteAll(false)
                            }
                        }
                        if ringStatus.showMissedBanner {
                            // 行き先は原因の見える診断。鳴らせなかった物の一覧は診断の行から開く (#404)
                            NavigationLink { DiagnosticsView() } label: {
                                StatusBanner(message: String(localized: "直近24時間に鳴らせなかったアラームが\(ringStatus.recentMissed)件あります"),
                                             action: String(localized: "原因を見る"))
                            }
                            .buttonStyle(.plain)
                        }
                        // ヘッダー天気 (元アプリ: 現在気温+時間別予報)。地点設定がある時だけ。
                        if let nf = nowForecast {
                            WeatherHeaderRow(forecast: nf)
                        }
                        // Night UI: 4-way セグメント (一覧/3日/月/タイムライン) + 検索/同期
                        HStack(spacing: 10) {
                            NightSegment(labels: modes.map { $0.label }, selected: Binding(
                                get: { modes.firstIndex(of: viewMode) ?? 0 },
                                set: { i in
                                    viewMode = modes[i]
                                    if modes[i] != .list { focusDate = Date() }
                                }))
                            Button {
                                searchOpen.toggle()
                                if !searchOpen { searchText = "" }
                            } label: {
                                Image(systemName: "magnifyingglass")
                                    .foregroundStyle(searchOpen ? accent : .secondary)
                            }
                            SyncButton(status: manualSync.status) {
                                manualSync.request { await engine.resyncOutcome(reason: "manual") }
                            }
                        }
                        importedLine
                            .font(NightTheme.font(11)).foregroundStyle(NightTheme.muted)
                            .frame(maxWidth: .infinity, alignment: .trailing)
                            .padding(.top, -8)
                        switch viewMode {
                        case .list:
                            ForEach(groupedDays, id: \.0) { day, events in
                                DayCard(header: .make(dayKey: day), accent: accent, weekNumber: weekNumber(day), events: events, calendarColor: calColor, onTap: { ev in selected = ev },
                                        onToggle: { ev, on in toggleRing(ev, on) })
                            }
                            if groupedDays.isEmpty { emptyState }
                        case .month:
                            MonthGridView(month: focusDate, events: filteredEvents, focusDate: $focusDate, calendarColor: calColor, onSelect: { selected = $0 }, firstWeekday: store.state.firstWeekday)
                        case .threeDay:
                            ThreeDayColumnsView(startDate: focusDate, events: filteredEvents, calendarColor: calColor, onSelect: { selected = $0 })
                        case .timeline:
                            DayTimelineViewIOS(date: focusDate, events: filteredEvents, calendarColor: calColor, onSelect: { selected = $0 },
                                               pageScroll: pageScroll)
                        }
                    }
                    .padding()
                }
                .background(Color(uiColor: .systemGroupedBackground))
                .onReceive(Self.minuteTimer) { clockTick = $0 }
                .safeAreaInset(edge: .top) {
                    if searchOpen {
                        TextField("タイトルで絞り込み", text: $searchText)
                            .textFieldStyle(.roundedBorder)
                            .padding(.horizontal)
                            .padding(.vertical, 4)
                            .background(.bar)
                    }
                }
            }
        }
        .sheet(item: $selected) { ev in
            EventDetailSheet(display: ev, weather: weatherByLoc[ev.event.location],
                             weatherAt: weatherAtByLoc[ev.event.location])
        }
        .onChange(of: store.state.lastEvents) { _, events in
            // WHY: 時刻が動いた予定の指定は新しいキーへ移る。古い予定の詳細で選んでも効かないので閉じる (#283)
            if let ev = selected?.event, openedEventIsGone(ev.instanceKey, from: events) { selected = nil }
        }
        .task { await refreshWeather() }
        .task { await center.refresh(engine) }
    }

    // MARK: - データ整形

    /// セグメント順 = 一覧/3日/月/タイムライン (Night UI スペック)
    private let modes: [AgendaViewMode] = [.list, .threeDay, .month, .timeline]
    private var accent: Color { AppPalette.byId(store.state.themeId).accent }
    private static var todayLabel: String { DateText.string(.monthDayWeekday, Date()) }

    private var displayEvents: [DisplayEvent] { store.displayEvents(nowMillis: Engine.nowMillis) }

    /// 検索クエリ適用後のイベント (タイトル部分一致)
    private var filteredEvents: [DisplayEvent] {
        if searchText.isEmpty { return displayEvents }
        return displayEvents.filter { $0.event.title.localizedCaseInsensitiveContains(searchText) }
    }

    private var groupedDays: [(String, [DisplayEvent])] {
        let df = DateText.fixed("yyyy-MM-dd")
        var groups: [(String, [DisplayEvent])] = []
        for ev in filteredEvents {
            let key = df.string(from: Date(timeIntervalSince1970: TimeInterval(ev.event.displayStartMillis) / 1000))
            if let i = groups.firstIndex(where: { $0.0 == key }) {
                groups[i].1.append(ev)
            } else {
                groups.append((key, [ev]))
            }
        }
        return groups
    }

    private var nextAlarm: AlarmInstanceDTO? {
        store.state.nextBooked(after: Engine.nowMillis)
    }

    private func calColor(_ ev: DisplayEvent) -> Color { Color(argb: ev.calendarColor) }

    /// 鳴動の状態 (#51 PR2)。Android と同じ優先順 (shared `RingStatus`)
    private var ringStatus: RingStatusSummary {
        // 通知で届く予定がこの先にある時だけ、通知の許可も鳴らすのに要る側に数える。
        // 予約の行は予定を消しても日数で消えるまで残るので、今の予定一覧から決める
        let missing = PermissionPlan.missingForRinging(center.states,
                                                       notifyDeliveryAhead: displayEvents.contains { $0.notifies },
                                                       alarmMirrorsNotify: !engine.usesRealAlarms)
        return RingStatusSummary(missingPermissions: missing, recentMissed: recentMissedRecords.count, hasNextAlarm: nextAlarm != nil,
                                 allMuted: store.state.muteAll)
    }

    /// 直近24時間に鳴らせなかった予約 (件数と一覧の両方の元)。監査ログ (50件) や予約の行 (単発を使い直すと消える)
    /// ではなく、鳴動の結果だけの記録から鳴動時刻で取る (#51 PR3)。clockTick で1分ごとに取り直す
    private var recentMissedRecords: [AuditEntry] {
        _ = clockTick
        return RingHistory.recentMissed(store.state.ringHistory, nowMillis: Engine.nowMillis)
    }

    /// 行のスイッチ: その予定だけ鳴らす／鳴らさない (個別指定は種類などの設定より優先される)。
    /// ON は、指定を外すとそのまま鳴る予定なら指定を外す (通知だけの予定を全画面のアラームに格上げしない)。
    /// 外すと鳴らない予定だけ「アラーム」を書く
    private func toggleRing(_ ev: DisplayEvent, _ on: Bool) {
        let key = ev.event.instanceKey
        let ov = store.state.overrides[key]
        store.replaceOverride(instanceKey: key, with: overrideAfterRingSwitch(ov, on: on, defaultSilenced: ev.defaultSilenced))
        Task {
            if await !engine.resyncAfterEventChange(key, reason: "event toggle") { toast.show(eventChangeNotBookedMessage) }
        }
    }

    /// 今見えている予定が、いつの取り込みの物か (#262)
    private var importedLine: Text {
        _ = clockTick
        guard let millis = store.state.lastImportedAtMillis else { return Text("まだ予定を取り込んでいません") }
        return Text("最終取り込み \(DateText.stamp(millis: millis, nowMillis: Engine.nowMillis))")
    }

    /// 週番号を出す設定の時だけ、その日の ISO 週番号を返す (#106)
    private func weekNumber(_ key: String) -> Int? {
        guard store.state.showWeekNumbers else { return nil }
        let df = DateText.fixed("yyyy-MM-dd")
        guard let d = df.date(from: key) else { return nil }
        return WeekDisplay.isoWeekNumber(d)
    }

    private var emptyState: some View {
        VStack(spacing: 12) {
            Image(systemName: "calendar.badge.checkmark")
                .font(.system(size: 40))
                .foregroundStyle(.secondary)
            Text("この先2週間の予定はありません")
                .font(NightTheme.font(15, weight: .medium))
                .foregroundStyle(.secondary)
            // 予定が無い時の画面 (#51 PR2): 何をすれば鳴るようになるかを1行で
            Text("カレンダーに予定を入れると、ここに並んで前もって鳴ります")
                .font(NightTheme.font(12))
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
        .padding(.top, 80)
    }

    private func refreshWeather() async {
        guard store.state.weatherEnabled else { return }
        let svc = WeatherService()
        // ヘッダー用 現在+時間別
        let loc = store.state.weatherLocation
        if store.state.weatherHeaderEnabled && !loc.isEmpty {
            nowForecast = await svc.now(for: loc, hours: 9)
        } else {
            nowForecast = nil
        }
        let locs = Set(displayEvents.map { $0.event.location }.filter { !$0.isEmpty })
        for loc in locs {
            if let f = await svc.forecast(for: loc) {
                weatherByLoc[loc] = f
                weatherAtByLoc[loc] = Date()
            }
        }
    }
}

/// 現在気温 + 時間別チップの1行 (Android WeatherHeaderRow と同等)。
struct WeatherHeaderRow: View {
    let forecast: WeatherService.NowForecast
    private static let isoFmt = DateText.fixed("yyyy-MM-dd'T'HH:mm")

    var body: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 14) {
                Label(
                    "\(Int(forecast.current.temperature))°",
                    systemImage: WeatherService.icon(forecast.current.weatherCode)
                )
                .font(NightTheme.font(14, weight: .medium))
                ForEach(forecast.hourly.prefix(9), id: \.time) { h in
                    let hr = Self.isoFmt.date(from: h.time).map { DateText.string(.hour, $0) } ?? ""
                    HStack(spacing: 4) {
                        Text(hr)
                        Image(systemName: WeatherService.icon(h.weatherCode))
                        Text("\(Int(h.temperature))°")
                    }
                    .font(NightTheme.font(12))
                    .foregroundStyle(.secondary)
                }
            }
            .padding(.horizontal, 4)
        }
        .scrollIndicators(.hidden)
    }
}

// MARK: - 部品

/// 予定画面の次のアラーム欄 (#51 PR2 で小さくした): タイトルと時刻を1段に、下に鳴動の状態を1行。
/// アラーム一覧の大きい欄 (NextAlarmBanner) はそのまま
struct AgendaNextAlarmCard: View {
    @Environment(\.dynamicTypeSize) private var typeSize
    let instance: AlarmInstanceDTO?
    let accent: Color
    let statusLine: String
    /// 「メイン画面に次の予定を出す」OFF の時は予定の欄だけ隠し、鳴動の状態の1行は残す (#151)
    var showEvent: Bool = true
    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            if showEvent {
                // 大きい文字では時刻が幅を取り、題が縦に潰れるので、上下に並べる
                let layout = typeSize >= .xxLarge
                    ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4)) : AnyLayout(HStackLayout(spacing: 8))
                layout {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("次のアラーム")
                            .font(NightTheme.font(12, weight: .semibold))
                            .tracking(1)
                            .foregroundStyle(accent)
                        Text(instance?.title ?? "なし")
                            .font(NightTheme.font(15))
                            .foregroundStyle(NightTheme.muted)
                            .lineLimit(1)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    if let instance {
                        Text(DateText.string(.time, millis: instance.triggerAtMillis))
                            .font(NightTheme.numFont(36, weight: .light))
                            .lineLimit(1)
                            .minimumScaleFactor(0.5)
                            .layoutPriority(1)
                            .foregroundStyle(NightTheme.onNight)
                    }
                }
            }
            Text(statusLine)
                .font(NightTheme.font(12))
                .foregroundStyle(.secondary)
                // 大きい文字で2行に収めると「鳴らないことがあ…」と警告の終わりが切れる
                .lineLimit(typeSize >= .xxLarge ? nil : 2)
                .accessibilityLabel("鳴動の状態: \(statusLine)")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 18).padding(.vertical, 12)
        .background(accent.opacity(0.15), in: RoundedRectangle(cornerRadius: 22))
    }
}

/// 許可が足りない時・鳴らせなかった時のバナー (#51 PR2)
struct StatusBanner: View {
    let message: String
    let action: String?
    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.orange)
            Text(message).font(NightTheme.font(12)).foregroundStyle(.primary)
                .frame(maxWidth: .infinity, alignment: .leading)
            if let action {
                Text(action).font(NightTheme.font(12, weight: .semibold)).foregroundStyle(NightTheme.indigo)
            }
        }
        .padding(.horizontal, 14).padding(.vertical, 10)
        .background(Color.orange.opacity(0.12), in: RoundedRectangle(cornerRadius: 16))
    }
}

/// 「アラームをすべてミュート」の間、予定とアラームのタブに出す帯 (#273)。その場で解除できる
struct MuteAllBanner: View {
    let onUnmute: () -> Void
    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.orange)
            Text("すべてのアラームをミュート中です").font(NightTheme.font(12)).foregroundStyle(.primary)
                .padding(.vertical, 10)
                .frame(maxWidth: .infinity, alignment: .leading)
            Button(action: onUnmute) {
                // NOTE: 字だけだと押せる所が狭いので、帯の高さいっぱいを押せるようにする
                Text("解除").font(NightTheme.font(12, weight: .semibold)).foregroundStyle(NightTheme.indigo)
                    .padding(.vertical, 10).padding(.horizontal, 14)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        }
        .padding(.leading, 14)
        .background(Color.orange.opacity(0.12), in: RoundedRectangle(cornerRadius: 16))
    }
}

/// 直近24時間に鳴らせなかったアラームの一覧 (見逃しバナーの行き先)。件数と同じ予約の行を並べる
struct MissedAlarmsView: View {
    let records: [AuditEntry]
    var body: some View {
        List {
            if records.isEmpty {
                Text("直近24時間に鳴らせなかったアラームはありません").foregroundStyle(.secondary)
            }
            ForEach(records) { rec in
                VStack(alignment: .leading, spacing: 2) {
                    Text(SharedDomain.displayTitle(rec.title ?? "", kind: "EVENT"))
                    Text(Self.label(rec.triggerAtMillis ?? rec.atMillis))
                        .font(NightTheme.font(12)).foregroundStyle(.secondary)
                }
            }
            Section {
                Text("端末の電源が切れていた、通知の許可が外れていた、などで鳴らせなかった分です")
                    .font(NightTheme.font(12)).foregroundStyle(.secondary)
            }
        }
        .navigationTitle("鳴らせなかったアラーム")
    }

    static func label(_ millis: Int64) -> String {
        String(localized: "\(DateText.dateTime(.shortDateWeekday, millis: millis)) に鳴る予定でした")
    }
}

/// 鳴動の状態の1行 (Android と同じ文言・優先順。正本は shared の `RingStatus`)
struct RingStatusSummary {
    let missingPermissions: Int
    let recentMissed: Int
    let hasNextAlarm: Bool
    var allMuted: Bool = false

    /// NOTE: shared の RingStatus.Kind と同じ名前。iOS は音量を読めないので ALARM_MUTED を作らない
    enum Kind: String {
        case missingPermission = "MISSING_PERMISSION"
        case allMuted = "ALL_MUTED"
        case missedRecently = "MISSED_RECENTLY"
        case noAlarm = "NO_ALARM"
        case ready = "READY"
    }

    var kind: Kind {
        Kind(rawValue: SharedDomain.ringStatusKind(missingPermissions: missingPermissions, recentMissed: recentMissed,
                                                   hasNextAlarm: hasNextAlarm, allMuted: allMuted)) ?? .ready
    }

    var shownMissingPermissions: Int { max(0, missingPermissions) }
    var shownRecentMissed: Int { max(0, recentMissed) }
    var showPermissionBanner: Bool { shownMissingPermissions > 0 }
    var showMissedBanner: Bool { shownRecentMissed > 0 }

    var line: String {
        switch kind {
        case .missingPermission: return String(localized: "許可が\(missingPermissions)つ足りません。このままだと鳴らないことがあります")
        // NOTE: iOS の resync は、スヌーズ中の回を全ミュートの間も持ち越して鳴らす
        case .allMuted: return String(localized: "すべてのアラームをミュート中です。通知・タイマー・スヌーズ中のアラームは届きます")
        case .missedRecently: return String(localized: "直近24時間に鳴らせなかったアラームが\(recentMissed)件あります")
        case .noAlarm: return String(localized: "予約中のアラームはありません")
        case .ready: return String(localized: "鳴る準備ができています")
        }
    }
}

/// Night UI hero card: accent-soft 背景 r28 + Outfit 64 時刻 + ドット+タイトル
struct NextAlarmBanner: View {
    // WHY: 渡される値は変わらないので、読んでおかないと 12/24時間を切り替えて戻った時に描き直されない
    @Environment(\.locale) private var locale
    let instance: AlarmInstanceDTO
    let accent: Color
    var body: some View {
        let _ = locale
        VStack(alignment: .leading, spacing: 6) {
            Text("次のアラーム")
                .font(NightTheme.font(12, weight: .semibold))
                .tracking(1)
                .foregroundStyle(accent)
            Text(DateText.string(.time, millis: instance.triggerAtMillis))
                .font(NightTheme.numFont(64, weight: .light))
                .lineLimit(1)
                .minimumScaleFactor(0.5)
                .tracking(-2)
                .foregroundStyle(NightTheme.onNight)
            HStack(spacing: 8) {
                Circle().fill(accent).frame(width: 8, height: 8)
                Text(instance.title)
                    .font(NightTheme.font(15))
                    .foregroundStyle(NightTheme.muted)
                    .lineLimit(1)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 22).padding(.vertical, 18)
        .background(accent.opacity(0.15), in: RoundedRectangle(cornerRadius: 28))
    }
}

/// 予定の一覧の日付の見出し (#404)。日付は全部の日に出し、今日と明日は右に言葉を続ける
struct AgendaDayHeader: Equatable {
    enum Relative { case today, tomorrow }
    let date: String
    let relative: Relative?

    var relativeText: String? {
        switch relative {
        case .today: return String(localized: "今日")
        case .tomorrow: return String(localized: "明日")
        case nil: return nil
        }
    }

    /// dayKey は groupedDays のキー ("yyyy-MM-dd")
    static func make(dayKey: String, now: Date = Date(), calendar: Calendar = .current, locale: Locale = .current) -> AgendaDayHeader {
        guard let day = DateText.fixed("yyyy-MM-dd", timeZone: calendar.timeZone).date(from: dayKey) else {
            return AgendaDayHeader(date: dayKey, relative: nil)
        }
        let tomorrow = calendar.date(byAdding: .day, value: 1, to: calendar.startOfDay(for: now))
        let relative: Relative? = calendar.isDate(day, inSameDayAs: now) ? .today
            : tomorrow.map { calendar.isDate(day, inSameDayAs: $0) } == true ? .tomorrow : nil
        return AgendaDayHeader(date: DateText.string(.ringDate, day, locale: locale, timeZone: calendar.timeZone), relative: relative)
    }
}

struct DayCard: View {
    let header: AgendaDayHeader
    let accent: Color
    var weekNumber: Int? = nil
    let events: [DisplayEvent]
    let calendarColor: (DisplayEvent) -> Color
    let onTap: (DisplayEvent) -> Void
    /// 渡された時は行の右端を鳴らす／鳴らさないのスイッチにする
    var onToggle: ((DisplayEvent, Bool) -> Void)? = nil

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 8) {
                Text(header.date)
                    .font(NightTheme.numFont(16, weight: .medium))
                    .foregroundStyle(NightTheme.onNight)
                if let relative = header.relativeText {
                    Text(relative)
                        .font(NightTheme.font(13, weight: .semibold))
                        .foregroundStyle(header.relative == .today ? accent : NightTheme.muted)
                }
                Spacer()
                if let weekNumber {
                    Text("第\(weekNumber)週")
                        .font(NightTheme.font(12, weight: .medium))
                        .foregroundStyle(NightTheme.muted)
                }
            }
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(.isHeader)
            .padding(.bottom, 6)
            VStack(spacing: 0) {
                ForEach(events) { ev in
                    EventRow(ev: ev, accent: calendarColor(ev), onToggle: onToggle.map { t in { on in t(ev, on) } })
                        .onTapGesture { onTap(ev) }
                }
            }
            .background(NightTheme.nightSurface, in: RoundedRectangle(cornerRadius: 22))
        }
    }
}

/// 予定行: Outfit 時刻列 + カレンダー色ドット + タイトル + ベル + オフセット (Night UI)
struct EventRow: View {
    @EnvironmentObject var store: Store
    @Environment(\.dynamicTypeSize) private var typeSize
    let ev: DisplayEvent
    let accent: Color
    var onToggle: ((Bool) -> Void)? = nil

    var body: some View {
        HStack(spacing: 12) {
            if !timeOnTop { timeColumn }
            Circle()
                .fill(accent)
                .frame(width: 8, height: 8)
            VStack(alignment: .leading, spacing: 2) {
                if timeOnTop { timeColumn }
                Text(ev.event.title)
                    .font(NightTheme.font(15))
                    .lineLimit(timeOnTop ? 2 : 1)
                    .foregroundStyle(ev.muted ? .secondary : .primary)
                // 「○分前」の札は予定名の下の段 (カレンダー名の前) に置く (#227)。
                // 右端に並べると予定名が途中で切れるため (Android の EventRow と同じ並び)
                if let reason = ev.silenceReason?.line {
                    Text(reason)
                        .font(NightTheme.font(12))
                        .foregroundStyle(.secondary)
                        .lineLimit(timeOnTop ? 2 : 1)
                } else if showsLead || !place.isEmpty {
                    HStack(spacing: 6) {
                        if showsLead {
                            Text("\(ev.effectiveMinutes)分前")
                                .font(NightTheme.font(11))
                                .foregroundStyle(accent)
                                .padding(.horizontal, 8).padding(.vertical, 3)
                                .background(accent.opacity(0.15), in: RoundedRectangle(cornerRadius: 10))
                        }
                        if !place.isEmpty {
                            Text(place)
                                .font(NightTheme.font(12))
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }
                    }
                }
                // この予定が鳴る時刻と出どころ (#482, Android の RingTimesLine と同じ)
                if !ev.muted, let line = ringTimesText(ev.ringTimes) {
                    Text(line)
                        .font(NightTheme.font(11))
                        .foregroundStyle(accent)
                        .lineLimit(1)
                }
            }
            Spacer()
            if ev.muted {
                if onToggle == nil {
                    Image(systemName: "bell.slash").foregroundStyle(.secondary).font(.system(size: 14))
                }
            } else {
                if onToggle == nil {
                    Image(systemName: "bell.fill").foregroundStyle(accent).font(.system(size: 14))
                }
            }
            if let onToggle {
                // カレンダーごと・アカウントごと・終日の予定を鳴らさない設定・すべてミュート中の鳴らない行は、スイッチを入れても鳴らないので押せなくする
                // (すべてミュート中でも通知で鳴る行は切れる)
                Toggle("", isOn: Binding(get: { !ev.muted }, set: { onToggle($0) }))
                    .toggleStyle(NightToggleStyle(palette: AppPalette.byId(store.state.themeId)))
                    .labelsHidden()
                    .disabled(ev.switchLocked)
                    .accessibilityLabel(ev.calendarOff ? "カレンダーが鳴らさない設定です。設定のカレンダー欄で変えられます"
                        : ev.accountOff ? "このアカウントは鳴らさない設定です。設定のカレンダー欄のアカウントで変えられます"
                        : ev.allDayOff ? "このカレンダーは終日の予定を鳴らさない設定です。設定のカレンダー欄で変えられます"
                        : ev.muteAll && ev.muted ? "アラームをすべてミュート中です。設定で解除できます"
                        : "\(ev.event.title)で鳴らす")
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
    }

    private var showsLead: Bool { !ev.muted && ev.effectiveMinutes > 0 }
    private var place: String { [ev.calendarName, ev.event.location].filter { !$0.isEmpty }.joined(separator: " · ") }

    /// 書体の幅で一番長くなる時刻 (分)。24時間は 20:00、12時間は 10:00 AM と 10:00 PM
    private static let widestMinutes: [Int] = [600, 1200, 1320]
    /// 大きい文字では時刻だけで行の半分を使うので、題の上に置く
    private var timeOnTop: Bool { typeSize.isAccessibilitySize }

    // WHY: 時刻の幅は数字と文字の大きさで変わる。行で題の左がそろうよう、一番長い時刻の幅を全部の行で取る
    private var timeColumn: some View {
        let size: CGFloat = DateText.is24Hour() ? 20 : 16
        let label = Self.timeLabel(ev.event)
        return ZStack(alignment: .topLeading) {
            ForEach(Self.widestMinutes, id: \.self) { minute in
                Text(DateText.clock(minuteOfDay: minute)).hidden()
            }
            VStack(alignment: .leading, spacing: 0) {
                Text(label.start)
                if let end = label.end {
                    Text(end).font(NightTheme.numFont(11)).foregroundStyle(NightTheme.muted)
                }
            }
        }
        .font(NightTheme.numFont(size, weight: .medium))
        .lineLimit(1)
        .fixedSize()
        .frame(minWidth: 52, alignment: .leading)
    }

    /// 終日と、23時間以上か長さ 0 以下の予定は「終日」とだけ出す (#405)。Android の AgendaScreen と同じ決まり
    static func timeLabel(_ ev: CalendarEventDTO, locale: Locale = .current, timeZone: TimeZone = .current) -> (start: String, end: String?) {
        if ev.allDay || ev.endMillis - ev.startMillis >= 23 * 3_600_000 || ev.endMillis <= ev.startMillis {
            return (String(localized: "終日"), nil)
        }
        return (DateText.string(.time, millis: ev.startMillis, locale: locale, timeZone: timeZone),
                "~" + DateText.string(.time, millis: ev.endMillis, locale: locale, timeZone: timeZone))
    }
}

/// 予定画面の行と、設定の「鳴動の状態」が同じ予定の一覧から数えるための入口 (#51 PR2/PR3)。
/// 予約の記録は予定を消しても日数で消えるまで残るので、通知の許可が要るかは記録ではなくこの一覧で決める
extension Store {
    func displayEvents(nowMillis now: Int64) -> [DisplayEvent] {
        let horizon = now + 14 * 86_400_000
        // 「カレンダーの通知どおり」は取り込みの設定に関わらずカレンダーの通知を使う (shared `AlarmExpander.planRings`, #482)
        let follow = state.followCalendarReminders
        let appOffsetIds = Store.appOffsetCalendarIds(state)
        let visible = state.lastEvents
            .filter { $0.displayEndMillis >= now && $0.displayStartMillis < horizon }
            // このアプリで使わないアカウントの予定は出さない (#74)
            .filter { !isHiddenCalendar($0.calendarId) }
            .sorted { $0.displayStartMillis < $1.displayStartMillis }
        // 各予定が鳴る時刻と出どころ (#482)。予約の展開と同じ入力・同じ規則で shared に並べさせる
        let ringTimes = SharedDomain.ringTimes(ExpandRequest(
            events: visible,
            calendarRules: effectiveCalendarRules(),
            overrides: state.overrides,
            nowMillis: now,
            horizonMillis: horizon,
            zoneId: TimeZone.current.identifier,
            defaultMinutesBefore: state.defaultMinutesBefore,
            defaultSnoozeMinutes: state.defaultSnoozeMinutes,
            defaultStartAction: state.defaultStartAction,
            defaultReminderAction: state.defaultReminderAction,
            titleCodes: state.titleCodes,
            inviteFilter: state.inviteFilter,
            eventTypeFilter: state.eventTypeFilter,
            importEventReminders: state.importEventReminders,
            muteAll: state.muteAll,
            commonExtraOffsets: state.extraReminderOffsets,
            followCalendarReminders: follow,
            appOffsetCalendarIds: appOffsetIds
        ))?.byInstanceKey ?? [:]
        // WHY: 読めなかった時は、全部の予定を絞り込みを通る物として出す。鳴る予定を鳴らないと出す方が害が大きい
        let filters = SharedDomain.eventFilters(FilterRequest(
            events: visible, overrides: state.overrides,
            inviteFilter: state.inviteFilter, eventTypeFilter: state.eventTypeFilter))
        return visible
            .map { ev in
                let ov = state.overrides[ev.instanceKey]
                // 共通リマインダー (#143) を展開と同じ規則で足す。共通リマインダーだけで鳴る予定を OFF と出さない
                let rule = withCommonReminders(self.rule(for: ev.calendarId), state.extraReminderOffsets)
                let cal = state.calendars.first { $0.id == ev.calendarId }
                // 終日を鳴らさないカレンダーの終日予定は、個別指定より先に展開で外れる (shared `AlarmExpander.allDaySuppressed`)
                let allDayOff = ev.allDay && rule.allDayMinutes < 0
                // 鳴らさないアカウント (#74) の予定も、展開 (effectiveCalendarRules で enabled=false) が個別指定より先に外す
                let accountOff = !accountAllowsRing(ev.calendarId)
                // 展開が予定ごとの指定より先に外す予定 (カレンダー・アカウント・終日・種類と招待のフィルタ)
                let filtered = filters?.blocked[ev.instanceKey]
                let filteredWithoutOverride = filters?.blockedWithoutOverride.contains(ev.instanceKey) ?? false
                let dropped = !rule.enabled || accountOff || allDayOff || filtered != nil
                // 通知どおりで鳴らすかは予定ごとに決まる。カレンダー・アカウント・予定で何分前を選んだ物は外れる
                // (shared `SharedBridge.expand` の appOffsetCalendarIds と `followsCalendarReminders`)
                let followsThis = follow && ov?.minutesBefore == nil && !appOffsetIds.contains(ev.calendarId)
                let useReminders = state.importEventReminders
                let actions = resolvedRingActions(ev, rule, ov, state.titleCodes,
                                                  importReminders: useReminders, follow: followsThis)
                return DisplayEvent(
                    event: ev,
                    calendarName: cal?.name ?? "",
                    calendarColor: cal?.color ?? 0xFF888888,
                    // 招待フィルタもミュート判定に含める (一覧表示と鳴動の一致)
                    // 予約の展開と同じ判定を使い、一覧の鳴る／鳴らない表示を実際の予約と一致させる (#79)
                    // 行のスイッチが実際の予約と食い違わないよう、開始とリマインダーの解決後の動作まで見る
                    muted: dropped
                        || resolvedActionsMuted(ev, rule, ov, state.titleCodes,
                                                importReminders: useReminders,
                                                muteAll: state.muteAll, follow: followsThis),
                    // 通知どおりでアプリの何分前を使わない予定には「○分前」の札を出さない (Android の予定一覧と同じ, #482)
                    effectiveMinutes: followsThis
                        ? 0 : (ov?.minutesBefore ?? rule.minutesBefore),
                    calendarOff: !rule.enabled,
                    accountOff: accountOff,
                    allDayOff: allDayOff,
                    muteAll: state.muteAll,
                    // 始まる前の予定で通知の動作を使うものは、通知の許可が無いと届かない
                    notifies: !dropped && notificationDeliveryAhead(ev, rule, ov, actions: actions, importReminders: useReminders, muteAll: state.muteAll, nowMillis: now, follow: followsThis),
                    defaultSilenced: silencedWithoutOverride(ev, rule, ov, state.titleCodes,
                                                             filteredOut: filteredWithoutOverride,
                                                             importReminders: useReminders, follow: followsThis),
                    // ON で戻る先がすべてミュートで外れるなら押せなくする (今の muted ではなく戻る先で決める)
                    restoreSilenced: silencedWithoutOverride(ev, rule, ov, state.titleCodes,
                                                             filteredOut: filteredWithoutOverride,
                                                             importReminders: useReminders,
                                                             muteAll: state.muteAll, follow: followsThis),
                    // 鳴らないアカウントの予定は shared が知らない (effectiveCalendarRules で enabled=false) ので、ここで外す
                    ringTimes: dropped ? [] : (ringTimes[ev.instanceKey] ?? []),
                    silenceReason: silenceReason(ev, rule, ov, state.titleCodes,
                                                 filtered: filtered,
                                                 importReminders: useReminders, muteAll: state.muteAll,
                                                 accountOff: accountOff, follow: followsThis)
                )
            }
    }
}
