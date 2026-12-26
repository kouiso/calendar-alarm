import SwiftUI

/// 予定画面のビュー種別 (元アプリ: 一覧/月/3日/日タイムライン)
enum AgendaViewMode: String, CaseIterable, Identifiable {
    case list, month, threeDay, timeline
    var id: String { rawValue }
    var icon: String {
        switch self {
        case .list: return "list.bullet"
        case .month: return "calendar"
        case .threeDay: return "rectangle.split.3x1"
        case .timeline: return "clock"
        }
    }
    var label: String {
        switch self {
        case .list: return String(localized: "一覧")
        case .month: return String(localized: "月")
        case .threeDay: return String(localized: "3日")
        // デザイン正本の推奨 (「タイムライン」は狭い幅で2行に折れる)
        case .timeline: return String(localized: "時間軸")
        }
    }
}

// MARK: - 月表示

/// 月グリッド + イベントドット。日タップで下にその日の一覧を出す。列は設定の週の始まりから並ぶ。
struct MonthGridView: View {
    let month: Date
    let events: [DisplayEvent]
    @Binding var focusDate: Date
    let calendarColor: (DisplayEvent) -> Color
    let onSelect: (DisplayEvent) -> Void
    var firstWeekday: Int = WeekDisplay.defaultFirstWeekday

    private var cal: Calendar { Calendar.current }
    private static let df = DateText.fixed("yyyy-MM-dd")

    var body: some View {
        let first = cal.date(from: cal.dateComponents([.year, .month], from: month))!
        // 設定の週の始まりから並べる (#106)
        let firstIso = WeekDisplay.iso(fromCalendarWeekday: cal.component(.weekday, from: first))
        let weekdayOffset = (firstIso - WeekDisplay.normalize(firstWeekday) + 7) % 7
        let gridStart = cal.date(byAdding: .day, value: -weekdayOffset, to: first)!
        let byDay = Dictionary(grouping: events) { Self.df.string(from: $0.startDate) }

        // 週番号列なし / 日曜赤・土曜青
        let dark = UITraitCollection.current.userInterfaceStyle == .dark
        let sundayRed = dark ? Color(red: 1, green: 0.56, blue: 0.56) : Color(red: 0.78, green: 0.16, blue: 0.16)
        let saturdayBlue = dark ? Color(red: 0.49, green: 0.53, blue: 1) : Color(red: 0.12, green: 0.44, blue: 0.82)
        VStack(spacing: 0) {
            HStack(spacing: 0) {
                ForEach(WeekDisplay.order(firstWeekday), id: \.self) { iso in
                    Text(WeekDisplay.label(iso)).font(NightTheme.font(11))
                        .foregroundStyle(iso == 7 ? sundayRed : iso == 6 ? saturdayBlue : NightTheme.muted)
                        .frame(maxWidth: .infinity, minHeight: 22)
                }
            }
            ForEach(0..<6, id: \.self) { w in
                let weekStart = cal.date(byAdding: .day, value: w * 7, to: gridStart)!
                if cal.isDate(weekStart, equalTo: first, toGranularity: .month) || weekStart < endOfMonth(first) {
                    HStack(spacing: 0) {
                        ForEach(0..<7, id: \.self) { d in
                            let date = cal.date(byAdding: .day, value: d, to: weekStart)!
                            let inMonth = cal.isDate(date, equalTo: first, toGranularity: .month)
                            let dayEvents = byDay[Self.df.string(from: date)] ?? []
                            let isToday = cal.isDateInToday(date)
                            let isFocus = cal.isDate(date, inSameDayAs: focusDate)
                            // テーマ色は「鳴る/オン」専用なので中立色にする (#51 PR3)。
                            // 今日 = 文字色で塗った丸、選択日 = surfaceVariant の塗りに outline の枠
                            let selected = isFocus && !isToday
                            VStack(spacing: 2) {
                                ZStack {
                                    Circle()
                                        .fill(isToday ? NightTheme.onNight : selected ? NightTheme.surfaceVariant : Color.clear)
                                        .frame(width: 30, height: 30)
                                    Circle()
                                        .stroke(NightTheme.outline, lineWidth: selected ? 1.5 : 0)
                                        .frame(width: 30, height: 30)
                                    Text("\(cal.component(.day, from: date))")
                                        .font(NightTheme.numFont(16,
                                            weight: isToday || isFocus ? .medium : .regular))
                                        .foregroundStyle(
                                            isToday ? NightTheme.nightSurface
                                            : !inMonth ? Color.secondary.opacity(0.35)
                                            // 列番号ではなく実際の曜日で色を決める (週の始まりを変えても日曜は赤)
                                            : cal.component(.weekday, from: date) == 1 ? sundayRed
                                            : cal.component(.weekday, from: date) == 7 ? saturdayBlue
                                            : .primary)
                                }
                                HStack(spacing: 2) {
                                    ForEach(dayEvents.prefix(2)) { ev in
                                        Circle().fill(calendarColor(ev)).frame(width: 5, height: 5)
                                    }
                                }
                                .frame(height: 5)
                            }
                            .frame(maxWidth: .infinity).frame(height: 40)
                            .contentShape(Rectangle())
                            .accessibilityElement(children: .combine)
                            .accessibilityAddTraits(.isButton)
                            .onTapGesture { focusDate = date }
                        }
                    }
                }
            }
            // 選択日のイベント
            let dayEvents = byDay[Self.df.string(from: focusDate)] ?? []
            if !dayEvents.isEmpty {
                EventListCard(events: dayEvents) { ev in
                    EventRow(ev: ev, calendarColor: calendarColor(ev))
                        .onTapGesture { onSelect(ev) }
                }
                .padding(.top, 10)
            }
        }
    }

