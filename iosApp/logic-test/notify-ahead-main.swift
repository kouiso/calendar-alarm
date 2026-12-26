import Foundation

// #51 PR2: 通知で届く予定がこの先にあるか (`notificationDeliveryAhead`) の判定。Models.swift と一緒に macOS でコンパイルして走らせる
import Foundation
var fails = 0
func check(_ name: String, _ got: Bool, _ want: Bool) { if got != want { fails += 1; print("FAIL", name, got, want) } else { print("PASS", name) } }
func iso(_ s: String) -> Int64 { let f = ISO8601DateFormatter(); return Int64(f.date(from: s)!.timeIntervalSince1970 * 1000) }
let rule = AlarmRuleDTO()
let n = EventAction.notify.rawValue, a = EventAction.alarm.rawValue
func ev(_ start: String, allDay: Bool) -> CalendarEventDTO {
    CalendarEventDTO(id: "e", calendarId: "c", title: "t", startMillis: iso(start), endMillis: iso(start) + 3_600_000, allDay: allDay)
}
// 終日 10/22 (UTC 0時)。ローカル9時 (LA は 16:00Z、JST は 00:00Z)
let allDay = ev("2026-10-22T00:00:00Z", allDay: true)
let tz = TimeZone.current.identifier
if tz == "America/Los_Angeles" {
    check("LA all-day 08:00 local, notify at 09:00 still ahead", notificationDeliveryAhead(allDay, rule, nil, actions: (n, nil), importReminders: false, nowMillis: iso("2026-10-22T15:00:00Z")), true)
    check("LA all-day 10:00 local, already passed", notificationDeliveryAhead(allDay, rule, nil, actions: (n, nil), importReminders: false, nowMillis: iso("2026-10-22T17:00:00Z")), false)
} else {
    check("JST all-day 08:00 local, ahead", notificationDeliveryAhead(allDay, rule, nil, actions: (n, nil), importReminders: false, nowMillis: iso("2026-10-21T23:00:00Z")), true)
    check("JST all-day 10:00 local, passed", notificationDeliveryAhead(allDay, rule, nil, actions: (n, nil), importReminders: false, nowMillis: iso("2026-10-22T01:00:00Z")), false)
}
// EventKit は終日を端末の現地0時で返す。直してから渡せば、当日の9時の前後で同じ判定になる (#276)
for (zone, start, last) in [("Asia/Tokyo", "2026-10-21T15:00:00Z", "2026-10-22T14:59:59Z"), ("America/Los_Angeles", "2026-10-22T07:00:00Z", "2026-10-23T06:59:59Z")] {
    let tz = TimeZone(identifier: zone)!
    let day = AllDay.contractStart(fromEventKit: iso(start), zone: tz)
    check("\(zone) EventKit local midnight becomes UTC midnight", day == iso("2026-10-22T00:00:00Z"), true)
    check("\(zone) EventKit end becomes the next UTC midnight", AllDay.contractEnd(fromEventKit: iso(last), contractStart: day, zone: tz) == iso("2026-10-23T00:00:00Z"), true)
}
// 時刻つき: 開始15分前の通知は、開始前でも15分前を過ぎていれば先ではない
var r15 = rule; r15.minutesBefore = 15
let timed = ev("2026-10-22T10:00:00Z", allDay: false)
check("timed start-15, now 09:50 -> trigger passed", notificationDeliveryAhead(timed, r15, nil, actions: (n, nil), importReminders: false, nowMillis: iso("2026-10-22T09:50:00Z")), false)
check("timed start-15, now 09:40 -> ahead", notificationDeliveryAhead(timed, r15, nil, actions: (n, nil), importReminders: false, nowMillis: iso("2026-10-22T09:40:00Z")), true)
// 開始はアラーム、リマインダー(追加30分前)だけ通知: 09:50 では30分前も過ぎている
var rx = rule; rx.extraOffsets = [30]
check("reminder-only notify passed", notificationDeliveryAhead(timed, rx, nil, actions: (a, n), importReminders: false, nowMillis: iso("2026-10-22T09:50:00Z")), false)
check("reminder-only notify ahead", notificationDeliveryAhead(timed, rx, nil, actions: (a, n), importReminders: false, nowMillis: iso("2026-10-22T09:20:00Z")), true)
check("alarm only never counts", notificationDeliveryAhead(timed, rx, nil, actions: (a, nil), importReminders: false, nowMillis: iso("2026-10-22T09:00:00Z")), false)
check("imported calendar reminder 60 counts", notificationDeliveryAhead(ev("2026-10-22T10:00:00Z", allDay: false).withReminders([60]), rule, nil, actions: (a, n), importReminders: true, nowMillis: iso("2026-10-22T08:30:00Z")), true)
extension CalendarEventDTO { func withReminders(_ m: [Int]) -> CalendarEventDTO { var c = self; c.calendarReminderMinutes = m; return c } }
// #382: 終日の予定側通知 (>0分) は現地0時基点。540分前=前日15時で、当日0時ではない
// JST: 通知は 10/21 15:00 (UTC 06:00)。LA: 10/21 15:00 PDT (UTC 22:00)。その後では先ではない
if tz == "America/Los_Angeles" {
    check("LA all-day reminder 540 fired at day-before 15:00", notificationDeliveryAhead(allDay.withReminders([540]), rule, nil, actions: (a, n), importReminders: true, nowMillis: iso("2026-10-21T21:00:00Z")), true)
    check("LA all-day reminder 540 already passed by evening", notificationDeliveryAhead(allDay.withReminders([540]), rule, nil, actions: (a, n), importReminders: true, nowMillis: iso("2026-10-22T00:00:00Z")), false)
} else {
    check("JST all-day reminder 540 fired at day-before 15:00", notificationDeliveryAhead(allDay.withReminders([540]), rule, nil, actions: (a, n), importReminders: true, nowMillis: iso("2026-10-21T05:00:00Z")), true)
    check("JST all-day reminder 540 already passed by evening", notificationDeliveryAhead(allDay.withReminders([540]), rule, nil, actions: (a, n), importReminders: true, nowMillis: iso("2026-10-21T08:00:00Z")), false)
}
// 0 分の終日通知は鳴動時刻 (9:00) にまとまる。開始がミュートなら席を取らないので通知が残る:
// 9 時前では先、9 時を過ぎれば過ぎ (0 時基点に倒すと真夜中に鳴る)
let mute = EventAction.mute.rawValue
if tz == "America/Los_Angeles" {
    check("LA all-day 0-min reminder merges into ring time", notificationDeliveryAhead(allDay.withReminders([0]), rule, nil, actions: (mute, n), importReminders: true, nowMillis: iso("2026-10-22T15:00:00Z")), true)
    check("LA all-day 0-min reminder passed after ring time", notificationDeliveryAhead(allDay.withReminders([0]), rule, nil, actions: (mute, n), importReminders: true, nowMillis: iso("2026-10-22T17:00:00Z")), false)
} else {
    check("JST all-day 0-min reminder merges into ring time", notificationDeliveryAhead(allDay.withReminders([0]), rule, nil, actions: (mute, n), importReminders: true, nowMillis: iso("2026-10-21T23:00:00Z")), true)
    check("JST all-day 0-min reminder passed after ring time", notificationDeliveryAhead(allDay.withReminders([0]), rule, nil, actions: (mute, n), importReminders: true, nowMillis: iso("2026-10-22T01:00:00Z")), false)
}

