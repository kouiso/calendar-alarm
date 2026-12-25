// NOTE: iOS の画面や OS に依存しない判定だけを、Mac 上の swiftc で走らせる試験 (bash scripts/ci.sh ios-logic。単体では scripts/ios-logic-test.sh)。
// WHY: XCTest (iosApp/unit-test) は simulator が要る。純粋な判定は simulator 無しで回せるここでも確かめる。
import Foundation

var failures = 0
func check(_ cond: Bool, _ name: String) {
    if cond { print("PASS \(name)") } else { print("FAIL \(name)"); failures += 1 }
}

typealias Row = OffAppStopPlan.Row
let now: Int64 = 1_800_000_000_000
let rows = [
    Row(id: "ev:past-stopped", triggerAtMillis: now - 60_000, wasReserved: true),
    Row(id: "sa:1:snz1", triggerAtMillis: now - 3 * 3_600_000, wasReserved: true),
    Row(id: "ev:past-ringing", triggerAtMillis: now - 30_000, wasReserved: true),
    Row(id: "ev:future-lost", triggerAtMillis: now + 600_000, wasReserved: true),
    Row(id: "ev:future-ok", triggerAtMillis: now + 600_000, wasReserved: true),
    Row(id: "sa:2:snz1", triggerAtMillis: now - 120_000, wasReserved: false),
]
let live: Set<String> = ["ev:past-ringing", "ev:future-ok"]
let isLive: (String) -> Bool = { live.contains($0) }
// 停止ボタンの intent が書き残した id。"ev:past-ringing" は書き残しがあってもまだ鳴っている
let stopped: Set<String> = ["ev:past-stopped", "sa:1:snz1", "ev:past-ringing"]

check(OffAppStopPlan.consumedWhileAway(pending: rows, nowMillis: now, stopped: stopped, isLive: isLive)
      == ["ev:past-stopped", "sa:1:snz1"],
      "停止の書き残しがあり、予定時刻を過ぎて AlarmKit に無い行は止められた扱い (1時間を過ぎたスヌーズ子も見逃しにしない)")
check(!OffAppStopPlan.consumedWhileAway(pending: rows, nowMillis: now, stopped: stopped, isLive: isLive).contains("ev:past-ringing"),
      "まだ鳴っている (AlarmKit に残る) 行は、書き残しがあっても止められた扱いにしない")
check(!OffAppStopPlan.consumedWhileAway(pending: rows, nowMillis: now, stopped: stopped.union(["sa:2:snz1"]), isLive: isLive).contains("sa:2:snz1"),
      "予約に失敗したまま残した行 (alarmKitId なし) は、止められた扱いにしない")

// 予約が本当に消えた行 (再起動や OS の破棄) は、AlarmKit から消えて見えるのは止めた行と同じ。書き残しで見分ける
let purged = [Row(id: "ev:x", triggerAtMillis: now - 60_000, wasReserved: true)]
check(OffAppStopPlan.decide(pending: purged, nowMillis: now, stopped: []) { _ in false }.consumed.isEmpty,
      "書き残しの無い過去の行は、AlarmKit に無くても止めた扱いにしない (鳴らし損ねと嘘の履歴を防ぐ)")
check(OffAppStopPlan.decide(pending: purged, nowMillis: now, stopped: ["ev:x"]) { _ in false }.consumed == ["ev:x"],
      "同じ行でも停止の書き残しがあれば止めた扱いにする")
check(OffAppStopPlan.consumedWhileAway(pending: [Row(id: "ev:future", triggerAtMillis: now + 60_000, wasReserved: true)],
                                       nowMillis: now, stopped: ["ev:future"]) { _ in false }.isEmpty,
      "予定時刻より前の行は、書き残しがあっても止めた扱いにしない")

check(OffAppStopPlan.consumedWhileAway(pending: [Row(id: "ev:edge", triggerAtMillis: now, wasReserved: true)],
                                       nowMillis: now, stopped: ["ev:edge"]) { _ in false }
      == ["ev:edge"],
      "予定時刻ちょうどは過ぎた側に数える (再予約で二重に鳴らさない)")
