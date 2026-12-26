import XCTest
@testable import iosApp

/// 次に鳴る日の判定と、保存した直後の知らせ (#281)。判定は shared の NextRingDay、文言は Android と同じ
final class NextRingDayTests: XCTestCase {
    private func tokyo() throws -> Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try XCTUnwrap(TimeZone(identifier: "Asia/Tokyo"))
        return calendar
    }

    private func millis(_ iso: String) throws -> Int64 {
        Int64(try XCTUnwrap(ISO8601DateFormatter().date(from: iso), iso).timeIntervalSince1970 * 1000)
    }

    private func label(_ trigger: String, now: String) throws -> NextRingDay.Label {
        NextRingDay.of(triggerAtMillis: try millis(trigger), nowMillis: try millis(now), calendar: try tokyo())
    }

    func testTodayTomorrowLater() throws {
        let now = "2026-11-14T22:00:00+09:00"
        XCTAssertEqual(try label("2026-11-14T23:00:00+09:00", now: now).kind, .today)
        XCTAssertEqual(try label("2026-11-15T07:00:00+09:00", now: now).kind, .tomorrow)
        let later = try label("2026-11-16T07:00:00+09:00", now: now)
        XCTAssertEqual(later.kind, .later)
        XCTAssertEqual(later.date(locale: Locale(identifier: "ja_JP")), "11/16(月)")
    }

    /// 日付の変わり目は端末のタイムゾーンで見る (UTC ではどちらも 11/14)
    func testUsesDeviceTimeZone() throws {
        XCTAssertEqual(try label("2026-11-15T00:10:00+09:00", now: "2026-11-14T23:30:00+09:00").kind, .tomorrow)
    }

    func testMonthAndDayAreGregorianByDefault() throws {
        let at = try millis("2026-11-15T12:00:00Z")
        let label = NextRingDay.of(triggerAtMillis: at, nowMillis: at)
        XCTAssertTrue(label.date(locale: Locale(identifier: "ja_JP@calendar=japanese")).hasPrefix("11/"))
    }

    /// 日と月の順は端末の地域に従う (#294)。取り違えると別の日に読める
    func testDateFollowsTheRegion() throws {
        let later = try label("2026-05-04T07:00:00+09:00", now: "2026-04-14T22:00:00+09:00")
        XCTAssertTrue(later.date(locale: Locale(identifier: "en_GB")).contains("04/05"), later.date(locale: Locale(identifier: "en_GB")))
        XCTAssertTrue(later.date(locale: Locale(identifier: "en_US")).contains("5/4"), later.date(locale: Locale(identifier: "en_US")))
    }

    func testPastWithinGraceIsToday() throws {
        XCTAssertEqual(try label("2026-11-14T23:59:00+09:00", now: "2026-11-15T00:05:00+09:00").kind, .today)
    }

    func testNoticeOrder() {
        let now: Int64 = 1_800_000_000_000
        XCTAssertEqual(AlarmSavedNotice.of(enabled: false, muteAll: true, nextTriggerAtMillis: nil, hasOccurrence: true, nowMillis: now), .off)
        XCTAssertEqual(AlarmSavedNotice.of(enabled: true, muteAll: true, nextTriggerAtMillis: now, hasOccurrence: true, nowMillis: now), .allMuted)
        XCTAssertEqual(AlarmSavedNotice.of(enabled: true, muteAll: false, nextTriggerAtMillis: nil, hasOccurrence: false, nowMillis: now), .noUpcoming)
        XCTAssertEqual(AlarmSavedNotice.of(enabled: true, muteAll: false, nextTriggerAtMillis: nil, hasOccurrence: true, nowMillis: now), .notBooked)
        XCTAssertEqual(AlarmSavedNotice.of(enabled: true, muteAll: false, nextTriggerAtMillis: now, hasOccurrence: true, nowMillis: now),
                       .rings(NextRingDay.of(triggerAtMillis: now, nowMillis: now)))
    }

    /// 数えるのは、そのアラームの、予約できた行だけ。鳴っている行は今回の保存で予約した回だけ
    func testNextTriggerCountsOnlyBookedRowsOfThisSave() {
        func rows(_ list: [(id: String, alarm: Int64, at: Int64, state: InstanceState, booked: Bool)]) -> [String: ScheduledRecord] {
            var out: [String: ScheduledRecord] = [:]
            for r in list {
                let inst = AlarmInstanceDTO(id: r.id, triggerAtMillis: r.at, title: "t", kind: "STANDALONE", standaloneAlarmId: r.alarm)
                out[r.id] = ScheduledRecord(instance: inst, state: r.state, alarmKitId: r.booked ? r.id : nil)
            }
            return out
        }
        func next(_ scheduled: [String: ScheduledRecord], bookedNow: Set<String> = [], unbooked: [Int64: Int64] = [:]) -> Int64? {
            AlarmSavedNotice.nextTriggerAt(alarmId: 1, in: scheduled,
                                           after: Engine.ResyncResult(bookedIds: bookedNow, firstUnbookedMillis: unbooked))
        }
        XCTAssertEqual(next(rows([("a", 1, 9_000, .pending, true), ("b", 1, 8_000, .pending, true),
                                  ("c", 2, 7_000, .pending, true)]), bookedNow: ["a", "c"]), 8_000)
        XCTAssertNil(next(rows([("a", 1, 9_000, .pending, false)])), "予約を断られた行を数えた")
        XCTAssertEqual(next(rows([("a", 1, 900, .fired, true), ("b", 1, 9_000, .pending, true)]), bookedNow: ["a", "b"]), 900,
                       "今回の保存で鳴り始めた回を数えていない")
        XCTAssertEqual(next(rows([("a", 1, 900, .fired, true), ("b", 1, 9_000, .pending, true)]), bookedNow: ["b"]), 9_000,
                       "前から鳴っている回を数えた")
        XCTAssertNil(next(rows([("a", 1, 900, .dismissed, true)]), bookedNow: ["a"]))

        let booked = rows([("a", 1, 9_000, .pending, true)])
        XCTAssertNil(AlarmSavedNotice.nextTriggerAt(alarmId: 1, in: booked, after: nil), "予約を直せなかったのに、前の予約を数えた")
        XCTAssertNil(next(booked, unbooked: [1: 8_000]), "もっと早い回が予約できていないのに、後の回を次と知らせた")
        XCTAssertEqual(next(booked, unbooked: [1: 9_500, 2: 8_000]), 9_000)
    }
}