// 開始(アラーム)と同じ分のリマインダー(通知)は重複で作られない。違う分なら通知が残る
var rdup = rule; rdup.minutesBefore = 10; rdup.extraOffsets = [10]
check("alarm start + notify reminder at same offset -> no notification", notificationDeliveryAhead(timed, rdup, nil, actions: (a, n), importReminders: false, nowMillis: iso("2026-10-22T09:00:00Z")), false)
var rdiff = rule; rdiff.minutesBefore = 10; rdiff.extraOffsets = [30]
check("alarm start + notify reminder at different offset -> notification", notificationDeliveryAhead(timed, rdiff, nil, actions: (a, n), importReminders: false, nowMillis: iso("2026-10-22T09:00:00Z")), true)
check("muted start leaves the same-offset reminder", notificationDeliveryAhead(timed, rdup, nil, actions: (EventAction.mute.rawValue, n), importReminders: false, nowMillis: iso("2026-10-22T09:00:00Z")), true)
check("global mute drops the alarm start, so the same-offset notify reminder still needs permission", notificationDeliveryAhead(timed, rdup, nil, actions: (a, n), importReminders: false, muteAll: true, nowMillis: iso("2026-10-22T09:00:00Z")), true)
// #51 PR2 行のスイッチ: 通知だけのカレンダーの予定を OFF→ON に戻しても通知のまま (全画面のアラームに格上げしない)
func checkS(_ name: String, _ got: String?, _ want: String?) { if got != want { fails += 1; print("FAIL", name, got ?? "nil", want ?? "nil") } else { print("PASS", name) } }
var notifyRule = AlarmRuleDTO(); notifyRule.startAction = n; notifyRule.reminderAction = n
var muteRule = AlarmRuleDTO(); muteRule.startAction = EventAction.mute.rawValue; muteRule.reminderAction = EventAction.mute.rawValue
let codes = TitleCodeSettings(), invite = InviteFilter(), types = EventTypeFilter()
func silenced(_ r: AlarmRuleDTO, _ ov: EventOverrideDTO? = nil, _ e: CalendarEventDTO = timed) -> Bool {
    silencedWithoutOverride(e, r, ov, codes, invite: invite, types: types, importReminders: false)
}
check("notify calendar is not silenced without an override", silenced(notifyRule), false)
check("mute calendar is silenced without an override", silenced(muteRule), true)
var birthday = timed; birthday.googleEventType = "birthday"
check("type-filtered event is silenced without an override", silenced(notifyRule, nil, birthday), true)
// 変更前の挙動の再現: ON で ALARM を書くと、通知カレンダーの予定が開始もリマインダーも ALARM になる
let upgraded = EventOverrideDTO(action: a)
var notifyWithReminder = notifyRule; notifyWithReminder.extraOffsets = [30]
checkS("old behaviour: ALARM override upgrades the start", resolvedRingActions(timed, notifyWithReminder, upgraded, codes, importReminders: false).start, a)
checkS("old behaviour: ALARM override upgrades the reminder", resolvedRingActions(timed, notifyWithReminder, upgraded, codes, importReminders: false).reminder, a)
// 修正後: OFF -> ON で指定が消え、開始もリマインダーも通知のまま
let off = overrideAfterRingSwitch(nil, on: false, defaultSilenced: false)
checkS("switch OFF writes MUTE", off?.action, EventAction.mute.rawValue)
let back = overrideAfterRingSwitch(off, on: true, defaultSilenced: silenced(notifyWithReminder, off))
checkS("OFF then ON on a notify calendar leaves no override", back?.action, nil)
check("OFF then ON on a notify calendar removes the override entirely", back == nil, true)
checkS("OFF then ON keeps the start as NOTIFY", resolvedRingActions(timed, notifyWithReminder, back, codes, importReminders: false).start, n)
checkS("OFF then ON keeps the reminder as NOTIFY", resolvedRingActions(timed, notifyWithReminder, back, codes, importReminders: false).reminder, n)
// 鳴らさないカレンダーの予定は ON で ALARM を書く (書かないと ON にならない)
let onMute = overrideAfterRingSwitch(nil, on: true, defaultSilenced: silenced(muteRule))
checkS("ON on a mute calendar writes ALARM", onMute?.action, a)
check("ON on a mute calendar actually rings", !resolvedActionsMuted(timed, muteRule, onMute, codes, importReminders: false), true)
// 何分前の指定は残す
let withMinutes = EventOverrideDTO(action: EventAction.mute.rawValue, minutesBefore: 10, extraOffsets: nil)
let keptMinutes = overrideAfterRingSwitch(withMinutes, on: true, defaultSilenced: silenced(notifyRule, withMinutes))
checkS("ON clears only the action", keptMinutes?.action, nil)
check("ON keeps the minutes-before override", keptMinutes?.minutesBefore == 10, true)