    private func endOfMonth(_ first: Date) -> Date {
        cal.date(byAdding: DateComponents(month: 1, day: -1), to: first)!
    }

}

private extension DisplayEvent {
    var startDate: Date { Date(timeIntervalSince1970: TimeInterval(event.displayStartMillis) / 1000) }
    var endDate: Date { Date(timeIntervalSince1970: TimeInterval(event.displayEndMillis) / 1000) }
}

// MARK: - 3日表示

struct ThreeDayColumnsView: View {
    let startDate: Date
    let events: [DisplayEvent]
    let calendarColor: (DisplayEvent) -> Color
    let onSelect: (DisplayEvent) -> Void

    private var cal: Calendar { Calendar.current }
    private static let df = DateText.fixed("yyyy-MM-dd")

    var body: some View {
        let byDay = Dictionary(grouping: events) { Self.df.string(from: $0.startDate) }
        HStack(alignment: .top, spacing: 8) {
            ForEach(0..<3, id: \.self) { i in
                let date = cal.date(byAdding: .day, value: i, to: startDate)!
                let dayEvents = byDay[Self.df.string(from: date)] ?? []
                VStack(spacing: 6) {
                    // 今日の見出しは中立色。テーマ色は「鳴る/オン」専用なので使わない (#51 PR3)
                    Text(DateText.string(.dayWeekday, date))
                        .font(NightTheme.numFont(20, weight: .medium))
                        .lineLimit(1)
                        .minimumScaleFactor(0.6)
                        .foregroundStyle(.primary)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 5)
                        .background(cal.isDateInToday(date) ? NightTheme.border : Color.clear,
                                    in: RoundedRectangle(cornerRadius: 12))
                    ForEach(dayEvents) { ev in
                        VStack(alignment: .leading, spacing: 2) {
                            Text(ev.event.allDay ? String(localized: "終日") : DateText.string(.time, ev.startDate))
                                .font(NightTheme.numFont(11, weight: .regular))
                                .foregroundStyle(.secondary)
                            Text(ev.event.title)
                                .font(NightTheme.font(13, weight: .medium))
                                .lineLimit(2)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, 9).padding(.vertical, 8)
                        .background(calendarColor(ev).opacity(0.16),
                                    in: RoundedRectangle(cornerRadius: 12))
                        .accessibilityElement(children: .combine)
                        .accessibilityAddTraits(.isButton)
                        .onTapGesture { onSelect(ev) }
                    }
                }
                .frame(maxWidth: .infinity)
            }
        }
    }
}

// MARK: - 日タイムライン

struct DayTimelineViewIOS: View {
    let date: Date
    let events: [DisplayEvent]
    let calendarColor: (DisplayEvent) -> Color
    let onSelect: (DisplayEvent) -> Void
    /// 予定画面全体の縦スクロール。時間軸は自分では縦に送らず、予定画面のスクロールに乗る。
    /// 同じ向きの ScrollView を入れ子にすると外側だけが動き、内側の scrollTo が効かないため (#51 PR3)
    let pageScroll: ScrollViewProxy
    /// 試験で今の時刻を決める
    var clock: (Date) -> Date = { $0 }

