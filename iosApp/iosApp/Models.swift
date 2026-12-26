import Foundation

// Kotlin shared (Models.kt / SharedBridge.kt) の JSON と完全一致する Codable モデル群。
// フィールド名・nullability は kotlinx.serialization の出力に合わせる。

// MARK: - ドメイン (shared JSON)

/// Models.kt EventAction。予定トリガの配信方法。
enum EventAction: String, Codable, Hashable, CaseIterable {
    case alarm = "ALARM"
    case notify = "NOTIFY"
    case mute = "MUTE"
}

/// Models.kt InviteStatus。招待予定の自分の参加可否。
enum InviteStatus: String, Codable, Hashable {
    case accepted = "ACCEPTED"
    case tentative = "TENTATIVE"
    case needsAction = "NEEDS_ACTION"
    case declined = "DECLINED"
}

/// Models.kt TitleCodeSettings。
struct TitleCodeSettings: Codable, Hashable {
    var alwaysCodes: [String] = []
    var neverCodes: [String] = []
    var applyToStart: Bool = true
    var applyToReminders: Bool = true
}

/// Models.kt EventType (誕生日/不在/勤務場所/サイレントモード/タスク/予定)。
enum EventType: String, Codable, CaseIterable {
    case birthday = "BIRTHDAY", absence = "ABSENCE", workplace = "WORKPLACE", focusTime = "FOCUS_TIME", task = "TASK", event = "EVENT"
    var label: String {
        switch self {
        case .birthday: return String(localized: "誕生日")
        case .absence: return String(localized: "不在")
        case .workplace: return String(localized: "勤務場所")
        case .focusTime: return String(localized: "サイレントモード")
        case .task: return String(localized: "タスク")
        case .event: return String(localized: "予定（種類）")
        }
    }
}

/// Models.kt Availability (予定あり／予定なし)。仮 (tentative) は予定ありとして扱う。
enum Availability: String, Codable {
    case busy = "BUSY", free = "FREE", tentative = "TENTATIVE", unknown = "UNKNOWN"
}

/// Models.kt normalizeTitleForMatch と同じ。前後の空白を除き、全角英数記号と全角空白を半角にし、空白の連なりを1つにして小文字へ揃える。
/// 文字の範囲は Kotlin と同じく数字で書く (Swift の Character.isWhitespace は定義が違う: U+0085 を数え、U+001C〜001F を数えない)
func normalizeTitleForMatch(_ title: String) -> String {
    // Kotlin の Char.isWhitespace と同じ空白の集合
    func isSpace(_ v: UInt32) -> Bool {
        switch v {
        case 0x0009...0x000D, 0x001C...0x0020, 0x00A0, 0x1680, 0x2000...0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000:
            return true
        default:
            return false
        }
    }
    var scalars: [Unicode.Scalar] = []
    for sc in title.unicodeScalars {
        if sc.value == 0x3000 {
            scalars.append(Unicode.Scalar(0x20)!)
        } else if (0xFF01...0xFF5E).contains(sc.value) {
            scalars.append(Unicode.Scalar(sc.value - 0xFEE0)!)
        } else {
            scalars.append(sc)
        }
    }
    // 先頭と末尾の空白を除く
    var head = 0
    var tail = scalars.count
    while head < tail && isSpace(scalars[head].value) { head += 1 }
    while tail > head && isSpace(scalars[tail - 1].value) { tail -= 1 }
    // 空白の連なりを U+0020 の1つに畳む
    var out = String.UnicodeScalarView()
    var inSpace = false
    for sc in scalars[head..<tail] {
        if isSpace(sc.value) {
            if !inSpace { out.append(Unicode.Scalar(0x20)!) }
            inSpace = true
        } else {
            out.append(sc)
            inSpace = false
        }
    }
    return String(out).lowercased()
}

/// haystack のスカラーの並びに needle のスカラーの並びが続けて現れるか。Kotlin の String.contains と同じ比べ方
/// (Swift の contains は合成済みと分解済みを同じとみなすが、Kotlin は別とみなす)
func scalarsContain(_ haystack: String, _ needle: String) -> Bool {
    let h = Array(haystack.unicodeScalars)
    let n = Array(needle.unicodeScalars)
    if n.isEmpty { return true }
    if h.count < n.count { return false }
    for i in 0...(h.count - n.count) {
        if Array(h[i..<(i + n.count)]) == n { return true }
    }
    return false
}

/// Models.kt classifyEventType と同じ判定順・語・規則 (#306・#307)。
/// 終日は題に語を含めば分類し、時刻のある予定は題全体が語と一致した時だけ分類する
func classifyEventType(_ title: String, allDay: Bool) -> EventType {
    let t = title.lowercased()
    let whole = normalizeTitleForMatch(title)
    let wholeScalars = Array(whole.unicodeScalars)
    func hit(_ needles: [String]) -> Bool {
        if allDay {
            return needles.contains { scalarsContain(t, $0) }
        }
        return needles.contains { wholeScalars == Array($0.unicodeScalars) }
    }
    func wholeTitle(_ needles: [String]) -> Bool {
        needles.contains { wholeScalars == Array($0.unicodeScalars) }
    }
    if hit(["誕生日","バースデー","birthday"]) { return .birthday }
    if hit(["不在","休暇","休み","有休","欠勤","absence","absent","away","out of office"]) { return .absence }
    if hit(["勤務場所","出社","在宅勤務","リモートワーク","workplace","work location","office"]) || wholeTitle(["オフィス","自宅","在宅"]) { return .workplace }
    if hit(["サイレントモード","フォーカスタイム","集中タイム","focus time"]) { return .focusTime }
    if hit(["タスク","todo","to-do","task"]) { return .task }
    return .event
}

/// Models.kt googleEventTypeToEventType と同じ写像 (Google Calendar API の生値→EventType)。
func googleEventTypeToEventType(_ googleType: String?) -> EventType? {
    switch googleType {
    case "birthday": return .birthday
    case "outOfOffice": return .absence
    case "workingLocation": return .workplace
    case "task": return .task
    case "focusTime": return .focusTime
    case "default", "fromGmail": return .event
    default: return nil
    }
}