check(OffAppStopPlan.consumedWhileAway(pending: [], nowMillis: now, stopped: stopped) { _ in false }.isEmpty,
      "予約が無ければ何もしない")

// 単発アラームの消費
let oneShot = OffAppStopPlan.decide(pending: [
    Row(id: "sa:10:d1", triggerAtMillis: now - 60_000, wasReserved: true, standaloneAlarmId: 10),
], nowMillis: now, stopped: ["sa:10:d1"]) { _ in false }
check(oneShot == OffAppStopPlan.Decision(consumed: ["sa:10:d1"], oneShotAlarmIds: [10]),
      "止められた単発は消費済みとして無効化対象にする")

let withChild = OffAppStopPlan.decide(pending: [
    Row(id: "sa:11:d1", triggerAtMillis: now - 60_000, wasReserved: true, standaloneAlarmId: 11),
    Row(id: "sa:11:d1:snz1", triggerAtMillis: now + 300_000, wasReserved: true, standaloneAlarmId: 11),
], nowMillis: now, stopped: ["sa:11:d1"]) { $0 == "sa:11:d1:snz1" }
check(withChild == OffAppStopPlan.Decision(consumed: ["sa:11:d1"], oneShotAlarmIds: []),
      "スヌーズ子がまだ待っている単発は無効化しない")

let unreservedChild = OffAppStopPlan.decide(pending: [
    Row(id: "sa:12:d1", triggerAtMillis: now - 600_000, wasReserved: true, standaloneAlarmId: 12),
    Row(id: "sa:12:d1:snz1", triggerAtMillis: now - 60_000, wasReserved: false, standaloneAlarmId: 12),
], nowMillis: now, stopped: ["sa:12:d1"]) { _ in false }
check(unreservedChild == OffAppStopPlan.Decision(consumed: ["sa:12:d1"], oneShotAlarmIds: []),
      "予約に失敗したスヌーズ子が残っている単発は無効化しない (子は拾い直されて鳴る)")

let bothStopped = OffAppStopPlan.decide(pending: [
    Row(id: "sa:13:d1", triggerAtMillis: now - 600_000, wasReserved: true, standaloneAlarmId: 13),
    Row(id: "sa:13:d1:snz1", triggerAtMillis: now - 60_000, wasReserved: true, standaloneAlarmId: 13),
], nowMillis: now, stopped: ["sa:13:d1", "sa:13:d1:snz1"]) { _ in false }
check(bothStopped == OffAppStopPlan.Decision(consumed: ["sa:13:d1", "sa:13:d1:snz1"], oneShotAlarmIds: [13]),
      "親もスヌーズ子も止められていれば単発は消費済み")

let parentOnlyUnrecorded = OffAppStopPlan.decide(pending: [
    Row(id: "sa:14:d1", triggerAtMillis: now - 60_000, wasReserved: true, standaloneAlarmId: 14),
], nowMillis: now, stopped: []) { _ in false }
check(parentOnlyUnrecorded == OffAppStopPlan.Decision(consumed: [], oneShotAlarmIds: []),
      "書き残しの無い単発は無効化しない (拾い直しで鳴らす)")

let repeating = OffAppStopPlan.decide(pending: [
    Row(id: "ev:abc", triggerAtMillis: now - 60_000, wasReserved: true),
], nowMillis: now, stopped: ["ev:abc"]) { _ in false }
check(repeating.oneShotAlarmIds.isEmpty, "単発アラームでない行 (予定のアラーム) は無効化対象を作らない")