    /// numFont が文字の大きさの設定で広がるのと同じ倍率
    @ScaledMetric(relativeTo: .body) private var textScale: CGFloat = 1
    /// WHY: 高さが 48 のままだと、大きい文字で予定の時刻が面からはみ出す
    private var hourH: CGFloat { 48 * max(textScale, 1) }
    /// WHY: 2倍を超えて広げると、360 の幅で予定の題の場所が残らない。超えた分は字を縮めて幅に収める
    private var axisScale: CGFloat { min(textScale, 2) }
    /// 「12:00 PM」は24時間表記の幅に入らない
    private var axisWidth: CGFloat { (DateText.is24Hour() ? 36 : 52) * axisScale }
    private var cal: Calendar { Calendar.current }

    static func hourID(_ h: Int) -> String { "timeline-hour-\(h)" }

    /// 「今」の文字の下地に一部だけ隠れる時刻の目盛り。
    /// WHY: 下地は上下8、目盛りの数字は上下4ほどなので、線の間が12 (15分) より近いと数字が切れて見える。どれも文字と同じ倍率で広がる
    static func coveredHour(nowMinute: Double) -> Int? {
        let hour = (nowMinute / 60).rounded()
        return hour < 24 && abs(nowMinute - hour * 60) <= 15 ? Int(hour) : nil
    }

    var body: some View {
        let dayEvents = events.filter { cal.isDate($0.startDate, inSameDayAs: date) }
        let allDay = dayEvents.filter { $0.event.allDay || $0.event.endMillis - $0.event.startMillis >= 23 * 3_600_000 }
        let timed = dayEvents.filter { !allDay.contains($0) }

        VStack(spacing: 8) {
            if !allDay.isEmpty {
                _FlowLayout(spacing: 6) {
                    ForEach(allDay) { ev in
                        Text(ev.event.title)
                            .font(NightTheme.font(12))
                            .padding(6)
                            .background(calendarColor(ev).opacity(0.2),
                                        in: RoundedRectangle(cornerRadius: 8))
                            .accessibilityElement(children: .combine)
                            .accessibilityAddTraits(.isButton)
                            .onTapGesture { onSelect(ev) }
                    }
                }
            }
            ZStack(alignment: .topLeading) {
                // 時間目盛り
                VStack(spacing: 0) {
                    ForEach(0..<24, id: \.self) { h in
                        HStack(alignment: .top, spacing: 8) {
                            Text(DateText.clock(minuteOfDay: h * 60, .timePadded))
                                .font(NightTheme.numFont(11, weight: .regular))
                                .foregroundStyle(NightTheme.muted)
                                .lineLimit(1)
                                .minimumScaleFactor(0.5)
                                .frame(width: axisWidth, alignment: .trailing)
                                .offset(y: -7 * axisScale)
                            Rectangle().fill(NightTheme.divider).frame(height: 1)
                        }
                        .frame(height: hourH, alignment: .top)
                        .id(Self.hourID(h))
                    }
                }
                // イベントブロック
                ForEach(timed) { ev in
                    let s = ev.startDate
                    let e = max(ev.endDate, s.addingTimeInterval(15 * 60))
                    let startMin = minutesOfDay(s)
                    let dur = min((e.timeIntervalSince(s) / 60), 1440 - startMin)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(ev.event.title)
                            .font(NightTheme.font(13, weight: .medium))
                            .lineLimit(dur < 45 ? 1 : 3)
                        if dur >= 45 {
                            Text("\(DateText.string(.time, s))〜\(DateText.string(.time, e))")
                                .font(NightTheme.numFont(11, weight: .regular))
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                                .minimumScaleFactor(0.5)
                        }
                    }
                    // WHY: 45〜59分は題と時刻の2行を出すので、上下 1 まで詰めないと時刻が面からはみ出す。45分より短い予定は題だけ
                    .padding(.horizontal, 10).padding(.vertical, dur >= 60 ? 5 : dur >= 45 ? 1 : 3)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .frame(height: hourH * CGFloat(dur / 60), alignment: .top)
                    .background(calendarColor(ev).opacity(0.25),
                                in: RoundedRectangle(cornerRadius: 10))
                    .offset(y: hourH * CGFloat(startMin / 60))
                    .padding(.leading, axisWidth + 10).padding(.trailing, 2)
                    .accessibilityElement(children: .combine)
                    .accessibilityAddTraits(.isButton)
                    .onTapGesture { onSelect(ev) }
                }
                // 今の時刻の線 (#51 PR3)。予定のブロックより上に描く。今日を見ている時だけ。
                // テーマ色は「鳴る/オン」専用なので色表の赤で引く
                // 開いた時刻の秒に合わせると分の境目から次の更新までラベルが1分前のままになるので、分の頭で更新する
                TimelineView(.everyMinute) { ctx in
                    let now = clock(ctx.date)
                    // 日付の判定も1分ごとにやり直す (開いたまま日付が変わったら前日の画面から線を消す)
                    if cal.isDate(date, inSameDayAs: now) {
                        let label = String(localized: "今 \(DateText.string(.timePadded, now))")
                        HStack(spacing: 0) {
                            // 時刻目盛りの文字に重なるので、面の色で下地を敷いて読めるようにする
                            Text(label)
                                .font(NightTheme.numFont(10, weight: .semibold))
                                .foregroundStyle(NightTheme.nowLine)
                                .lineLimit(1)
                                .minimumScaleFactor(0.5)
                                .frame(width: axisWidth + 4, alignment: .leading)
                                .background(NightTheme.nightBg)
                            Circle().fill(NightTheme.nowLine).frame(width: 8, height: 8)
                            Rectangle().fill(NightTheme.nowLine).frame(height: 2)
                        }
                        .frame(height: 16 * axisScale)
                        .background(alignment: .topLeading) {
                            if let hour = Self.coveredHour(nowMinute: minutesOfDay(now)) {
                                NightTheme.nightBg.frame(width: axisWidth, height: 16 * axisScale)
                                    .offset(y: hourH * CGFloat(Double(hour) - minutesOfDay(now) / 60))
                            }
                        }
                        .offset(y: hourH * CGFloat(minutesOfDay(now)) / 60 - 8 * axisScale)
                        // 線は表示だけ。重なった予定へのタップを奪わない
                        .allowsHitTesting(false)
                        .accessibilityElement(children: .ignore)
                        .accessibilityLabel(label)
                    }
                }
            }
            .frame(height: hourH * 24)
        }
        .padding(.top, 10)
        // 今日を開いた時は、今の時刻の1時間前の目盛りが上に来るところまで送る (#51 PR3)。
        // 出た直後はまだ配置が決まっていないので、次の描画で送る
        .onAppear {
            guard cal.isDateInToday(date) else { return }
            let target = Self.hourID(max(0, cal.component(.hour, from: Date()) - 1))
            // NOTE: 時刻の文字は線より上に出るので、線を画面の上の端に合わせると文字が隠れる
            DispatchQueue.main.async { pageScroll.scrollTo(target, anchor: UnitPoint(x: 0, y: 0.03)) }
        }
    }

    private func minutesOfDay(_ d: Date) -> Double {
        Double(cal.component(.hour, from: d) * 60 + cal.component(.minute, from: d))
    }
}