/// Models.kt resolveEventType と同じ優先順: API の正本があればそれ、なければタイトル判定。
func resolveEventType(_ ev: CalendarEventDTO) -> EventType {
    googleEventTypeToEventType(ev.googleEventType) ?? classifyEventType(ev.title, allDay: ev.allDay)
}

/// Models.kt EventTypeFilter (#79)。false のものは鳴らさない。既定値は Kotlin 側と同じ。
struct EventTypeFilter: Codable, Hashable {
    var birthday: Bool = false
    var absence: Bool = false
    var workplace: Bool = false
    var focusTime: Bool = false
    var task: Bool = true
    var event: Bool = true
    /// 「予定なし」(free) の予定を鳴らすか
    var free: Bool = true

    init() {}

    init(birthday: Bool, absence: Bool, workplace: Bool, focusTime: Bool, task: Bool, event: Bool, free: Bool) {
        self.birthday = birthday; self.absence = absence; self.workplace = workplace
        self.focusTime = focusTime; self.task = task; self.event = event; self.free = free
    }

    /// 保存済みの旧版の値に新しい項目が無くても読めるよう、項目ごとに読む。
    /// 旧版の既定 (5 種類すべてオン) のままの人は一度も触っていないとみなして新しい既定値にする。
    /// 触っていた人の選択は保つ。サイレントモードは旧版では「予定」扱いだったので「予定」と同じ値にし、
    /// 予定なしは旧版では常に鳴っていたので鳴らす
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let b = try c.decodeIfPresent(Bool.self, forKey: .birthday)
        let a = try c.decodeIfPresent(Bool.self, forKey: .absence)
        let w = try c.decodeIfPresent(Bool.self, forKey: .workplace)
        let t = try c.decodeIfPresent(Bool.self, forKey: .task)
        let e = try c.decodeIfPresent(Bool.self, forKey: .event)
        let f = try c.decodeIfPresent(Bool.self, forKey: .focusTime)
        let fr = try c.decodeIfPresent(Bool.self, forKey: .free)
        let legacy = f == nil && fr == nil
        if legacy && [b, a, w, t, e].allSatisfy({ $0 ?? true }) {
            self.init()
            return
        }
        let d = EventTypeFilter()
        self.init(
            birthday: b ?? d.birthday, absence: a ?? d.absence, workplace: w ?? d.workplace,
            focusTime: f ?? (legacy ? (e ?? true) : d.focusTime),
            task: t ?? d.task, event: e ?? d.event, free: fr ?? true
        )
    }

    func allows(_ type: EventType) -> Bool {
        switch type {
        case .birthday: return birthday
        case .absence: return absence
        case .workplace: return workplace
        case .focusTime: return focusTime
        case .task: return task
        case .event: return event
        }
    }

    /// 種類と予定あり／なしの両方で判定する (順番は 種類 → 予定あり／なし)
    func allows(_ ev: CalendarEventDTO) -> Bool {
        allows(resolveEventType(ev)) && (ev.availability != Availability.free.rawValue || free)
    }
}

/// Models.kt AlarmExpander.passesEventFilters と同じ判定。予定一覧の表示が予約と一致するよう両方で使う (#79)。
/// 順番: 予定一つへの個別指定 → 招待 → 種類 → 予定あり／なし
func passesEventFilters(_ ev: CalendarEventDTO, _ ov: EventOverrideDTO?, _ invite: InviteFilter, _ types: EventTypeFilter) -> Bool {
    if ov?.action == EventAction.mute.rawValue { return false }
    if ov?.action == EventAction.alarm.rawValue { return true }
    return invite.allows(ev.inviteStatus) && types.allows(ev)
}

/// Models.kt InviteFilter。既定は元アプリと同じ「承諾した招待のみ」(#155)。
struct InviteFilter: Codable, Hashable {
    var accepted: Bool = true
    var tentative: Bool = false
    var needsAction: Bool = false
    var declined: Bool = false

    func allows(_ status: String?) -> Bool {
        guard let raw = status, let s = InviteStatus(rawValue: raw) else { return true }
        switch s {
        case .accepted: return accepted
        case .tentative: return tentative
        case .needsAction: return needsAction
        case .declined: return declined
        }
    }
}

struct CalendarEventDTO: Codable, Identifiable, Hashable {
    var id: String
    var calendarId: String
    var title: String
    var description: String = ""
    var location: String = ""
    var startMillis: Int64
    var endMillis: Int64
    var allDay: Bool
    var timezone: String? = nil
    /// 招待ステータス (自分主催の予定は null = フィルタ対象外)
    var inviteStatus: String? = nil
    /// カレンダー側に登録されたリマインダーの分数
    var calendarReminderMinutes: [Int] = []
    /// iCalendar UID (EKCalendarItem.calendarItemExternalIdentifier)。
    /// Google Calendar API の iCalUID 照合キー。
    var iCalUID: String? = nil
    /// Google Calendar API の eventType 生値 (連携取得できた時のみ)。
    /// iOS では連絡先の誕生日カレンダーの予定に "birthday" を入れる (EKCalendar.type で確実に分かるため)
    var googleEventType: String? = nil
    /// 予定あり／なし (Availability の生値)。取れない時は nil (= 不明)
    var availability: String? = nil
    /// NOTE: 繰り返しの予定の回か。Optional でないと、この欄の無い前の版の store.json が読めず設定が全部消える。nil は shared が false と読む
    var recurring: Bool? = nil

    /// Models.kt の instanceKey と同じ規則 ("calendarId:id:startMillis")
    var instanceKey: String { "\(calendarId):\(id):\(startMillis)" }
}

/// 終日の予定の時刻の読み替え (#276)。shared の約束は「その日付の UTC 0時」、EventKit と画面は端末の現地の時刻
enum AllDay {
    private static let dayMillis: Int64 = 86_400_000