// 停止の書き残し
let suite = "offAppStopLogTest-\(ProcessInfo.processInfo.processIdentifier)"
if let defaults = UserDefaults(suiteName: suite) {
    defaults.removePersistentDomain(forName: suite)
    let log = OffAppStopLog(defaults: defaults)
    check(log.entries.isEmpty, "書き残しは最初は空")
    log.record("ev:a", atMillis: now - 1_000)
    log.record("ev:b", atMillis: now - OffAppStopLog.retentionMillis - 1)
    log.record("ev:c", atMillis: now)
    check(Set(log.entries.keys) == ["ev:a", "ev:b", "ev:c"] && log.entries["ev:a"] == now - 1_000,
          "書き残しは id ごとに時刻付きで残る")
    log.remove(["ev:a"], nowMillis: now)
    check(Set(log.entries.keys) == ["ev:c"], "使った id と14日を過ぎた書き残しは消える")
    check(Set(OffAppStopLog(defaults: defaults).entries.keys) == ["ev:c"], "書き残しは別のインスタンスからも読める")

    // 停止 intent が同時に何本も走り、resync の remove とも重なる場合 (Codex P2)
    log.remove(Set(log.entries.keys), nowMillis: now)
    let n = 200
    DispatchQueue.concurrentPerform(iterations: n) { i in
        OffAppStopLog(defaults: defaults).record("ev:p\(i)", atMillis: now)
        if i % 10 == 0 { OffAppStopLog(defaults: defaults).remove(["ev:none"], nowMillis: now) }
    }
    check(log.entries.count == n, "同時に書き残しても、remove と重なっても1件も消えない (\(log.entries.count)/\(n))")
    defaults.removePersistentDomain(forName: suite)
} else {
    check(false, "試験用の UserDefaults を作れない")
}

// 書き残しが付かなかった停止 (実機 iOS 26.5.2 のロック画面スライド停止, #118)。予約した時から起動し続けていれば止めた扱い
let reservedAt: Int64 = now - 2 * 3_600_000
let rang = [Row(id: "tm:rang", triggerAtMillis: now - 60_000, wasReserved: true, reservedAtMillis: reservedAt)]
let bootedBefore: Int64 = now - 3 * 3_600_000
check(OffAppStopPlan.decide(pending: rang, nowMillis: now, stopped: [], bootMillis: bootedBefore) { _ in false }.consumed == ["tm:rang"],
      "書き残しが無くても、予約した時から起動し続けていて予約だけ消えた行は止めた扱い (鳴り直さない)")
// Codex P2: 8:00 予約、9:00 再起動、10:00 予定、10:05 resync。鳴る時刻との比較では 9:00 <= 10:00 で止めた扱いになってしまう
check(OffAppStopPlan.decide(pending: rang, nowMillis: now, stopped: [], bootMillis: now - 90 * 60_000) { _ in false }.consumed.isEmpty,
      "予約のあと鳴る前に再起動していれば、止めた扱いにしない (予約喪失として拾い直す)")
check(OffAppStopPlan.decide(pending: rang, nowMillis: now, stopped: [], bootMillis: now - 30_000) { _ in false }.consumed.isEmpty,
      "鳴る時刻の後に再起動していても、止めた扱いにしない")
check(OffAppStopPlan.decide(pending: rang, nowMillis: now, stopped: [], bootMillis: reservedAt) { _ in false }.consumed == ["tm:rang"],
      "起動時刻と予約時刻が同じなら起動し続けた側 (境界)")
check(OffAppStopPlan.decide(pending: rang, nowMillis: now, stopped: [], bootMillis: nil) { _ in false }.consumed.isEmpty,
      "起動時刻が読めない時は止めた扱いにしない")
check(OffAppStopPlan.decide(pending: [Row(id: "tm:legacy", triggerAtMillis: now - 60_000, wasReserved: true)],
                            nowMillis: now, stopped: [], bootMillis: bootedBefore) { _ in false }.consumed.isEmpty,
      "予約した時刻が分からない旧版の行は、書き残しが無ければ止めた扱いにしない")
check(OffAppStopPlan.decide(pending: rang, nowMillis: now, stopped: [], bootMillis: bootedBefore) { _ in true }.consumed.isEmpty,
      "起動し続けていても、AlarmKit に残る (鳴動中・スヌーズ中) 行は止めた扱いにしない")
check(OffAppStopPlan.decide(pending: [Row(id: "tm:future", triggerAtMillis: now + 60_000, wasReserved: true, reservedAtMillis: reservedAt)],
                            nowMillis: now, stopped: [], bootMillis: bootedBefore) { _ in false }.consumed.isEmpty,
      "鳴る時刻がまだ先の行は、起動し続けていても止めた扱いにしない")