// すべてミュート中: 通知の行は OFF でも ON に戻せる (ON で通知に戻る)。アラーム／鳴らさない既定の行は戻せない
func rowLocked(_ r: AlarmRuleDTO, _ ov: EventOverrideDTO?, muteAll: Bool) -> Bool {
    var d = DisplayEvent(event: timed, calendarName: "", calendarColor: 0, muted: resolvedActionsMuted(timed, r, ov, codes, importReminders: false, muteAll: muteAll), effectiveMinutes: 0)
    d.muteAll = muteAll
    d.restoreSilenced = silencedWithoutOverride(timed, r, ov, codes, invite: invite, types: types, importReminders: false, muteAll: muteAll)
    return d.switchLocked
}
var alarmRule = AlarmRuleDTO(); alarmRule.startAction = a; alarmRule.reminderAction = a
let notifyOff = overrideAfterRingSwitch(nil, on: false, defaultSilenced: false)
check("muteAll: notify row is switchable before OFF", rowLocked(notifyRule, nil, muteAll: true), false)
check("muteAll: notify row after OFF has muted=true", resolvedActionsMuted(timed, notifyRule, notifyOff, codes, importReminders: false, muteAll: true), true)
check("muteAll: notify row after OFF is still switchable (ON restores NOTIFY)", rowLocked(notifyRule, notifyOff, muteAll: true), false)
let notifyOn = overrideAfterRingSwitch(notifyOff, on: true, defaultSilenced: silenced(notifyRule, notifyOff))
check("muteAll: notify row ON removes the override", notifyOn == nil, true)
check("muteAll: notify row after ON is not muted", resolvedActionsMuted(timed, notifyRule, notifyOn, codes, importReminders: false, muteAll: true), false)
check("muteAll: alarm-default row is locked", rowLocked(alarmRule, nil, muteAll: true), true)
check("muteAll: alarm-default row is locked even after OFF", rowLocked(alarmRule, notifyOff, muteAll: true), true)
check("muteAll: mute-default row is locked (ON writes ALARM, dropped by muteAll)", rowLocked(muteRule, nil, muteAll: true), true)
check("no muteAll: mute-default row is switchable", rowLocked(muteRule, nil, muteAll: false), false)
check("no muteAll: alarm-default row is switchable", rowLocked(alarmRule, nil, muteAll: false), false)

