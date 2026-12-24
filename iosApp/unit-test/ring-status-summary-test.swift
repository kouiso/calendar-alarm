import XCTest
@testable import iosApp

/// 鳴動の状態の1行の優先順 (#273)。Android と同じ 許可不足 → 全ミュート → 見逃し → 予約なし → 準備OK
final class RingStatusSummaryTests: XCTestCase {
    // NOTE: シミュレータの言語に左右されないよう、比べる文もアプリの訳の表から引く
    private let app = Bundle(for: Engine.self)
    private var allMutedLine: String { String(localized: "すべてのアラームをミュート中です。通知・タイマー・スヌーズ中のアラームは届きます", bundle: app) }
    private func missingLine(_ n: Int) -> String { String(localized: "許可が\(n)つ足りません。このままだと鳴らないことがあります", bundle: app) }
    private func missedLine(_ n: Int) -> String { String(localized: "直近24時間に鳴らせなかったアラームが\(n)件あります", bundle: app) }

    private func line(missing: Int = 0, missed: Int = 0, hasNext: Bool = true, allMuted: Bool = false) -> String {
        RingStatusSummary(missingPermissions: missing, recentMissed: missed, hasNextAlarm: hasNext, allMuted: allMuted).line
    }

    func testAllMutedComesAfterMissingPermission() {
        XCTAssertEqual(line(missing: 1, allMuted: true), missingLine(1))
        XCTAssertEqual(line(allMuted: true), allMutedLine)
    }

    func testAllMutedBeatsMissedAndNoAlarm() {
        XCTAssertEqual(line(missed: 2, allMuted: true), allMutedLine)
        XCTAssertEqual(line(hasNext: false, allMuted: true), allMutedLine)
    }

    func testNotMutedKeepsOldLines() {
        XCTAssertEqual(line(missing: 2, missed: 1), missingLine(2))
        XCTAssertEqual(line(missed: 3, hasNext: false), missedLine(3))
        XCTAssertEqual(line(hasNext: false), String(localized: "予約中のアラームはありません", bundle: app))
        XCTAssertEqual(line(), String(localized: "鳴る準備ができています", bundle: app))
    }
}

@MainActor
final class RingStatusEngineTests: XCTestCase {
    private var engine: Engine!
    private var fake: FakeScheduler!
    private var store: Store { engine.store }

    override func setUp() async throws {
        fake = FakeScheduler()
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("store-\(UUID().uuidString).json")
        engine = Engine(scheduler: fake, store: Store(fileURL: url), notifications: FakeNotificationCenter())
    }

    /// NOTE: 流した時刻が鳴る時刻の直後だと今すぐの予約に変わるので、必ず2日後の曜日にする
    private func weeklyAlarm() -> StandaloneAlarmDTO {
        let names = ["SUNDAY", "MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY"]
        let today = Calendar.current.component(.weekday, from: Date()) - 1
        return StandaloneAlarmDTO(hour: 7, minute: 0, daysOfWeek: [names[(today + 2) % 7]], repeatMode: "WEEKLY")
    }

    /// 全ミュートの1行が「スヌーズ中のアラームは届く」と言う根拠。ここが変わったら文も直す
    func testSnoozedAlarmStaysBookedWhileAllMuted() async throws {
        let id = store.upsertAlarm(weeklyAlarm())
        await engine.resync(reason: "test")
        let row = try XCTUnwrap(store.state.scheduled.values.first { $0.instance.standaloneAlarmId == id })
        await engine.snooze(row.instance, minutes: 7)?.value

        store.mutate { $0.muteAll = true }
        await engine.resync(reason: "mute all")

        XCTAssertEqual(store.state.scheduled.values.filter { $0.state == .pending }.map { $0.instance.snoozeSeq }, [1])
        XCTAssertTrue(fake.booked.values.contains { $0.inst.snoozeSeq == 1 })
    }