/// 保存から知らせの時刻までを、偽物の予約で通す (#281)
@MainActor
final class AlarmSavedNoticeEngineTests: XCTestCase {
    private var engine: Engine!
    private var fake: FakeScheduler!

    override func setUp() async throws {
        fake = FakeScheduler()
        // 端末の保存データを上書きしないよう、一時ファイルの Store を渡す
        engine = Engine(scheduler: fake, store: Store(fileURL: FileManager.default.temporaryDirectory.appendingPathComponent("store-\(UUID().uuidString).json")),
                        notifications: FakeNotificationCenter())
        engine.store.mutate {
            $0.scheduled = [:]
            $0.standaloneAlarms = []
            $0.muteAll = false
        }
    }

    /// 編集画面の保存と同じ順で、保存して予約し直し、次に鳴る時刻を読む
    private func save(_ alarm: StandaloneAlarmDTO) async -> (id: Int64, next: Int64?) {
        let id = engine.store.upsertAlarm(alarm)
        let resync = await engine.resync(reason: "alarm save")
        return (id, AlarmSavedNotice.nextTriggerAt(alarmId: id, in: engine.store.state.scheduled, after: resync))
    }

    private func daily(id: Int64 = 0, at date: Date) throws -> StandaloneAlarmDTO {
        var daily = try alarm(id: id, at: date)
        daily.repeatMode = "WEEKLY"
        daily.daysOfWeek = ["SUNDAY", "MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY"]
        return daily
    }

    private func alarm(id: Int64 = 0, at date: Date, enabled: Bool = true) throws -> StandaloneAlarmDTO {
        let c = Calendar.current.dateComponents([.hour, .minute], from: date)
        return StandaloneAlarmDTO(id: id, enabled: enabled, hour: try XCTUnwrap(c.hour), minute: try XCTUnwrap(c.minute), repeatMode: "ONCE")
    }