    private static func gregorian(_ zone: TimeZone) -> Calendar {
        // WHY: 端末の暦が和暦だと、年が元号の年になる
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = zone
        return calendar
    }

    /// millis を from で読んだ年月日の、to での 0:00
    private static func midnight(_ millis: Int64, from: TimeZone, to: TimeZone) -> Int64 {
        let day = gregorian(from).dateComponents([.year, .month, .day], from: Date(timeIntervalSince1970: TimeInterval(millis) / 1000))
        guard let date = gregorian(to).date(from: day) else { return millis }
        return Int64(date.timeIntervalSince1970 * 1000)
    }

    /// EventKit の開始を約束の形にする。もう UTC の0時ちょうどなら変えない
    static func contractStart(fromEventKit millis: Int64, zone: TimeZone) -> Int64 {
        millis % dayMillis == 0 ? millis : midnight(millis, from: zone, to: .gmt)
    }

    /// EventKit の終わりを、最後の日の次の日の UTC 0時にする。「最後の日の 23:59:59」と「次の日の0時」のどちらでも同じ結果になる
    static func contractEnd(fromEventKit millis: Int64, contractStart: Int64, zone: TimeZone) -> Int64 {
        var end = millis
        if millis % dayMillis != 0 {
            end = midnight(millis, from: zone, to: .gmt)
            if localMidnight(ofContract: end, zone: zone) != millis { end += dayMillis }
        }
        return max(end, contractStart + dayMillis)
    }

    /// 約束の形の時刻を、同じ年月日の端末の現地0時にする
    static func localMidnight(ofContract millis: Int64, zone: TimeZone) -> Int64 {
        midnight(millis, from: .gmt, to: zone)
    }
}

extension CalendarEventDTO {
    /// 画面で日付に分ける時の開始。終日は現地0時
    var displayStartMillis: Int64 { allDay ? AllDay.localMidnight(ofContract: startMillis, zone: .current) : startMillis }
    /// 画面で使う終わり。終日は最後の日の次の日の現地0時
    var displayEndMillis: Int64 { allDay ? AllDay.localMidnight(ofContract: endMillis, zone: .current) : endMillis }

    /// 開始が現地0時だった頃 (#276 より前) の instanceKey。今のキーと同じになる時は nil
    func legacyInstanceKey(zone: TimeZone = .current) -> String? {
        guard allDay else { return nil }
        var old = self
        old.startMillis = AllDay.localMidnight(ofContract: startMillis, zone: zone)
        return old.instanceKey == instanceKey ? nil : old.instanceKey
    }
}

struct AlarmRuleDTO: Codable, Hashable {
    var enabled: Bool = true
    var minutesBefore: Int = 0
    /// 終日イベントを鳴らす現地時刻 (0時からの分数)。負数 = 鳴らさない
    var allDayMinutes: Int = 540
    var extraOffsets: [Int] = []
    var startAction: String = EventAction.alarm.rawValue
    var reminderAction: String = EventAction.alarm.rawValue
}

struct EventOverrideDTO: Codable, Hashable {
    /// "ALARM"/"NOTIFY"/"MUTE"。null = 既定に従う
    var action: String? = nil
    var minutesBefore: Int? = nil
    var extraOffsets: [Int]? = nil

    var muted: Bool { action == EventAction.mute.rawValue }

    /// 旧形式 {muted: Bool} の store.json からの移行 (muted=true → "MUTE")
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        if let a = try c.decodeIfPresent(String.self, forKey: .action) {
            action = a
        } else if try c.decodeIfPresent(Bool.self, forKey: .muted) == true {
            action = EventAction.mute.rawValue
        } else {
            action = nil
        }
        minutesBefore = try c.decodeIfPresent(Int.self, forKey: .minutesBefore)
        extraOffsets = try c.decodeIfPresent([Int].self, forKey: .extraOffsets)
    }
    init(action: String? = nil, minutesBefore: Int? = nil, extraOffsets: [Int]? = nil) {
        self.action = action
        self.minutesBefore = minutesBefore
        self.extraOffsets = extraOffsets
    }

    private enum CodingKeys: String, CodingKey {
        case action, minutesBefore, extraOffsets
        // 旧キー。書き出し時には含めない
        case muted
    }

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encodeIfPresent(action, forKey: .action)
        try c.encodeIfPresent(minutesBefore, forKey: .minutesBefore)
        try c.encodeIfPresent(extraOffsets, forKey: .extraOffsets)
    }
}

/// タイマープリセット (元アプリの定型タイマー)。
struct TimerPresetDTO: Codable, Hashable {
    var label: String
    /// 秒保持 (元アプリの 90秒休憩を潰さないため)。
    /// 永続化 JSON の旧 "minutes" 値はデコード時に×60で移行する
    var seconds: Int
    var minutes: Int { seconds / 60 }

    enum CodingKeys: String, CodingKey { case label, seconds, minutes }
    init(label: String, seconds: Int) {
        self.label = label
        self.seconds = seconds
    }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        label = try c.decode(String.self, forKey: .label)
        // 新形式は "seconds"、旧形式の "minutes" は×60で吸収
        if let s = try c.decodeIfPresent(Int.self, forKey: .seconds) {
            seconds = s
        } else {
            seconds = (try c.decodeIfPresent(Int.self, forKey: .minutes) ?? 0) * 60
        }
    }
    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(label, forKey: .label)
        try c.encode(seconds, forKey: .seconds)
    }
    /// "90秒" or "5分" の表示用
    var durationLabel: String {
        seconds % 60 == 0 ? "\(seconds / 60)分" : "\(seconds)秒"
    }
}

/// デフォルトの定型タイマー (Android DEFAULT_TIMER_PRESETS と同一)。
enum TimerPresets {
    static let defaults: [TimerPresetDTO] = [
        .init(label: "ゆで卵", seconds: 300),
        .init(label: "パスタ", seconds: 540),
        .init(label: "紅茶", seconds: 240),
        .init(label: "ピザ", seconds: 720),
        .init(label: "仮眠", seconds: 1200),
        .init(label: "集中", seconds: 1500),
        // 元アプリの 90秒休憩 (分保持では潰れるので秒保持必須)
        .init(label: "筋トレ休憩", seconds: 90),
    ]
}

