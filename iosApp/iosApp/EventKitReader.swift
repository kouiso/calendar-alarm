import Foundation
import EventKit
import UIKit

/// NOTE: Engine の再同期が読む口。試験が偽の予定を入れるための差し替え口
protocol CalendarReading: AnyObject {
    var authorizationGranted: Bool { get }
    func calendars() -> [CalendarSource]
    func events(from start: Date, to end: Date) -> [CalendarEventDTO]
}

extension EventKitReader: CalendarReading {}

/// EventKit からカレンダー・イベントを読み取る。
/// iOS 17+ の full-access モデル (requestFullAccessToEvents) を使う。
final class EventKitReader {

    let store = EKEventStore()

    var authorizationGranted: Bool {
        EKEventStore.authorizationStatus(for: .event) == .fullAccess
    }

    @discardableResult
    func requestAccess() async -> Bool {
        if #available(iOS 17.0, *) {
            do { return try await store.requestFullAccessToEvents() }
            catch { return false }
        } else {
            return await withCheckedContinuation { c in
                store.requestAccess(to: .event) { ok, _ in c.resume(returning: ok) }
            }
        }
    }

    /// 端末に登録された全カレンダー。
    func calendars() -> [CalendarSource] {
        guard authorizationGranted else { return [] }
        return store.calendars(for: .event).map { cal in
            CalendarSource(
                id: cal.calendarIdentifier,
                name: cal.title,
                accountName: cal.source.title,
                color: Self.argb(from: cal.cgColor),
                isPrimary: cal.source.sourceType == .calDAV && cal.title.lowercased().contains("calendar"),
                accountId: cal.source.sourceIdentifier
            )
        }
    }

    /// [start, end) のイベントを個別回に展開して返す (EventKit が繰り返しを展開する)。
    func events(from start: Date, to end: Date) -> [CalendarEventDTO] {
        guard authorizationGranted else { return [] }
        let pred = store.predicateForEvents(withStart: start, end: end, calendars: nil)
        let found = store.events(matching: pred)
        return found.compactMap { ev in
            guard let cal = ev.calendar else { return nil }
            return Self.dto(from: ev, calendar: cal, series: ev.isDetached ? series(of: ev, in: cal, among: found) : nil)
        }
    }

    /// 繰り返しから外れた1回の、元の予定。
    /// WHY: 外れた回の eventIdentifier が元の予定と同じとは限らない。元の予定の回が読み取りの範囲に無い時は、外部の id で引く
    private func series(of detached: EKEvent, in calendar: EKCalendar, among found: [EKEvent]) -> EKEvent? {
        guard let externalId = Self.seriesExternalId(detached.calendarItemExternalIdentifier) else { return nil }
        func isSeries(_ ev: EKEvent) -> Bool {
            !ev.isDetached && Self.seriesExternalId(ev.calendarItemExternalIdentifier) == externalId
                && ev.calendar?.calendarIdentifier == calendar.calendarIdentifier
        }
        return found.first(where: isSeries)
            ?? store.calendarItems(withExternalIdentifier: externalId).compactMap { $0 as? EKEvent }.first(where: isSeries)
    }

    /// 外部の id から、どの回かを表す後ろの部分を落とす。
    /// WHY: 外れた回の id に「/RID=…」が付くと、元の予定の id と一致しない
    static func seriesExternalId(_ id: String?) -> String? {
        guard let id else { return nil }
        guard let mark = id.range(of: "/RID=") else { return id }
        return String(id[..<mark.lowerBound])
    }

    /// 外れる前の開始。元の予定の回の startMillis と同じ形にそろえる (終日は UTC 0時)
    static func originalStartMillis(_ occurrence: Date, allDay: Bool, zone: TimeZone = .current) -> Int64 {
        let millis = Int64(occurrence.timeIntervalSince1970 * 1000)
        return allDay ? AllDay.contractStart(fromEventKit: millis, zone: zone) : millis
    }

    static func dto(from ev: EKEvent, calendar cal: EKCalendar, series: EKEvent? = nil, zone: TimeZone = .current) -> CalendarEventDTO {
        var startMillis = Int64(ev.startDate.timeIntervalSince1970 * 1000)
        var endMillis = Int64((ev.endDate ?? ev.startDate).timeIntervalSince1970 * 1000)
        if ev.isAllDay {
            // WHY: 現地0時のまま渡すと、UTC より東の端末で前の日に鳴る (#276)
            startMillis = AllDay.contractStart(fromEventKit: startMillis, zone: zone)
            endMillis = AllDay.contractEnd(fromEventKit: endMillis, contractStart: startMillis, zone: zone)
        }
        let occurrence: Date? = ev.isDetached ? ev.occurrenceDate : nil
        let originalStart = occurrence.map { Self.originalStartMillis($0, allDay: series?.isAllDay ?? ev.isAllDay, zone: zone) }
        let tzId = ev.isAllDay ? "UTC" : (ev.timeZone?.identifier ?? TimeZone.current.identifier)
        return CalendarEventDTO(
            id: ev.eventIdentifier ?? "\(cal.calendarIdentifier)-\(Int64(ev.startDate.timeIntervalSince1970))",
            calendarId: cal.calendarIdentifier,
            title: SharedDomain.displayTitle(ev.title ?? "", kind: "EVENT"),
            description: ev.notes ?? "",
            location: ev.location ?? "",
            startMillis: startMillis,
            endMillis: endMillis,
            allDay: ev.isAllDay,
            timezone: tzId,
            inviteStatus: Self.inviteStatus(of: ev),
            calendarReminderMinutes: Self.reminderMinutes(of: ev),
            // Google Calendar API の iCalUID と照合するための外部UID
            iCalUID: ev.calendarItemExternalIdentifier,
            // 連絡先の誕生日カレンダーは EventKit が種類を確実に教えてくれる (#79)
            googleEventType: cal.type == .birthday ? "birthday" : nil,
            availability: Self.availability(of: ev),
            recurring: Self.isRecurring(hasRules: ev.hasRecurrenceRules, isDetached: ev.isDetached),
            seriesId: originalStart == nil ? nil : series?.eventIdentifier ?? ev.eventIdentifier,
            originalStartMillis: originalStart
        )
    }

    /// NOTE: 1回だけ変えて繰り返しから外れた回 (isDetached) も繰り返しと数える (Android と同じ)
    static func isRecurring(hasRules: Bool, isDetached: Bool) -> Bool { hasRules || isDetached }

    /// メール→予定: 抽出された予定をデフォルトの書き込み可カレンダーへ挿入。
    /// 成功なら挿入したイベントの identifier、失敗なら nil。
    @discardableResult
    func insert(title: String, startIso: String, endIso: String?,
                allDay: Bool, location: String?, notes: String?) -> String? {
        guard authorizationGranted,
              let cal = store.defaultCalendarForNewEvents else { return nil }
        let ev = EKEvent(eventStore: store)
        ev.title = title
        ev.calendar = cal
        ev.location = location
        ev.notes = notes
        ev.isAllDay = allDay
        if allDay {
            guard let range = Self.allDayRange(startIso: startIso, endIso: endIso) else { return nil }
            ev.startDate = range.start
            ev.endDate = range.end
        } else {
            let fmt = DateText.fixed("yyyy-MM-dd'T'HH:mm")
            guard let s = fmt.date(from: startIso) else { return nil }
            ev.startDate = s
            ev.endDate = endIso.flatMap { fmt.date(from: $0) } ?? s.addingTimeInterval(3600)
        }
        do {
            try store.save(ev, span: .thisEvent)
            return ev.eventIdentifier
        } catch {
            return nil
        }
    }

    /// 終日の予定を保存する時の開始と終わり。EventKit は端末の現地の日付で終日を持つので、現地の時刻で作る
    static func allDayRange(startIso: String, endIso: String?, zone: TimeZone = .current) -> (start: Date, end: Date)? {
        let format = DateText.fixed("yyyy-MM-dd", timeZone: zone)
        guard let start = format.date(from: startIso) else { return nil }
        let last = max(start, endIso.flatMap { format.date(from: $0) } ?? start)
        // WHY: 次の日の0時を終わりにすると、2日の予定として保存される恐れがある。最後の日の中で終わらせる
        guard let end = format.calendar.date(bySettingHour: 23, minute: 59, second: 59, of: last) else { return nil }
        return (start, end)
    }

    /// 自分の参加可否 → InviteStatus。自分主催の予定は nil (フィルタ対象外)。
    private static func inviteStatus(of ev: EKEvent) -> String? {
        // 主催者が自分なら招待ではない
        if ev.organizer?.isCurrentUser == true { return nil }
        guard let me = ev.attendees?.first(where: { $0.isCurrentUser }) else { return nil }
        switch me.participantStatus {
        case .accepted: return InviteStatus.accepted.rawValue
        case .tentative: return InviteStatus.tentative.rawValue
        case .declined: return InviteStatus.declined.rawValue
        case .pending: return InviteStatus.needsAction.rawValue
        default: return nil
        }
    }

    /// カレンダー側アラーム → 開始N分前の分数一覧。
    private static func reminderMinutes(of ev: EKEvent) -> [Int] {
        (ev.alarms ?? []).compactMap { alarm in
            let seconds = alarm.relativeOffset
            // relativeOffset は開始前が負値。絶対時刻指定のアラームは拾わない
            // (absoluteDate 形式を minutes に倒すとイベント開始との差が必要で
            //  読み取り時に毎回計算するより、近似は残すなら正確に残すべき)。
            guard seconds < 0 else { return nil }
            return Int(-seconds / 60)
        }
    }