// 端末の暦が和暦でも終日の時刻は変わらない
check("all-day with current calendar \(Calendar.current.identifier)", notificationDeliveryAhead(allDay, rule, nil, actions: (n, nil), importReminders: false, nowMillis: iso(tz == "America/Los_Angeles" ? "2026-10-22T15:00:00Z" : "2026-10-21T23:00:00Z")), true)
print("calendar:", Calendar.current.identifier)

// 題から種類への判定 (#307)。testdata/shared-decisions.json の titleClassification と同じ22行
checkS("titleClassification timed_shussha_mendan", classifyEventType("出社して面談", allDay: false).rawValue, "EVENT")
checkS("titleClassification timed_yukyu_shimekiri", classifyEventType("有休申請の締切", allDay: false).rawValue, "EVENT")
checkS("titleClassification timed_ms_office_kenshu", classifyEventType("Microsoft Office 研修", allDay: false).rawValue, "EVENT")
checkS("titleClassification timed_takeaway_shimekiri", classifyEventType("Takeaway 発注締切", allDay: false).rawValue, "EVENT")
checkS("titleClassification timed_tanaka_tanjoubi", classifyEventType("田中さんの誕生日", allDay: false).rawValue, "EVENT")
checkS("titleClassification allday_tanaka_tanjoubi", classifyEventType("田中さんの誕生日", allDay: true).rawValue, "BIRTHDAY")
checkS("titleClassification timed_fuzai", classifyEventType("不在", allDay: false).rawValue, "ABSENCE")
checkS("titleClassification timed_office", classifyEventType("オフィス", allDay: false).rawValue, "WORKPLACE")
checkS("titleClassification allday_zaitaku", classifyEventType("在宅", allDay: true).rawValue, "WORKPLACE")
checkS("titleClassification allday_office_lunch", classifyEventType("オフィス周辺ランチ", allDay: true).rawValue, "EVENT")
checkS("titleClassification allday_ms_office_kenshu", classifyEventType("Microsoft Office 研修", allDay: true).rawValue, "WORKPLACE")
checkS("titleClassification timed_fullwidth_absent", classifyEventType("ＡＢＳＥＮＴ", allDay: false).rawValue, "ABSENCE")
checkS("titleClassification timed_nbsp_out_of_office", classifyEventType("Out\u{00A0}of office", allDay: false).rawValue, "ABSENCE")
checkS("titleClassification timed_padded_out_of_office", classifyEventType("  OUT OF OFFICE  ", allDay: false).rawValue, "ABSENCE")
checkS("titleClassification timed_fullspace_out_of_office", classifyEventType("Out\u{3000}of  Office", allDay: false).rawValue, "ABSENCE")
checkS("titleClassification timed_out_of_office_review", classifyEventType("Out\u{00A0}of\u{00A0}office review", allDay: false).rawValue, "EVENT")
checkS("titleClassification timed_ooo", classifyEventType("OOO", allDay: false).rawValue, "EVENT")
checkS("titleClassification timed_empty", classifyEventType("", allDay: false).rawValue, "EVENT")
checkS("titleClassification allday_decomposed_birthday", classifyEventType("ハ\u{3099}ースデー", allDay: true).rawValue, "EVENT")
checkS("titleClassification timed_silent_teirei", classifyEventType("サイレントモード明けの定例", allDay: false).rawValue, "EVENT")
checkS("titleClassification allday_silent_teirei", classifyEventType("サイレントモード明けの定例", allDay: true).rawValue, "FOCUS_TIME")
checkS("titleClassification timed_task", classifyEventType("タスク", allDay: false).rawValue, "TASK")
print(fails == 0 ? "ALL PASS" : "FAILURES \(fails)")
exit(fails == 0 ? 0 : 1)