struct StandaloneAlarmDTO: Codable, Identifiable, Hashable {
    var id: Int64 = 0
    var enabled: Bool = true
    var hour: Int
    var minute: Int
    /// kotlinx DayOfWeek 名: "SUNDAY".."SATURDAY"
    var daysOfWeek: Set<String> = []
    var label: String = ""
    var soundUri: String? = nil
    var snoozeMinutes: Int = 10
    /// "YYYY-MM-DD"
    var exceptions: Set<String> = []
    /// 「ロック解除までミュート」(Android 側のみ意味を持つフラグ)
    var muteUntilUnlock: Bool = false
    /// 繰返しモード (RepeatMode.name)。nil=旧形式 (daysOfWeek 空→ONCE, 非空→WEEKLY)
    var repeatMode: String? = nil
    /// INTERVAL_* の間隔
    var repeatInterval: Int = 1
    /// MONTHLY/INTERVAL_* の起点日 (UTC 0時 epoch millis)
    var repeatAnchorMillis: Int64? = nil

    /// 旧データを含む実効モード
    var effectiveRepeatMode: String { repeatMode ?? (daysOfWeek.isEmpty ? "ONCE" : "WEEKLY") }
}

struct AlarmInstanceDTO: Codable, Identifiable, Hashable {
    var id: String
    var triggerAtMillis: Int64
    var title: String
    var kind: String // "EVENT" | "STANDALONE" | "TIMER"
    var eventId: String? = nil
    var standaloneAlarmId: Int64? = nil
    var snoozeMinutes: Int = 10
    var soundUri: String? = nil
    var minutesBefore: Int = 0
    var eventStartMillis: Int64? = nil
    var snoozeSeq: Int = 0
    /// 配信方法 (ALARM=鳴動 / NOTIFY=通知のみ)
    var delivery: String = EventAction.alarm.rawValue
    /// STANDALONE の「ロック解除までミュート」コピー (Android 専用)
    var muteUntilUnlock: Bool = false
}

/// 止めた後の確認を待っている鳴動の鎖 (#483)。Android の StopConfirmStore.Entry と同じ中身
struct StopConfirmDTO: Codable, Hashable {
    /// これまでに鳴り直した回数
    var rerings: Int
    /// 予約した鳴り直し (スヌーズの子) の id
    var childId: String
    var eventStartMillis: Int64
    var reringAtMillis: Int64
    var title: String
}

// MARK: - SharedBridge ペイロード

struct ExpandRequest: Codable {
    var events: [CalendarEventDTO] = []
    var standalone: [StandaloneAlarmDTO] = []
    var calendarRules: [String: AlarmRuleDTO] = [:]
    var overrides: [String: EventOverrideDTO] = [:]
    var disabledCalendarIds: Set<String> = []
    var nowMillis: Int64
    var horizonMillis: Int64
    var zoneId: String
    var defaultMinutesBefore: Int = 0
    var defaultSnoozeMinutes: Int = 10
    var standaloneDays: Int = 14
    var defaultStartAction: String = EventAction.alarm.rawValue
    var defaultReminderAction: String = EventAction.alarm.rawValue
    var titleCodes: TitleCodeSettings = TitleCodeSettings()
    var inviteFilter: InviteFilter = InviteFilter()
    var eventTypeFilter: EventTypeFilter = EventTypeFilter()
    var importEventReminders: Bool = true
    /// 全アラームの一括ミュート (NOTIFY・タイマーには効かない)
    var muteAll: Bool = false
    /// 全イベント共通の追加リマインダー (分リスト, #143)
    var commonExtraOffsets: [Int] = []
    /// 「カレンダーの通知どおり」(#482)。shared の ExpandRequest.followCalendarReminders
    var followCalendarReminders: Bool = false
    /// 通知どおりでも選んだ何分前で鳴らすカレンダー (#482)。shared の ExpandRequest.appOffsetCalendarIds
    var appOffsetCalendarIds: Set<String> = []
}

struct ExpandResult: Codable {
    var instances: [AlarmInstanceDTO]
}

/// 予定が鳴る時刻1つと出どころ (#482)。shared `SharedBridge.RingTime`
struct RingTimeDTO: Codable, Hashable {
    var triggerAtMillis: Int64
    var minutesBefore: Int
    /// shared `AlarmExpander.RingSource` の名前 (APP_OFFSET / EXTRA_REMINDER / CALENDAR_REMINDER / START_WITHOUT_CALENDAR_REMINDER)
    var source: String
}

struct RingTimesResult: Codable {
    /// 予定の instanceKey → 鳴る時刻 (時刻順)。鳴らない予定は入っていない
    var byInstanceKey: [String: [RingTimeDTO]]
}

/// 予定一覧の「鳴る: 9:55（カレンダーの通知）・10:00（開始時（通知なし））」(#482)。
/// Android の `RingTimesLine` と同じ並び・同じ言葉。時刻が無ければ nil (行を出さない)
func ringTimesText(_ times: [RingTimeDTO], timeZone: TimeZone = .current) -> String? {
    guard !times.isEmpty else { return nil }
    let items = times.map { t -> String in
        let clock = DateText.string(.time, millis: t.triggerAtMillis, timeZone: timeZone)
        let source: String
        switch t.source {
        case "APP_OFFSET": source = String(localized: "アプリの設定")
        case "EXTRA_REMINDER": source = String(localized: "追加の通知")
        case "CALENDAR_REMINDER": source = String(localized: "カレンダーの通知")
        case "START_WITHOUT_CALENDAR_REMINDER": source = String(localized: "開始時（通知なし）")
        default: return clock
        }
        return String(localized: "\(clock)（\(source)）")
    }
    return String(localized: "鳴る: \(items.joined(separator: String(localized: "・")))")
}