    func testSavedAlarmReportsTheBookedTime() async throws {
        let at = Date().addingTimeInterval(2 * 3600)
        let saved = await save(try alarm(at: at))
        let next = try XCTUnwrap(saved.next)
        XCTAssertEqual(next, fake.booked.values.first?.inst.triggerAtMillis)
        XCTAssertEqual(next / 60_000, Int64(at.timeIntervalSince1970) / 60)

        let off = await save(try alarm(id: saved.id, at: at, enabled: false))
        XCTAssertEqual(off.id, saved.id)
        XCTAssertNil(off.next)
        XCTAssertFalse(engine.alarmIdsWithOccurrence.contains(off.id))
    }

    func testRefusedBookingIsNotReported() async throws {
        fake.failures = 100
        let at = Date().addingTimeInterval(2 * 3600)
        let refused = await save(try alarm(at: at))
        XCTAssertNil(refused.next)
        XCTAssertTrue(engine.alarmIdsWithOccurrence.contains(refused.id))

        fake.failures = 0
        let booked = await save(try alarm(id: refused.id, at: at))
        XCTAssertNotNil(booked.next)

        // OS から予約だけが消え、取り直しも断られた。記録は待機中のまま残る
        fake.booked = [:]
        fake.failures = 100
        let lost = await save(try alarm(id: refused.id, at: at))
        XCTAssertTrue(engine.store.state.scheduled.values.contains { $0.instance.standaloneAlarmId == lost.id && $0.state == .pending })
        XCTAssertNil(lost.next, "予約を断られた行を、鳴ると知らせた")
    }

    /// 保存の前に始まった resync は、保存の後にも前の版の回を予約する。それが鳴り始めていても、保存した時刻を知らせる
    func testRingBookedByAnOlderResyncIsNotReported() async throws {
        let id = engine.store.upsertAlarm(try daily(at: Date()))
        let edited = try daily(id: id, at: Date().addingTimeInterval(2 * 3600))
        var savedAt: Int64 = 0
        fake.duringSchedule = {
            savedAt = Engine.nowMillis
            _ = self.engine.store.upsertAlarm(edited)
        }
        await engine.resync(reason: "older")
        let old = try XCTUnwrap(engine.store.state.scheduled.values.min { $0.instance.triggerAtMillis < $1.instance.triggerAtMillis })
        XCTAssertGreaterThanOrEqual(try XCTUnwrap(old.reservedAtMillis), savedAt)
        engine.store.markState(old.instance.id, .fired)

        let resync = await engine.resync(reason: "alarm save")

        let next = try XCTUnwrap(AlarmSavedNotice.nextTriggerAt(alarmId: id, in: engine.store.state.scheduled, after: resync))
        XCTAssertNotEqual(next, old.instance.triggerAtMillis)
        XCTAssertEqual(next, engine.store.state.scheduled.values.filter { $0.state == .pending }.map { $0.instance.triggerAtMillis }.min())
    }

    /// 今回の保存で予約した回は、知らせを作る前に鳴り始めても、その時刻を知らせる
    func testRingBookedByThisSaveIsReportedAfterItStarts() async throws {
        for at in [Date(), Date().addingTimeInterval(2 * 3600)] {
            let id = engine.store.upsertAlarm(try alarm(at: at))
            let resync = await engine.resync(reason: "alarm save")
            let booked = try XCTUnwrap(engine.store.state.scheduled.values.first { $0.instance.standaloneAlarmId == id })
            engine.store.markState(booked.instance.id, .fired)
            XCTAssertEqual(AlarmSavedNotice.nextTriggerAt(alarmId: id, in: engine.store.state.scheduled, after: resync),
                           booked.instance.triggerAtMillis)
        }
    }

    /// 予約の計算に失敗した時は、前の版の予約が残っていても「○時に鳴ります」とも「鳴る日がない」とも言わない
    func testFailedResyncIsReportedAsNotBooked() async throws {
        let at = Date().addingTimeInterval(2 * 3600)
        let saved = await save(try alarm(at: at))
        XCTAssertNotNil(saved.next)

        XCTAssertEqual(AlarmSavedNotice.of(alarmId: saved.id, enabled: true, engine: engine, after: nil), .notBooked)
        XCTAssertEqual(AlarmSavedNotice.of(alarmId: 999, enabled: true, engine: engine, after: nil), .notBooked)
    }

