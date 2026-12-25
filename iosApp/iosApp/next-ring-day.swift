import Foundation

/// 次に鳴る時刻が今日・明日・その先のどれかを決める (#281)。判定と文言は Android と同じ (正本は shared の `NextRingDay`)
enum NextRingDay {
    enum Kind: Equatable { case today, tomorrow, later }

    struct Label: Equatable {
        let kind: Kind
        let month: Int
        let day: Int
        /// "SUNDAY"〜"SATURDAY" (`AlarmsView.weekdayShort` に渡す鍵)
        let weekday: String
        let hour: Int
        let minute: Int

        var clock: String { DateText.clock(minuteOfDay: hour * 60 + minute, .timePadded) }
    }

    private static let weekdays = ["SUNDAY", "MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY"]

    /// NOTE: 端末の暦が和暦やイスラム暦でも、月日は Android と同じ西暦で出す。時間帯は端末のまま
    static func of(triggerAtMillis: Int64, nowMillis: Int64, calendar: Calendar = Calendar(identifier: .gregorian)) -> Label {
        let trigger = Date(timeIntervalSince1970: TimeInterval(triggerAtMillis) / 1000)
        let now = Date(timeIntervalSince1970: TimeInterval(nowMillis) / 1000)
        let today = calendar.startOfDay(for: now)
        let tomorrow = calendar.date(byAdding: .day, value: 1, to: today).map { calendar.startOfDay(for: $0) }
        let triggerDay = calendar.startOfDay(for: trigger)
        // NOTE: 0時をまたいだ猶予の中の行は昨日の日付だが、これから鳴るので今日に数える
        let kind: Kind = triggerDay <= today ? .today : triggerDay == tomorrow ? .tomorrow : .later
        let c = calendar.dateComponents([.month, .day, .weekday, .hour, .minute], from: trigger)
        return Label(kind: kind, month: c.month ?? 1, day: c.day ?? 1, weekday: weekdays[(c.weekday ?? 1) - 1],
                     hour: c.hour ?? 0, minute: c.minute ?? 0)
    }

    /// 一覧の行の「次」
    static func rowText(_ label: Label) -> String {
        switch label.kind {
        case .today: return String(localized: "次 今日 \(label.clock)")
        case .tomorrow: return String(localized: "次 明日 \(label.clock)")
        case .later:
            return String(localized: "次 \(label.month)/\(label.day)(\(AlarmsView.weekdayShort(label.weekday))) \(label.clock)")
        }
    }
}

/// アラームを保存した直後に知らせる中身 (#281)
enum AlarmSavedNotice: Equatable {
    case rings(NextRingDay.Label), off, allMuted, notBooked, noUpcoming

    /// 鳴らない理由が重なる時は、利用者がこの画面で決めたスイッチを先に知らせる
    static func of(enabled: Bool, muteAll: Bool, nextTriggerAtMillis: Int64?, hasOccurrence: Bool,
                   nowMillis: Int64) -> AlarmSavedNotice {
        if !enabled { return .off }
        if muteAll { return .allMuted }
        guard let next = nextTriggerAtMillis else { return hasOccurrence ? .notBooked : .noUpcoming }
        return .rings(NextRingDay.of(triggerAtMillis: next, nowMillis: nowMillis))
    }

    /// 保存の [resync] が終わった後の [alarmId] の知らせ
    @MainActor
    static func of(alarmId: Int64, enabled: Bool, engine: Engine, after resync: Engine.ResyncResult?) -> AlarmSavedNotice {
        let state = engine.store.state
        // NOTE: アラームの許可が無い間は、前に予約できた行が残っていても鳴らない
        let next = engine.schedulerAuthorized ? nextTriggerAt(alarmId: alarmId, in: state.scheduled, after: resync) : nil
        // NOTE: 失敗した resync は鳴る回を数え直していないので、「鳴る日がない」とは言えない
        return of(enabled: enabled, muteAll: state.muteAll, nextTriggerAtMillis: next,
                  hasOccurrence: resync == nil || engine.alarmIdsWithOccurrence.contains(alarmId),
                  nowMillis: Engine.nowMillis)
    }

    /// 保存した直後の [alarmId] が次に鳴る時刻。OS に予約できた行だけから読む。
    /// 予約を直せなかった時と、もっと早い回を予約できなかった時は nil
    static func nextTriggerAt(alarmId: Int64, in scheduled: [String: ScheduledRecord], after resync: Engine.ResyncResult?) -> Int64? {
        // NOTE: 失敗した時に残っている行は、保存する前の設定で予約した物
        guard let resync else { return nil }
        let next = scheduled.values.filter { rec in
            // NOTE: 予約を断られた行は、予約 id が空のまま待機中で残る事がある
            guard rec.instance.standaloneAlarmId == alarmId, rec.alarmKitId != nil else { return false }
            // NOTE: 今回の保存で予約した回は、ここで読む前に鳴り始める事がある。前から鳴っている回は数えない
            return rec.state == .pending || (rec.state == .fired && resync.bookedIds.contains(rec.instance.id))
        }.map { $0.instance.triggerAtMillis }.min()
        if let next, let unbooked = resync.firstUnbookedMillis[alarmId], unbooked < next { return nil }
        return next
    }

    var text: String {
        switch self {
        case .rings(let label):
            switch label.kind {
            case .today: return String(localized: "今日 \(label.clock) に鳴ります")
            case .tomorrow: return String(localized: "明日 \(label.clock) に鳴ります")
            case .later:
                return String(localized: "\(label.month)/\(label.day)(\(AlarmsView.weekdayShort(label.weekday))) \(label.clock) に鳴ります")
            }
        case .off: return String(localized: "保存しました。このアラームはオフです")
        case .allMuted: return String(localized: "保存しました。すべてのアラームをミュート中なので鳴りません")
        case .notBooked: return String(localized: "保存しました。まだ予約できていません")
        case .noUpcoming: return String(localized: "保存しました。この先に鳴る日がありません")
        }
    }
}