struct PlanRequest: Codable {
    var desired: [AlarmInstanceDTO]
    var scheduled: [String: Int64] = [:]
    var nowMillis: Int64
}

struct PlanResult: Codable {
    var toSchedule: [AlarmInstanceDTO]
    var toCancel: [String]
    var toFireNow: [AlarmInstanceDTO]
}

struct CarryRequest: Codable {
    var overrides: [String: EventOverrideDTO]
    var events: [CalendarEventDTO]
    var nowMillis: Int64
    var keepPastMillis: Int64
    var fromMillis: Int64
    var untilMillis: Int64
    var recurringSeries: Set<String> = []
}

struct CarryResult: Codable {
    var overrides: [String: EventOverrideDTO]
    var moved: [String: String]
    var dropped: Set<String>
    var originAdded: Set<String> = []
}

// MARK: - アプリ内永続化モデル

/// アカウント (EventKit のソース。Gmail・iCloud など) 単位の設定 (局長決定6, #74)。
/// Android の `AccountSetting` と同じ意味。キーは `CalendarSource.accountName`
struct AccountSettingDTO: Codable, Hashable {
    /// このアプリで使うか。OFF なら配下の予定を一覧にも出さない (端末からは消さない)
    var use: Bool = true
    /// このアカウントの予定で鳴らすか
    var ring: Bool = true
    /// 配下カレンダーの既定の「何分前」。nil ならアプリ全体の既定
    var minutesBefore: Int? = nil
}

struct CalendarSource: Codable, Identifiable, Hashable {
    var id: String
    var name: String
    /// 表示用のアカウント名 (EventKit のソースの表示名)
    var accountName: String
    var color: Int
    var isPrimary: Bool = false
    /// アカウント設定のキー (EventKit のソース識別子)。表示名は重なり得るので、こちらで区別する (#74)
    var accountId: String = ""

    /// アカウント設定とまとめ表示に使うキー。旧データ (識別子なし) は表示名で代用する
    var accountKey: String { accountId.isEmpty ? accountName : accountId }

    init(id: String, name: String, accountName: String, color: Int, isPrimary: Bool = false, accountId: String = "") {
        self.id = id; self.name = name; self.accountName = accountName
        self.color = color; self.isPrimary = isPrimary; self.accountId = accountId
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        name = try c.decode(String.self, forKey: .name)
        accountName = try c.decode(String.self, forKey: .accountName)
        color = try c.decode(Int.self, forKey: .color)
        isPrimary = try c.decodeIfPresent(Bool.self, forKey: .isPrimary) ?? false
        accountId = try c.decodeIfPresent(String.self, forKey: .accountId) ?? ""
    }
}

/// 予定一覧に並べる表示用イベント (Kotlin 側は expand 済み occurrence を期待するので
/// EventKit 側も events(matching:) が返す個別回をそのまま DTO 化する)
struct DisplayEvent: Identifiable, Hashable {
    var id: String { event.instanceKey }
    var event: CalendarEventDTO
    var calendarName: String
    var calendarColor: Int
    var muted: Bool
    var effectiveMinutes: Int
    /// カレンダーを鳴らさない設定にしている (予定ごとの指定より強い)
    var calendarOff: Bool = false
    /// アカウントを鳴らさない設定にしている (#74。展開が予定ごとの指定より先に外す)
    var accountOff: Bool = false
    /// 終日の予定で、カレンダーが終日を鳴らさない設定 (予定ごとの指定より強い)
    var allDayOff: Bool = false
    /// 設定の「アラームをすべてミュート」中 (展開がアラームを全部外すので、鳴らない行はスイッチで入れても鳴らない)
    var muteAll: Bool = false
    /// 始まる前で、通知の動作で届く (通知の許可が要る)
    var notifies: Bool = false
    /// 予定ごとの指定を外すと何も鳴らない (カレンダーの既定が鳴らさない・絞り込みで外れる等)。
    /// 行のスイッチを ON にする時、これが true の時だけ「アラーム」を書く (通知だけの予定を格上げしないため)
    var defaultSilenced: Bool = false
    /// 行のスイッチを ON にして戻る動作が、すべてミュートで外れて鳴らない (通知だけの既定は数えない)
    var restoreSilenced: Bool = false
    /// この予定が鳴る時刻と出どころ (#482)。予約の展開と同じ規則で shared が並べる。鳴らない予定は空
    var ringTimes: [RingTimeDTO] = []
    /// 鳴らない理由 (#315)。鳴る行は nil で、muted と必ず一致する
    var silenceReason: SilenceReason? = nil

    /// 行のスイッチを押せなくする (Android の `AgendaItem.switchLocked` と同じ規則)。
    /// ON で戻る先が鳴らない時だけ押せなくする。ON で通知に戻る行は、今 OFF でも入れられるように残す
    var switchLocked: Bool { calendarOff || accountOff || allDayOff || (muteAll && restoreSilenced) }
}

/// NOTE: 開いている予定が一覧から無くなったか。0件は「読めなかった」と区別できないので、無くなったとは決めない
func openedEventIsGone(_ instanceKey: String, from lastEvents: [CalendarEventDTO]) -> Bool {
    !lastEvents.isEmpty && !lastEvents.contains { $0.instanceKey == instanceKey }
}

enum InstanceState: String, Codable {
    case pending = "PENDING"
    case fired = "FIRED"
    case dismissed = "DISMISSED"
    case snoozed = "SNOOZED"
    case missed = "MISSED"
    case cancelled = "CANCELLED"
}