// MARK: - 週番号・週の始まり (#106)

/// 週番号と週の開始曜日の計算。Android と同じく曜日は ISO の番号 (1=月 … 7=日) で持つ
/// (Android の `shared/.../logic/WeekCalendar.kt` と同じ規則)。
enum WeekDisplay {
    static let defaultFirstWeekday = 7
    // 曜日は月表示のタブ「月」と同じ字になるので、AlarmsView.weekdayShort と同じ専用鍵で訳を引く
    private static let enName = [1: "MONDAY", 2: "TUESDAY", 3: "WEDNESDAY", 4: "THURSDAY", 5: "FRIDAY", 6: "SATURDAY", 7: "SUNDAY"]

    static func normalize(_ v: Int) -> Int { (1...7).contains(v) ? v : defaultFirstWeekday }

    /// 開始曜日から並べた7曜日 (ISO の番号)
    static func order(_ firstWeekday: Int) -> [Int] {
        let start = normalize(firstWeekday)
        return (0..<7).map { (start - 1 + $0) % 7 + 1 }
    }

    static func label(_ iso: Int) -> String {
        NSLocalizedString("weekday-short-\(enName[iso] ?? "MONDAY")", comment: "曜日の短い名前")
    }

    /// Foundation の weekday (1=日 … 7=土) を ISO の番号へ
    static func iso(fromCalendarWeekday w: Int) -> Int { w == 1 ? 7 : w - 1 }

    /// ISO 8601 の週番号。週の開始曜日の設定には左右されない
    static func isoWeekNumber(_ date: Date) -> Int {
        var c = Calendar(identifier: .iso8601)
        c.timeZone = Calendar.current.timeZone
        return c.component(.weekOfYear, from: date)
    }
}