#if DEBUG
    /// 検証用のデモ予定を端末カレンダーへ書き込む (DEBUG ビルド限定)。
    /// ローカルソースの書き込み可能カレンダーを使い、無ければ新規作成する。
    @discardableResult
    func seedDemoEvents() -> Int {
        guard authorizationGranted else { return -1 }
        let cal: EKCalendar
        if let existing = store.calendars(for: .event).first(where: { $0.title == "デモ" && $0.allowsContentModifications }) {
            cal = existing
        } else if let local = store.sources.first(where: { $0.sourceType == .local }) {
            let c = EKCalendar(for: .event, eventStore: store)
            c.title = "デモ"
            c.source = local
            c.cgColor = UIColor.systemIndigo.cgColor
            do { try store.saveCalendar(c, commit: true); cal = c }
            catch { return -2 }
        } else { return -3 }

        let now = Date()
        var defs: [(String, Date, Date, Bool)] = [
            ("テスト発火予定", now.addingTimeInterval(150), now.addingTimeInterval(150 + 1800), false),
            ("厩舎ミーティング", now.addingTimeInterval(3600 * 3), now.addingTimeInterval(3600 * 4), false),
            ("歯科検診", now.addingTimeInterval(86400 * 2 + 3600 * 8), now.addingTimeInterval(86400 * 2 + 3600 * 9), false),
        ]
        // 終日予定 (休日) は明日
        if let tomorrow = Calendar.current.date(byAdding: .day, value: 1, to: Calendar.current.startOfDay(for: now)) {
            defs.append(("休日", tomorrow, Calendar.current.date(byAdding: .day, value: 1, to: tomorrow)!, true))
        }
        var count = 0
        for (title, s, e, allDay) in defs {
            let ev = EKEvent(eventStore: store)
            ev.title = title
            ev.startDate = s
            ev.endDate = e
            ev.isAllDay = allDay
            ev.calendar = cal
            do { try store.save(ev, span: .thisEvent); count += 1 } catch {}
        }
        return count
    }
#endif

    private static func argb(from cg: CGColor?) -> Int {
        guard let comps = cg?.components, comps.count >= 3 else { return 0xFF888888 }
        let a = comps.count >= 4 ? comps[3] : 1.0
        return (Int(a * 255) << 24) | (Int(comps[0] * 255) << 16) | (Int(comps[1] * 255) << 8) | Int(comps[2] * 255)
    }

    /// EKEvent.availability を予定あり／なしへ写す (#79)。仮は予定ありとして扱う
    static func availability(of ev: EKEvent) -> String? {
        switch ev.availability {
        case .busy, .unavailable: return Availability.busy.rawValue
        case .free: return Availability.free.rawValue
        case .tentative: return Availability.tentative.rawValue
        default: return nil
        }
    }
}