struct ScheduledRecord: Codable, Hashable {
    var instance: AlarmInstanceDTO
    var state: InstanceState
    /// 予約の実体の id。AlarmKit は UUID、通知 (iOS 26 未満) はリクエスト id。
    /// 予約に失敗したまま残した行 (スヌーズの再試行待ち) は nil
    var alarmKitId: String? = nil
    /// OS の予約に渡した取り込み音のファイル名 (#101)。nil = iPhone の既定音。
    /// どの予約がまだその音で鳴るかを知る手掛かりで、使われていない音だけを消すのに使う
    var soundFile: String? = nil
    /// この予約 id を OS に入れた時刻 (ms)。書き込みは `Store.putScheduled` が、予約 id の変わり目と `reserved: true` (OS へ予約を入れ直した直後) で押す。
    /// 再起動で予約が消えたのか鳴って止められたのかを分けるのに使う (#118)。nil = 旧版の行で不明
    var reservedAtMillis: Int64? = nil
    /// この予約が OS にあるのを最後に確かめた時の、端末の起動時刻 (ms, #136)。
    /// nil = 旧版の行か、起動時刻を読めなかった行。その行は reservedAtMillis で決める
    var reservedBootMillis: Int64? = nil
    /// 通知のみに変えて通知は入れたが、取り消したアラームがまだ OS にある。
    /// WHY: 後から消えた時に、OS が予約を失ったのでも、利用者が止めたのでもないと分かるように残す (#222)
    var cancelRequested: Bool? = nil
}

// MARK: - JSON エンコード規約

enum Bridge {
    private static func makeEncoder() -> JSONEncoder {
        let e = JSONEncoder()
        return e
    }
    private static func makeDecoder() -> JSONDecoder {
        return JSONDecoder()
    }
    static func encode<T: Encodable>(_ v: T) -> String? {
        guard let data = try? makeEncoder().encode(v) else { return nil }
        return String(data: data, encoding: .utf8)
    }
    static func decode<T: Decodable>(_ type: T.Type, _ json: String?) -> T? {
        guard let json, let data = json.data(using: .utf8) else { return nil }
        return try? makeDecoder().decode(T.self, from: data)
    }
}

// MARK: - 後方互換デコード
// extension 内の init(from:) なので memberwise init は残る。
// 旧 store.json には新キーが無いため decodeIfPresent に倒す。

extension StandaloneAlarmDTO {
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decodeIfPresent(Int64.self, forKey: .id) ?? 0
        enabled = try c.decodeIfPresent(Bool.self, forKey: .enabled) ?? true
        hour = try c.decode(Int.self, forKey: .hour)
        minute = try c.decode(Int.self, forKey: .minute)
        daysOfWeek = try c.decodeIfPresent(Set<String>.self, forKey: .daysOfWeek) ?? []
        label = try c.decodeIfPresent(String.self, forKey: .label) ?? ""
        soundUri = try c.decodeIfPresent(String.self, forKey: .soundUri)
        snoozeMinutes = try c.decodeIfPresent(Int.self, forKey: .snoozeMinutes) ?? 10
        exceptions = try c.decodeIfPresent(Set<String>.self, forKey: .exceptions) ?? []
        muteUntilUnlock = try c.decodeIfPresent(Bool.self, forKey: .muteUntilUnlock) ?? false
        repeatMode = try c.decodeIfPresent(String.self, forKey: .repeatMode)
        repeatInterval = try c.decodeIfPresent(Int.self, forKey: .repeatInterval) ?? 1
        repeatAnchorMillis = try c.decodeIfPresent(Int64.self, forKey: .repeatAnchorMillis)
    }
}

extension AlarmInstanceDTO {
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        triggerAtMillis = try c.decode(Int64.self, forKey: .triggerAtMillis)
        title = try c.decode(String.self, forKey: .title)
        kind = try c.decode(String.self, forKey: .kind)
        eventId = try c.decodeIfPresent(String.self, forKey: .eventId)
        standaloneAlarmId = try c.decodeIfPresent(Int64.self, forKey: .standaloneAlarmId)
        snoozeMinutes = try c.decodeIfPresent(Int.self, forKey: .snoozeMinutes) ?? 10
        soundUri = try c.decodeIfPresent(String.self, forKey: .soundUri)
        minutesBefore = try c.decodeIfPresent(Int.self, forKey: .minutesBefore) ?? 0
        eventStartMillis = try c.decodeIfPresent(Int64.self, forKey: .eventStartMillis)
        snoozeSeq = try c.decodeIfPresent(Int.self, forKey: .snoozeSeq) ?? 0
        delivery = try c.decodeIfPresent(String.self, forKey: .delivery) ?? EventAction.alarm.rawValue
        muteUntilUnlock = try c.decodeIfPresent(Bool.self, forKey: .muteUntilUnlock) ?? false
    }
}