    /// 予約を断られて待機中のまま残った行だけの時に「鳴る準備ができています」と言わない
    func testRefusedRowIsNotTheNextAlarm() async throws {
        _ = store.upsertAlarm(weeklyAlarm())
        await engine.resync(reason: "test")
        XCTAssertEqual(store.state.nextBooked(after: Engine.nowMillis)?.triggerAtMillis,
                       fake.booked.values.map { $0.inst.triggerAtMillis }.min())

        fake.booked = [:]
        fake.failures = 100
        await engine.resync(reason: "test")

        XCTAssertTrue(store.state.scheduled.values.contains { $0.state == .pending })
        XCTAssertNil(store.state.nextBooked(after: Engine.nowMillis))
    }

    /// 時刻が変わった行の入れ直しを断られると、AlarmKit は前の予約も取り消している。前の時刻を「次に鳴る」と数えない
    func testRefusedTimeChangeForgetsTheOldBooking() async throws {
        let id = try await bookThenShiftTheTime()
        fake.failures = 100

        await engine.resync(reason: "time zone")

        XCTAssertNil(fake.booked[id])
        XCTAssertEqual(store.state.scheduled[id]?.state, .pending)
        XCTAssertNil(store.state.nextBooked(after: Engine.nowMillis))
    }

    /// 取り消す前に断られた時は前の予約が残って鳴るので、予約済みのまま数える
    func testRefusedBeforeCancelKeepsTheOldBooking() async throws {
        let id = try await bookThenShiftTheTime()
        fake.failures = 100
        fake.cancelBeforeFailing = false

        await engine.resync(reason: "time zone")

        XCTAssertNotNil(fake.booked[id])
        XCTAssertEqual(store.state.nextBooked(after: Engine.nowMillis)?.id, id)
    }

    /// 予約した後に、いちばん近い回の記録の時刻だけを1時間ずらす (時間帯の変更で id が同じまま時刻が変わるのと同じ形)
    private func bookThenShiftTheTime() async throws -> String {
        _ = store.upsertAlarm(weeklyAlarm())
        await engine.resync(reason: "test")
        let id = try XCTUnwrap(store.state.nextBooked(after: Engine.nowMillis)?.id)
        store.mutate {
            for key in $0.scheduled.keys where key != id { $0.scheduled[key] = nil }
            $0.scheduled[id]?.instance.triggerAtMillis += 3_600_000
        }
        return id
    }
}

/// 鳴動の状態の1行と全ミュートの帯の文言が英語でも出ること (#273)
final class RingStatusLocalizationTests: XCTestCase {
    private func english(_ key: String) throws -> String {
        let path = try XCTUnwrap(Bundle(for: Engine.self).path(forResource: "en", ofType: "lproj"), "英語の翻訳がアプリに入っていない")
        let en = try XCTUnwrap(Bundle(path: path))
        return en.localizedString(forKey: key, value: "__missing__", table: nil)
    }

    /// 単数と複数の選び方がシミュレータの言語で変わらないよう、英語の規則で差し込む
    private func english(_ key: String, _ n: Int) throws -> String {
        String(format: try english(key), locale: Locale(identifier: "en_US"), n)
    }

    func testStatusLinesHaveEnglish() throws {
        XCTAssertEqual(try english("すべてのアラームをミュート中です。通知・タイマー・スヌーズ中のアラームは届きます"),
                       "All alarms are muted. Notifications, timers and snoozed alarms still arrive")
        XCTAssertEqual(try english("予約中のアラームはありません"), "No alarms scheduled")
        XCTAssertEqual(try english("鳴る準備ができています"), "Ready to ring")
        XCTAssertEqual(try english("すべてのアラームをミュート中です"), "All alarms are muted")
        XCTAssertEqual(try english("解除"), "Unmute")
        XCTAssertEqual(try english("ミュート中"), "Muted")
    }

    func testCountLinesHaveEnglishPlural() throws {
        let missing = "許可が%lldつ足りません。このままだと鳴らないことがあります"
        XCTAssertEqual(try english(missing, 1), "1 permission is missing. Alarms may not ring")
        XCTAssertEqual(try english(missing, 2), "2 permissions are missing. Alarms may not ring")
        let missed = "直近24時間に鳴らせなかったアラームが%lld件あります"
        XCTAssertEqual(try english(missed, 1), "1 alarm could not ring in the last 24 hours")
        XCTAssertEqual(try english(missed, 2), "2 alarms could not ring in the last 24 hours")
    }
}