check(OffAppStopPlan.decide(pending: [Row(id: "tm:norsv", triggerAtMillis: now - 60_000, wasReserved: false, reservedAtMillis: reservedAt)],
                            nowMillis: now, stopped: [], bootMillis: bootedBefore) { _ in false }.consumed.isEmpty,
      "予約に失敗したまま残した行は、起動し続けていても止めた扱いにしない")

// 起動時刻どうしの比較 (#136)
let hour: Int64 = 3_600_000
let reservedBoot: Int64 = now - 24 * hour
func rangRow(reservedBootMillis: Int64?) -> [Row] {
    [Row(id: "tm:rang", triggerAtMillis: now - 60_000, wasReserved: true, reservedAtMillis: now - hour,
         reservedBootMillis: reservedBootMillis)]
}
func consumed(_ rows: [Row], stopped: Set<String> = [], boot: Int64?, lost: Bool = false) -> [String] {
    OffAppStopPlan.decide(pending: rows, nowMillis: now, stopped: stopped, bootMillis: boot, lossDetected: lost) { _ in false }.consumed
}
check(consumed(rangRow(reservedBootMillis: reservedBoot), boot: reservedBoot) == ["tm:rang"],
      "予約した時と起動時刻が同じなら、書き残しが無くても止めた扱い")
check(consumed(rangRow(reservedBootMillis: now - 3 * hour), boot: now - 4 * hour).isEmpty,
      "再起動のあと時計を戻して起動時刻が予約より前に見えても、予約した時の起動時刻と違えば止めた扱いにしない")
check(consumed(rangRow(reservedBootMillis: reservedBoot), boot: reservedBoot + 30_000) == ["tm:rang"]
      && consumed(rangRow(reservedBootMillis: reservedBoot), boot: reservedBoot - 30_000) == ["tm:rang"],
      "起動時刻の差がちょうど 30 秒なら同じ起動")
check(consumed(rangRow(reservedBootMillis: reservedBoot), boot: reservedBoot + 30_001).isEmpty
      && consumed(rangRow(reservedBootMillis: reservedBoot), boot: reservedBoot - 30_001).isEmpty,
      "起動時刻の差が 30 秒を 1 ms 超えたら別の起動")
check(consumed(rangRow(reservedBootMillis: nil), boot: reservedBoot) == ["tm:rang"],
      "起動時刻を持たない前の版の行は、予約した時刻で決める (更新の直後に鳴り直さない)")

// OS が予約を消した証拠 (#136)
check(consumed(rangRow(reservedBootMillis: reservedBoot), boot: reservedBoot, lost: true).isEmpty
      && consumed(rangRow(reservedBootMillis: nil), boot: reservedBoot, lost: true).isEmpty,
      "予約が消えた証拠がある回は、同じ起動でも止めた扱いにしない")
check(consumed(rangRow(reservedBootMillis: reservedBoot), stopped: ["tm:rang"], boot: reservedBoot, lost: true) == ["tm:rang"],
      "予約が消えた証拠がある回でも、書き残しのある行は止めた扱い")
func evidence(futureReserved: Bool, watchMissing: Bool = false, live: Bool = false) -> OffAppStopPlan.LossEvidence {
    OffAppStopPlan.lossEvidence(
        pending: rangRow(reservedBootMillis: reservedBoot)
            + [Row(id: "ev:next", triggerAtMillis: now + hour, wasReserved: futureReserved)],
        nowMillis: now, watchMissing: watchMissing) { live && $0 == "ev:next" }
}
check(evidence(futureReserved: true) == .init(watchMissing: false, lostFutureIds: ["ev:next"]) && evidence(futureReserved: true).detected,
      "先の予約が消えていれば証拠になる (鳴り終えた行は数えない)")
check(!evidence(futureReserved: false).detected, "予約していない先の行は証拠にしない")
check(!evidence(futureReserved: true, live: true).detected, "先の予約が残っていれば証拠にしない")
check(evidence(futureReserved: false, watchMissing: true).detected, "見張りが無ければ、先の予約が1件も無くても証拠になる")

if failures > 0 { print("\(failures) failed"); exit(1) }
print("all passed")