    /// 60分以内の過去は猶予で今すぐ鳴る。Android と同じく、その時刻を返す
    func testJustPassedTimeIsReported() async throws {
        // NOTE: 今の分の0秒は必ず今日で、もう過ぎている。数分前にすると0時の直後だけ昨日になる
        let at = Date()
        let saved = await save(try alarm(at: at))
        XCTAssertEqual(try XCTUnwrap(saved.next) / 60_000, Int64(at.timeIntervalSince1970) / 60)
    }
}

/// 次に鳴る日と保存の知らせの文言が、日本語と英語で出ること (#281)
final class NextRingDayLocalizationTests: XCTestCase {
    private let app = Bundle(for: Engine.self)

    private func english(_ key: String) throws -> String {
        let path = try XCTUnwrap(app.path(forResource: "en", ofType: "lproj"), "英語の翻訳がアプリに入っていない")
        let en = try XCTUnwrap(Bundle(path: path))
        return en.localizedString(forKey: key, value: "__missing__", table: nil)
    }

    func testRowAndNoticeHaveEnglish() throws {
        XCTAssertEqual(String(format: try english("次 今日 %@"), "07:00"), "Next today 07:00")
        XCTAssertEqual(String(format: try english("次 明日 %@"), "07:00"), "Next tomorrow 07:00")
        XCTAssertEqual(String(format: try english("次 %@ %@"), "Sun, 11/15", "07:00"), "Next Sun, 11/15 07:00")
        XCTAssertEqual(String(format: try english("今日 %@ に鳴ります"), "07:00"), "Rings today at 07:00")
        XCTAssertEqual(String(format: try english("明日 %@ に鳴ります"), "07:00"), "Rings tomorrow at 07:00")
        XCTAssertEqual(String(format: try english("%@ %@ に鳴ります"), "Sun, 11/15", "07:00"), "Rings Sun, 11/15 at 07:00")
        XCTAssertEqual(try english("保存しました。このアラームはオフです"), "Saved. This alarm is off")
        XCTAssertEqual(try english("保存しました。すべてのアラームをミュート中なので鳴りません"),
                       "Saved. All alarms are muted, so it will not ring")
        XCTAssertEqual(try english("保存しました。まだ予約できていません"), "Saved. It is not scheduled yet")
        XCTAssertEqual(try english("保存しました。この先に鳴る日がありません"), "Saved. There is no upcoming ring")
    }

    /// 画面に出す文が、訳の表の鍵と同じ形で引けていること
    func testTextsUseTheTranslatedKeys() throws {
        let at = try XCTUnwrap(ISO8601DateFormatter().date(from: "2026-11-15T07:00:00Z"))
        func label(_ kind: NextRingDay.Kind) -> NextRingDay.Label {
            NextRingDay.Label(kind: kind, at: at, timeZone: .gmt)
        }
        let clock = DateText.clock(minuteOfDay: 7 * 60, .timePadded)
        let sunday = DateText.string(.ringDate, at, timeZone: .gmt)
        XCTAssertEqual(NextRingDay.rowText(label(.today)), String(localized: "次 今日 \(clock)", bundle: app))
        XCTAssertEqual(NextRingDay.rowText(label(.tomorrow)), String(localized: "次 明日 \(clock)", bundle: app))
        XCTAssertEqual(NextRingDay.rowText(label(.later)), String(localized: "次 \(sunday) \(clock)", bundle: app))
        XCTAssertEqual(AlarmSavedNotice.rings(label(.today)).text, String(localized: "今日 \(clock) に鳴ります", bundle: app))
        XCTAssertEqual(AlarmSavedNotice.rings(label(.tomorrow)).text, String(localized: "明日 \(clock) に鳴ります", bundle: app))
        XCTAssertEqual(AlarmSavedNotice.rings(label(.later)).text,
                       String(localized: "\(sunday) \(clock) に鳴ります", bundle: app))
        XCTAssertEqual(AlarmSavedNotice.notBooked.text, String(localized: "保存しました。まだ予約できていません", bundle: app))
        XCTAssertEqual(AlarmSavedNotice.off.text, String(localized: "保存しました。このアラームはオフです", bundle: app))
    }
}