/// 通知で届く時刻がこれから先にあるか。終日は shared `AlarmExpander.expandEvents` と同じく、
/// 予定日 (UTC の日付) のローカル allDayMinutes に倒してから引く。生の startMillis だと、
/// 0時を過ぎた当日の終日通知 (まだ9時前) を「もう過ぎた」と見てしまい、許可の警告が消える
func notificationDeliveryAhead(_ ev: CalendarEventDTO, _ rule: AlarmRuleDTO, _ ov: EventOverrideDTO?,
                               actions: (start: String, reminder: String?), importReminders: Bool,
                               muteAll: Bool = false, nowMillis: Int64, follow: Bool = false) -> Bool {
    let notify = EventAction.notify.rawValue
    var startMillis = ev.startMillis
    // 終日の予定側通知の基点 (#382)。Google は終日の通知を「その日の現地 0 時の何分前」で持つ
    var dayStartMillis = ev.startMillis
    if ev.allDay {
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = TimeZone(identifier: "UTC") ?? utc.timeZone
        let day = utc.dateComponents([.year, .month, .day], from: Date(timeIntervalSince1970: TimeInterval(ev.startMillis) / 1000))
        // 端末の暦が和暦などでも、取り出した西暦の年月日をそのまま端末のタイムゾーンの日時にする (shared は西暦で組む)
        var gregorian = Calendar(identifier: .gregorian)
        gregorian.timeZone = TimeZone.current
        var dayStart = DateComponents()
        dayStart.year = day.year; dayStart.month = day.month; dayStart.day = day.day
        dayStart.hour = 0; dayStart.minute = 0
        if let d = gregorian.date(from: dayStart) {
            dayStartMillis = Int64(d.timeIntervalSince1970 * 1000)
        }
        var local = DateComponents()
        local.year = day.year; local.month = day.month; local.day = day.day
        local.hour = rule.allDayMinutes / 60; local.minute = rule.allDayMinutes % 60
        if let d = gregorian.date(from: local) {
            startMillis = Int64(d.timeIntervalSince1970 * 1000)
        }
    }
    // 通知どおりの開始の鳴動は、カレンダーの通知が無い予定の開始時刻 (0 分前) だけ (shared `planRings`, #482)
    let startMinutes = follow ? 0 : (ov?.minutesBefore ?? rule.minutesBefore)
    let startTrigger = startMillis - Int64(startMinutes) * 60_000
    if actions.start == notify && startTrigger > nowMillis { return true }
    guard actions.reminder == notify else { return false }
    // shared `AlarmExpander` は開始の予約を先に作り、同じ時刻のリマインダーは重複として作らない。
    // 開始がミュートの時は何も作らないので、その時刻のリマインダーは残る
    // すべてミュート中のアラームの開始も、展開は時刻を記録する前に外すので、その時刻のリマインダーは残る
    let startTriggerTaken = actions.start != EventAction.mute.rawValue
        && !(muteAll && actions.start == EventAction.alarm.rawValue)
    // アプリ側の追加リマインダーは鳴動時刻 (allDayMinutes) 基点。
    // 取り込んだ予定側通知で 0 分より大きいものは現地 0 時基点 (#382)。0 分は鳴動時刻にまとまる
    let appOffsets = (ov?.extraOffsets ?? rule.extraOffsets).map { (startMillis, $0) }
    let imported = (importReminders || follow)
        // EventKit は relativeOffset の開始前だけを正の分数にするので負値は来ない。
        // Android の MINUTES_DEFAULT (-1) は展開側で既定分数に解決する (ここでは来ない)
        ? ev.calendarReminderMinutes.filter { $0 >= 0 }
            .map { (ev.allDay && $0 > 0 ? dayStartMillis : startMillis, $0) }
        : [(Int64, Int)]()
    // 開始との重複は分数ではなく鳴動時刻で見る (shared の seenTriggers と同じ)
    return (appOffsets + imported).contains { (anchor, m) in
        let trigger = anchor - Int64(m) * 60_000
        return trigger > nowMillis && !(startTriggerTaken && trigger == startTrigger)
    }
}

/// 全イベント共通の追加リマインダーをカレンダーの既定に併合したルール (#143)。
/// shared `AlarmExpander.effectiveExtraOffsets` と同じく、予定ごとの extraOffsets 指定があればそちらが全体を置き換える
/// (下の各判定は `ov?.extraOffsets ?? rule.extraOffsets` で読むので、このルールを渡せば同じ規則になる)。
/// 一覧の鳴る／鳴らない表示用。保存するルールには使わない
func withCommonReminders(_ rule: AlarmRuleDTO, _ common: [Int]) -> AlarmRuleDTO {
    guard !common.isEmpty else { return rule }
    var seen = Set<Int>()
    var r = rule
    r.extraOffsets = (rule.extraOffsets + common).filter { seen.insert($0).inserted }
    return r
}

/// 予定が実際に使う動作。優先順は shared `AlarmExpander.resolveActions` と同じ:
/// 予定の個別指定 > never コード > always コード > カレンダーの既定。
/// 展開と同じく、リマインダーの動作はリマインダー側の時刻 (追加の何分前・取り込んだカレンダーの通知) がある時だけ使う (無ければ nil)
/// `follow` は「カレンダーの通知どおり」でこの予定を鳴らすか (#482, shared `AlarmExpander.followsCalendarReminders`)。
/// その時はアプリの何分前の鳴動が無く、開始時刻はカレンダーの通知が無い予定でだけ鳴る (shared `planRings`)。
/// カレンダーの通知がある予定は開始の鳴動を作らないので、開始の動作は「鳴らない」として返す
func resolvedRingActions(_ ev: CalendarEventDTO, _ rule: AlarmRuleDTO, _ ov: EventOverrideDTO?, _ codes: TitleCodeSettings,
                         importReminders: Bool, follow: Bool = false) -> (start: String, reminder: String?) {
    func matches(_ list: [String]) -> Bool {
        list.contains { !$0.trimmingCharacters(in: .whitespaces).isEmpty && ev.title.localizedCaseInsensitiveContains($0) }
    }
    func resolve(_ apply: Bool, _ fallback: String) -> String {
        if let a = ov?.action { return a }
        if apply && matches(codes.neverCodes) { return EventAction.mute.rawValue }
        if apply && matches(codes.alwaysCodes) { return EventAction.alarm.rawValue }
        return fallback
    }
    // 通知どおりは取り込みの設定に関わらずカレンダーの通知を使う (shared `planRings`)
    let hasCalendarReminders = ev.calendarReminderMinutes.contains { $0 >= 0 }
    let hasReminderTriggers = !(ov?.extraOffsets ?? rule.extraOffsets).isEmpty
        || ((importReminders || follow) && hasCalendarReminders)
    let start = follow && hasCalendarReminders ? EventAction.mute.rawValue : resolve(codes.applyToStart, rule.startAction)
    return (start,
            hasReminderTriggers ? resolve(codes.applyToReminders, rule.reminderAction) : nil)
}

/// 何も鳴らないか (`resolvedRingActions` の結果で決める)。
/// すべてミュート中のアラームも鳴らない側に数える (展開の emit と同じく通知は残る)
func resolvedActionsMuted(_ ev: CalendarEventDTO, _ rule: AlarmRuleDTO, _ ov: EventOverrideDTO?, _ codes: TitleCodeSettings,
                          importReminders: Bool, muteAll: Bool = false, follow: Bool = false) -> Bool {
    let actions = resolvedRingActions(ev, rule, ov, codes, importReminders: importReminders, follow: follow)
    func silenced(_ action: String) -> Bool {
        action == EventAction.mute.rawValue || (muteAll && action == EventAction.alarm.rawValue)
    }
    return silenced(actions.start) && (actions.reminder.map(silenced) ?? true)
}

/// 予定一覧の鳴らない行の理由 (#315)。名前と強さの順は shared の SilenceReason と同じ
enum SilenceReason: String, CaseIterable, Hashable {
    case calendarOff = "CALENDAR_OFF"
    case accountOff = "ACCOUNT_OFF"
    case allDayOff = "ALL_DAY_OFF"
    case eventOff = "EVENT_OFF"
    case invite = "INVITE"
    case eventType = "EVENT_TYPE"
    case freeTime = "FREE_TIME"
    case titleCode = "TITLE_CODE"
    case calendarActionOff = "CALENDAR_ACTION_OFF"
    case muteAll = "MUTE_ALL"

    /// 行の下の段に出す文。nil の種類は行に出さない
    var line: String? {
        switch self {
        case .calendarOff: return String(localized: "カレンダーが鳴らさない設定")
        case .accountOff: return String(localized: "アカウントが鳴らさない設定")
        case .allDayOff: return String(localized: "終日の予定は鳴らさない設定")
        case .eventOff: return String(localized: "この予定は鳴らさない")
        case .invite: return String(localized: "招待の返事で対象外")
        case .eventType: return String(localized: "予定の種類で対象外")
        case .freeTime: return String(localized: "「予定なし」の予定は対象外")
        case .titleCode: return String(localized: "タイトルコードで鳴らさない")
        case .calendarActionOff: return String(localized: "カレンダーの鳴らし方が「鳴らさない」")
        // WHY: 画面の上の帯が同じ事を知らせる (#315 の持ち主の決定。Android の silenceReasonLine と同じ)
        case .muteAll: return nil
        }
    }
}

/// shared `AlarmExpander.silenceReason` と同じ手順。鳴るなら nil
func silenceReason(_ ev: CalendarEventDTO, _ rule: AlarmRuleDTO, _ ov: EventOverrideDTO?, _ codes: TitleCodeSettings,
                   invite: InviteFilter, types: EventTypeFilter, importReminders: Bool, muteAll: Bool,
                   accountOff: Bool, follow: Bool = false) -> SilenceReason? {
    if !rule.enabled { return .calendarOff }
    if accountOff { return .accountOff }
    if ev.allDay && rule.allDayMinutes < 0 { return .allDayOff }
    if ov?.action == EventAction.mute.rawValue { return .eventOff }
    if !passesEventFilters(ev, ov, invite, types) {
        if !invite.allows(ev.inviteStatus) { return .invite }
        var free = types
        free.free = true
        return free.allows(ev) ? .freeTime : .eventType
    }
    func silent(_ codes: TitleCodeSettings, muteAll: Bool) -> Bool {
        resolvedActionsMuted(ev, rule, ov, codes, importReminders: importReminders, muteAll: muteAll, follow: follow)
    }
    if !silent(codes, muteAll: muteAll) { return nil }
    if !silent(codes, muteAll: false) { return .muteAll }
    // NOTE: 「鳴らす」の言葉は残す。消すと、鳴る側に上げた予定がカレンダーの既定へ戻り、理由を取り違える
    var withoutNever = codes
    withoutNever.neverCodes = []
    return silent(withoutNever, muteAll: false) ? .calendarActionOff : .titleCode
}

/// 予定ごとの指定を外した時に、何も鳴らないか (shared `AlarmExpander.silencedWithoutOverride` と同じ)。
/// 行のスイッチを ON にする時の分かれ目: 鳴る側に戻るなら指定を外してカレンダーの既定の動作 (通知だけ等) を使い、
/// 鳴らない時だけ「アラーム」を書く。常に ALARM を書くと、通知だけの予定が全画面のアラームに格上げされる。
/// muteAll が true なら、すべてミュートで外れるアラームも鳴らない側に数える (スイッチを押せるかの判定用)。
/// 何分前などの個別指定は ON でも残すので、リマインダー側の時刻の有無には指定の分まで数える
func silencedWithoutOverride(_ ev: CalendarEventDTO, _ rule: AlarmRuleDTO, _ ov: EventOverrideDTO?, _ codes: TitleCodeSettings,
                             invite: InviteFilter, types: EventTypeFilter, importReminders: Bool, muteAll: Bool = false,
                             follow: Bool = false) -> Bool {
    if !passesEventFilters(ev, nil, invite, types) { return true }
    // 何分前の指定は残すので、通知どおりかどうかは指定を外す前と同じ
    let rest = EventOverrideDTO(action: nil, minutesBefore: ov?.minutesBefore, extraOffsets: ov?.extraOffsets)
    return resolvedActionsMuted(ev, rule, rest, codes, importReminders: importReminders, muteAll: muteAll, follow: follow)
}

/// 行のスイッチを押した後の、その予定の個別指定。OFF は「鳴らさない」を書く。
/// ON は、指定を外すとそのまま鳴る予定なら「アクション」の指定を外し (カレンダーの既定の通知はそのまま)、
/// 鳴らない予定だけ「アラーム」を書く。何分前などの指定はどちらでも残す。指定が空になれば nil (指定ごと消す)
func overrideAfterRingSwitch(_ ov: EventOverrideDTO?, on: Bool, defaultSilenced: Bool) -> EventOverrideDTO? {
    if !on { return EventOverrideDTO(action: EventAction.mute.rawValue, minutesBefore: ov?.minutesBefore, extraOffsets: ov?.extraOffsets) }
    if defaultSilenced { return EventOverrideDTO(action: EventAction.alarm.rawValue, minutesBefore: ov?.minutesBefore, extraOffsets: ov?.extraOffsets) }
    guard var kept = ov else { return nil }
    kept.action = nil
    return kept.minutesBefore == nil && kept.extraOffsets == nil ? nil : kept
}
