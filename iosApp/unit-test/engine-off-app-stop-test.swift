import XCTest
@testable import iosApp

/// AlarmKit の代わり。予約は覚えるだけで、一覧には覚えている予約だけを返す
private final class OffAppStopFakeScheduler: AlarmScheduler {
    var usesRealAlarms: Bool { true }
    var authorizationGranted: Bool { true }
    var authorizationUndetermined: Bool { false }
    func requestAuthorization() async {}

    /// OS に入っている予約 (instanceId)
    var booked: Set<String> = []
    /// schedule が呼ばれた順の instanceId
    var scheduledIds: [String] = []

    var refusesBooking = false
    /// 予約を渡している最中に起きる事
    var whileBooking: (@MainActor (String) async -> Void)?
    /// 取り消しが呼ばれた順の instanceId
    var cancelledIds: [String] = []

    func schedule(_ inst: AlarmInstanceDTO, sound: String?) async throws -> String? {
        if refusesBooking { throw SchedulerError.notAuthorized }
        await whileBooking?(inst.id)
        booked.insert(inst.id)
        scheduledIds.append(inst.id)
        return ReservationUUID.from(inst.id).uuidString
    }

    /// 見張りを取り消す直前に呼ばれる
    var beforeWatchCancel: (() -> Void)?

    func cancel(instanceId: String, reservationId: String?) async {
        if instanceId == ReservationWatch.instanceId {
            beforeWatchCancel?()
            if !watchCancelRefused { watch = .missing }
        }
        booked.remove(instanceId)
        cancelledIds.append(instanceId)
    }

    var liveReservationIdsIfReadable: Set<UUID>? { Set(booked.map(ReservationUUID.from)) }

    func hasReservation(instanceId: String) async -> Bool { booked.contains(instanceId) }

    /// 拾い直す行を調べている間に起きる事 (アプリが凍っている間に鳴って止められた) を再現する
    var whileListing: (() -> Void)?
    /// whileListing と同じ。Engine の操作 (タイマーの開始・停止) を挟む時に使う
    var whileListingAsync: (@MainActor () async -> Void)?

    func unreservedPendingIds(_ scheduled: [String: ScheduledRecord]) async -> Set<String>? {
        whileListing?()
        await whileListingAsync?()
        return ReservationGap.unreserved(scheduled) { booked.contains($0) }
    }

    /// 鳴動中・スヌーズ中の予約。空でも一覧は読めている
    /// nil は一覧を読めない時
    var observed: [UUID: ObservedAlarmState]? = [:]
    var observations = 0

    var observedStatesIfReadable: [UUID: ObservedAlarmState]? {
        observations += 1
        return observed
    }

    var watch: ReservationWatchState = .present
    /// 見張りを置き直した時刻 (呼ばれた順)
    var watchBookings: [Int64] = []
    var watchRefused = false
    /// 取り消しを断っても、本物と同じく何も返さない
    var watchCancelRefused = false
    /// 予約は成功と返るのに、一覧に載らない
    var watchVanishes = false

    var reservationWatchState: ReservationWatchState { watch }

    func bookReservationWatch(atMillis: Int64) async throws {
        // 本物と同じく、前の見張りを消してから入れ直す
        watch = .missing
        if watchRefused { throw SchedulerError.notAuthorized }
        watchBookings.append(atMillis)
        if !watchVanishes { watch = .present }
    }
}

/// #61: アプリが止まっている間に鳴って、停止ボタンで止めたアラームを、次の resync で鳴らし直さない。
/// 停止ボタンの intent を実際に走らせ、その書き残しを Engine.resync が読むところまで通す
@MainActor
final class EngineOffAppStopTests: XCTestCase {
    private var engine: Engine!
    private var fake: OffAppStopFakeScheduler!
    private var storeURL: URL!

    override func setUp() async throws {
        fake = OffAppStopFakeScheduler()
        // 保存を失敗させる試験のため、書き込み権限を外せる専用のディレクトリに置く
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("offapp-store-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        storeURL = dir.appendingPathComponent("store.json")
        // 端末の保存データを上書きしないよう、一時ファイルの Store を渡す
        engine = Engine(scheduler: fake, store: Store(fileURL: storeURL))
        engine.store.mutate {
            $0.scheduled = [:]
            $0.standaloneAlarms = []
        }
        UserDefaults.standard.removeObject(forKey: OffAppStopLog.key)
        // 既定では起動時刻を使わない (書き残しだけで決める経路を単独で確かめるため)
        engine.bootMillis = nil
    }

    override func tearDown() async throws {
        UserDefaults.standard.removeObject(forKey: OffAppStopLog.key)
        let dir = storeURL.deletingLastPathComponent()
        try? FileManager.default.setAttributes([.posixPermissions: 0o755], ofItemAtPath: dir.path)
        try? FileManager.default.removeItem(at: dir)
    }

    /// AlarmKit に予約済みで、もう鳴り終わって一覧から消えた行を置く (アプリが見ていない間に鳴った後の状態)。
    /// 題名に id を入れ、どの監査行もこの行を指せるようにする
    private func placeRungRow(minutesAgo: Int, timer: Bool = false) -> String {
        // タイマーは展開で作り直せないので、resync が記録から持ち越す。取り直しが実際に予約まで届くかを見るのに使う
        let id = "\(timer ? "tm" : "sa"):offapp-test-\(UUID().uuidString.lowercased())"
        let inst = AlarmInstanceDTO(id: id, triggerAtMillis: Engine.nowMillis - Int64(minutesAgo) * 60_000,
                                    title: id, kind: timer ? "TIMER" : "STANDALONE")
        engine.store.putScheduled(ScheduledRecord(instance: inst, state: .pending,
                                                  alarmKitId: ReservationUUID.from(id).uuidString))
        return id
    }

    private func audited(_ type: String, _ id: String) -> Bool {
        engine.store.state.audit.contains { $0.type == type && $0.detail.contains(id) }
    }

    private func pressStop(_ id: String) async throws {
        guard #available(iOS 26.0, *) else { throw XCTSkip("AlarmKit の停止 intent は iOS 26 から") }
        _ = try await AlarmStopIntent(instanceId: id).perform()
        XCTAssertNotNil(OffAppStopLog().entries[id], "停止 intent が書き残していない")
    }

    private func assertDismissedOnly(_ id: String, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertEqual(engine.store.state.scheduled[id]?.state, .dismissed, "止めた行が停止済みになっていない",
                       file: file, line: line)
        XCTAssertTrue(audited("DISMISS_OFFAPP", id), "DISMISS_OFFAPP が無い", file: file, line: line)
        XCTAssertFalse(audited("RECOVER", id), "止めたのに拾い直した (鳴り直す)", file: file, line: line)
        XCTAssertFalse(audited("MISSED", id), "止めたのに見逃し通知を出した", file: file, line: line)
        XCTAssertFalse(fake.scheduledIds.contains(id), "止めたのに OS へ予約し直した", file: file, line: line)
        XCTAssertNil(OffAppStopLog().entries[id], "使った書き残しが残っている", file: file, line: line)
    }

    /// 1時間を過ぎてから開いても、見逃し判定より先に停止済みにする
    func testStopWhileAwayIsDismissedAfterGrace() async throws {
        let id = placeRungRow(minutesAgo: 120)
        try await pressStop(id)

        await engine.resync(reason: "test")

        assertDismissedOnly(id)
    }

    /// 1時間以内に開いても、予約喪失として拾い直さない
    func testStopWhileAwayIsDismissedWithinGrace() async throws {
        let id = placeRungRow(minutesAgo: 10)
        try await pressStop(id)

        await engine.resync(reason: "test")

        assertDismissedOnly(id)
    }

    /// タイマーは resync が毎回記録から持ち越すので、止めた証拠が効かないと一番先に鳴り直す行になる
    func testStoppedTimerIsNotRungAgain() async throws {
        let id = placeRungRow(minutesAgo: 10, timer: true)
        try await pressStop(id)

        await engine.resync(reason: "test")

        assertDismissedOnly(id)
    }

    /// 書き残しが無ければ止めた扱いにしない。1時間を過ぎていれば従来どおり見逃し
    func testWithoutStopRecordAfterGraceIsMissed() async throws {
        let id = placeRungRow(minutesAgo: 120)

        await engine.resync(reason: "test")

        XCTAssertEqual(engine.store.state.scheduled[id]?.state, .missed)
        XCTAssertTrue(audited("MISSED", id))
        XCTAssertFalse(audited("DISMISS_OFFAPP", id))
    }

    /// 書き残しが無ければ止めた扱いにしない。1時間以内なら従来どおり予約喪失として拾い直す
    func testWithoutStopRecordWithinGraceIsRecovered() async throws {
        let id = placeRungRow(minutesAgo: 10, timer: true)

        await engine.resync(reason: "test")

        XCTAssertTrue(audited("RECOVER", id))
        XCTAssertFalse(audited("DISMISS_OFFAPP", id))
        // 拾い直した行は実際に予約し直されて鳴る。監査の文言だけでなく、予約が入ったことを見る
        XCTAssertTrue(fake.scheduledIds.contains(id), "拾い直したのに予約し直していない (鳴らない)")
        XCTAssertEqual(engine.store.state.scheduled[id]?.state, .pending)
    }

    /// #118: 実機 (iOS 26.5.2) のロック画面スライド停止では書き残しが付かず、開き直すと鳴り直した。
    /// 書き残しが無くても、鳴る前から起動し続けていて予約だけ消えた行は止めた扱いにし、鳴り直さない (実機と同じタイマー行)
    func testStopWithoutRecordAfterContinuousUptimeIsNotRungAgain() async throws {
        let id = placeRungRow(minutesAgo: 1, timer: true)
        engine.bootMillis = Engine.nowMillis - 24 * 3_600_000

        await engine.resync(reason: "test")

        XCTAssertNil(OffAppStopLog().entries[id])
        XCTAssertEqual(engine.store.state.scheduled[id]?.state, .dismissed, "起動し続けた端末で消えた行が停止済みになっていない")
        XCTAssertTrue(audited("DISMISS_OFFAPP", id))
        XCTAssertFalse(audited("RECOVER", id), "止めたのに拾い直した (鳴り直す)")
        XCTAssertFalse(audited("MISSED", id))
        XCTAssertFalse(fake.scheduledIds.contains(id), "止めたのに OS へ予約し直した")
    }

    /// 設定の「最近の鳴動」は監査の題名と鳴る時刻から名前を出す。止めた扱いにした監査がそれを持たないと、名前が空になる
    func testOffAppDismissCarriesTitleAndTriggerInRingHistory() async throws {
        let id = placeRungRow(minutesAgo: 10)
        let trigger = try XCTUnwrap(engine.store.state.scheduled[id]?.instance.triggerAtMillis)
        try await pressStop(id)

        await engine.resync(reason: "test")

        let entry = engine.store.state.ringHistory.last { $0.type == "DISMISS_OFFAPP" && $0.instanceId == id }
        XCTAssertEqual(entry?.title, id, "最近の鳴動に載る題名が空")
        XCTAssertEqual(entry?.triggerAtMillis, trigger, "最近の鳴動に載る鳴る時刻が違う")
    }

    /// 同じ UUID で予約し直した行は、予約した時刻を押し直す。前の時刻のままだと、予約し直す前に起きた再起動を
    /// またいだ行が「起動し続けた」扱いになり、止めた扱いにされて鳴らず通知も出ない
    func testRebookingSameReservationRestampsReservedTime() async throws {
        let id = placeRungRow(minutesAgo: 1, timer: true)
        let old = Engine.nowMillis - 2 * 3_600_000
        let now = Engine.nowMillis
        let rec = try XCTUnwrap(engine.store.state.scheduled[id])
        engine.store.reservedClockMillis = { old }
        engine.store.putScheduled(rec, reserved: true)
        XCTAssertEqual(engine.store.state.scheduled[id]?.reservedAtMillis, old)

        engine.store.reservedClockMillis = { now }
        engine.store.putScheduled(rec, reserved: true)

        XCTAssertEqual(engine.store.state.scheduled[id]?.reservedAtMillis, now, "同じ UUID の予約し直しで時刻が前のまま")
        // 予約を入れ直したのではない更新 (状態だけの書き戻し) は、前の時刻を引き継ぐ
        engine.store.reservedClockMillis = { now + 1_000 }
        engine.store.putScheduled(rec)
        XCTAssertEqual(engine.store.state.scheduled[id]?.reservedAtMillis, now, "状態だけの更新で時刻を押し直した")
    }

    /// Store 単体ではなく Engine の入れ直し (既定音の変更) を通して、同じ UUID の予約し直しで予約した時刻が押し直されること。
    /// Engine の putScheduled から `reserved:` が落ちても Store の試験は通るので、配線そのものをここで見る
    func testSoundChangeRebookRestampsReservedTimeThroughEngine() async throws {
        let id = "sa:offapp-sound-\(UUID().uuidString.lowercased())"
        let inst = AlarmInstanceDTO(id: id, triggerAtMillis: Engine.nowMillis + 3_600_000, title: id, kind: "STANDALONE")
        let uuid = ReservationUUID.from(id).uuidString
        let old = Engine.nowMillis - 2 * 3_600_000
        engine.store.reservedClockMillis = { old }
        // 前の音 (old-sound.caf) で入った予約。いまの既定音と違うので入れ直しの対象になる
        engine.store.putScheduled(ScheduledRecord(instance: inst, state: .pending, alarmKitId: uuid, soundFile: "old-sound.caf"))
        XCTAssertEqual(engine.store.state.scheduled[id]?.reservedAtMillis, old, "試験の前提: 古い時刻が押されている")

        let now = Engine.nowMillis
        engine.store.reservedClockMillis = { now }
        await engine.rescheduleForSoundChange()

        XCTAssertTrue(fake.scheduledIds.contains(id), "試験の前提: 入れ直しが OS の予約まで届いている")
        XCTAssertEqual(engine.store.state.scheduled[id]?.alarmKitId, uuid, "試験の前提: 同じ UUID での予約し直し")
        XCTAssertEqual(engine.store.state.scheduled[id]?.reservedAtMillis, now, "Engine の入れ直しで予約した時刻が前のまま")
        XCTAssertNotNil(engine.store.state.reservationWatchRingsAtMillis, "入れ直した予約に見張りが付いていない")
    }

    /// 同じ行でも、予約を入れたあとに再起動していれば予約が OS に消された可能性があるので、従来どおり拾い直す (#118 の P2)。
    /// 判定を「鳴る時刻」との比較に戻すと、予約後・鳴る前の再起動で消えた行が止めた扱いになり、鳴らず通知も出ない
    func testRebootBetweenBookingAndTriggerStillRecovers() async throws {
        // 2時間前に予約し、1時間前に再起動し、1分前が鳴る時刻。鳴る時刻との比較だと 1時間前 <= 1分前 で止めた扱いになってしまう
        engine.store.reservedClockMillis = { Engine.nowMillis - 2 * 3_600_000 }
        let id = placeRungRow(minutesAgo: 1, timer: true)
        engine.store.reservedClockMillis = { Engine.nowMillis }
        XCTAssertNotNil(engine.store.state.scheduled[id]?.reservedAtMillis, "予約した時刻が押されていない")
        engine.bootMillis = Engine.nowMillis - 3_600_000

        await engine.resync(reason: "test")

        XCTAssertTrue(audited("RECOVER", id))
        XCTAssertFalse(audited("DISMISS_OFFAPP", id), "予約後に再起動した行を止めた扱いにした (鳴らず通知も出ない)")
        XCTAssertTrue(fake.scheduledIds.contains(id))
    }

    /// 停止済みの保存がディスクに載らないまま落ちても、止めた証拠 (書き残し) は残る。
    /// 消すと、次の起動で PENDING に戻った行が証拠を失って拾い直され、止めたのに鳴り直す (#61)
    func testStopRecordSurvivesWhenDismissedStateIsNotPersisted() async throws {
        let id = placeRungRow(minutesAgo: 10)
        try await pressStop(id)
        // PENDING の行をディスクへ流しきってから、書き込みだけを失敗させる
        XCTAssertEqual(engine.store.savedState()?.scheduled[id]?.state, .pending)
        let dir = storeURL.deletingLastPathComponent()
        try FileManager.default.setAttributes([.posixPermissions: 0o555], ofItemAtPath: dir.path)

        await engine.resync(reason: "test")

        XCTAssertEqual(engine.store.state.scheduled[id]?.state, .dismissed, "メモリ上は停止済みになる")
        XCTAssertEqual(engine.store.savedState()?.scheduled[id]?.state, .pending, "試験の前提: 保存は失敗している")
        XCTAssertNotNil(OffAppStopLog().entries[id], "保存が済んでいないのに書き残しを消した")

        // 保存が失敗し続ける間にもう一度 resync しても、書き残しは残る。
        // 2 回目はその行がもう PENDING ではなく、止めた行として数えないと消してしまう
        await engine.resync(reason: "test again")
        XCTAssertEqual(engine.store.savedState()?.scheduled[id]?.state, .pending, "試験の前提: 保存はまだ失敗している")
        XCTAssertNotNil(OffAppStopLog().entries[id], "2 回目の resync で、ディスクに載っていない行の書き残しを消した")

        // アプリが落ちて起動し直した状態: ディスクの PENDING 行を読み、書き残しだけが頼り
        try FileManager.default.setAttributes([.posixPermissions: 0o755], ofItemAtPath: dir.path)
        let relaunched = Engine(scheduler: fake, store: Store(fileURL: storeURL))
        XCTAssertEqual(relaunched.store.state.scheduled[id]?.state, .pending)

        await relaunched.resync(reason: "test")

        let audit = relaunched.store.state.audit
        XCTAssertEqual(relaunched.store.state.scheduled[id]?.state, .dismissed, "起動し直した後に止めた行が停止済みにならない")
        XCTAssertTrue(audit.contains { $0.type == "DISMISS_OFFAPP" && $0.detail.contains(id) })
        XCTAssertFalse(audit.contains { $0.type == "RECOVER" && $0.detail.contains(id) }, "止めたのに拾い直した (鳴り直す)")
        XCTAssertFalse(fake.scheduledIds.contains(id), "止めたのに OS へ予約し直した")
        XCTAssertNil(OffAppStopLog().entries[id], "保存が済んだ後の書き残しが残っている")
    }

    /// #136: 書き残しが無いまま予約だけ消えた行 (via=boot) だけが「アプリの外で止めた扱いにした回数」に載る。
    /// 停止ボタンの書き残しで止めた行 (via=intent) は載らない。OS が予約を捨てた疑いと、人が止めたのを分けるため
    func testBootInferredDismissalIsCountedSeparatelyFromIntent() async throws {
        let bootId = placeRungRow(minutesAgo: 1, timer: true)
        engine.bootMillis = Engine.nowMillis - 24 * 3_600_000
        let intentId = placeRungRow(minutesAgo: 1)
        try await pressStop(intentId)

        await engine.resync(reason: "test")

        XCTAssertEqual(engine.store.state.scheduled[bootId]?.state, .dismissed)
        XCTAssertEqual(engine.store.state.scheduled[intentId]?.state, .dismissed)
        XCTAssertEqual(engine.store.state.offAppBootDismissedCount, 1, "via=boot だけが累計に載る")

        // 停止済みの行はもう拾われないので、もう一度 resync しても二重に数えない
        await engine.resync(reason: "test")
        XCTAssertEqual(engine.store.state.offAppBootDismissedCount, 1)
    }

    // MARK: - 予約が消えた証拠と起動時刻 (#136)

    private var hour: Int64 { 3_600_000 }

    private func auditDetail(_ type: String) -> String? {
        engine.store.state.audit.last { $0.type == type }?.detail
    }

    private func assertRecovered(_ id: String, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(audited("RECOVER", id), "拾い直していない", file: file, line: line)
        XCTAssertFalse(audited("DISMISS_OFFAPP", id), "鳴っていない行を止めた扱いにした", file: file, line: line)
        XCTAssertTrue(fake.scheduledIds.contains(id), "OS へ予約し直していない", file: file, line: line)
    }

    /// 1時間後に鳴るタイマー。[booked] が false なら、記録では予約済みなのに OS に無い
    private func placeFutureRow(booked: Bool) -> String {
        let id = "tm:offapp-future-\(UUID().uuidString.lowercased())"
        let inst = AlarmInstanceDTO(id: id, triggerAtMillis: Engine.nowMillis + hour, title: id, kind: "TIMER")
        engine.store.putScheduled(ScheduledRecord(instance: inst, state: .pending,
                                                  alarmKitId: ReservationUUID.from(id).uuidString))
        if booked { fake.booked.insert(id) }
        return id
    }

    func testPutScheduledStampsBootTimeWithReservation() throws {
        engine.bootMillis = 111
        let id = placeRungRow(minutesAgo: 1)
        var rec = try XCTUnwrap(engine.store.state.scheduled[id])
        XCTAssertEqual(rec.reservedBootMillis, 111)

        engine.bootMillis = 222
        engine.store.putScheduled(rec)
        XCTAssertEqual(engine.store.state.scheduled[id]?.reservedBootMillis, 111, "予約を入れ直していない更新で押し直した")
        engine.store.putScheduled(rec, reserved: true)
        XCTAssertEqual(engine.store.state.scheduled[id]?.reservedBootMillis, 222)

        rec.alarmKitId = nil
        engine.store.putScheduled(rec)
        XCTAssertNil(engine.store.state.scheduled[id]?.reservedBootMillis)
    }

    /// 前の版の保存データには新しい項目が無い。読めずに全部初期化されると、アラームが丸ごと消える
    func testSavedDataFromThePreviousVersionLoadsWithoutTheNewFields() throws {
        let json = #"""
        {"defaultMinutesBefore":7,"scheduled":{"tm:1":{"instance":{"id":"tm:1","triggerAtMillis":5,"title":"t","kind":"TIMER",
        "snoozeMinutes":10,"minutesBefore":0,"snoozeSeq":0,"delivery":"ALARM","muteUntilUnlock":false},
        "state":"PENDING","alarmKitId":"x","reservedAtMillis":3}}}
        """#
        let state = try JSONDecoder().decode(Store.Persisted.self, from: Data(json.utf8))
        XCTAssertEqual(state.defaultMinutesBefore, 7)
        XCTAssertEqual(state.scheduled["tm:1"]?.reservedAtMillis, 3)
        XCTAssertNil(state.scheduled["tm:1"]?.reservedBootMillis)
        XCTAssertNil(state.reservationWatchRingsAtMillis)
    }

    func testWatchTimeSurvivesSaveAndLoad() throws {
        engine.store.setReservationWatch(ringsAtMillis: 123)
        XCTAssertEqual(engine.store.savedState()?.reservationWatchRingsAtMillis, 123)
    }

    /// 再起動のあと時計を戻すと、起動時刻が予約した時刻より前に見える
    func testClockSetBackAfterRebootIsNotTreatedAsStopped() async throws {
        engine.bootMillis = Engine.nowMillis - 3 * hour
        let id = placeRungRow(minutesAgo: 1, timer: true)
        engine.bootMillis = Engine.nowMillis - 4 * hour

        await engine.resync(reason: "test")

        assertRecovered(id)
    }

    func testSameBootSessionStillDismissesWithoutStopRecord() async throws {
        engine.bootMillis = Engine.nowMillis - 24 * hour
        let id = placeRungRow(minutesAgo: 1, timer: true)
        XCTAssertNotNil(engine.store.state.scheduled[id]?.reservedBootMillis)

        await engine.resync(reason: "test")

        assertDismissedOnly(id)
        XCTAssertEqual(auditDetail("DISMISS_OFFAPP")?.hasSuffix("via=boot"), true)
    }

    /// 端末の時計を変えると起動時刻も動く。その後の resync で予約が残っているのを見ていれば、鳴って止めた行は鳴り直さない
    func testStoppedAlarmIsNotRungAgainAfterAClockChange() async throws {
        engine.store.reservedClockMillis = { Engine.nowMillis - 2 * 3_600_000 }
        engine.bootMillis = Engine.nowMillis - 24 * hour
        let id = placeFutureRow(booked: true)
        let bootAfterClockChange = Engine.nowMillis - hour
        engine.bootMillis = bootAfterClockChange
        await engine.resync(reason: "time change")
        XCTAssertEqual(engine.store.state.scheduled[id]?.reservedBootMillis, bootAfterClockChange)

        engine.store.mutate { $0.scheduled[id]?.instance.triggerAtMillis = Engine.nowMillis - 60_000 }
        fake.booked.remove(id)
        await engine.resync(reason: "test")

        assertDismissedOnly(id)
    }

    func testMissingWatchBlocksBootInference() async throws {
        engine.bootMillis = Engine.nowMillis - 24 * hour
        let id = placeRungRow(minutesAgo: 1, timer: true)
        engine.store.setReservationWatch(ringsAtMillis: Engine.nowMillis + 179 * 24 * hour)
        fake.watch = .missing

        await engine.resync(reason: "test")

        assertRecovered(id)
        XCTAssertEqual(auditDetail("RESERVATION_LOST"), "見張り=無し 先の予約=0件")
        XCTAssertNotNil(auditDetail("WATCH_BOOK"))
        XCTAssertEqual(fake.watch, .present)
    }

    /// 証拠がある回でも、停止ボタンで止めた行は鳴り直さない
    func testStopRecordWinsOverMissingWatch() async throws {
        engine.bootMillis = Engine.nowMillis - 24 * hour
        let id = placeRungRow(minutesAgo: 1, timer: true)
        engine.store.setReservationWatch(ringsAtMillis: Engine.nowMillis + 179 * 24 * hour)
        fake.watch = .missing
        try await pressStop(id)

        await engine.resync(reason: "test")

        assertDismissedOnly(id)
        XCTAssertNotNil(auditDetail("RESERVATION_LOST"))
    }

    func testLostFutureReservationBlocksBootInference() async throws {
        engine.bootMillis = Engine.nowMillis - 24 * hour
        let id = placeRungRow(minutesAgo: 1, timer: true)
        let future = placeFutureRow(booked: false)

        await engine.resync(reason: "test")

        assertRecovered(id)
        XCTAssertEqual(auditDetail("RESERVATION_LOST"), "見張り=有り 先の予約=1件")
        XCTAssertTrue(fake.booked.contains(future))
    }

    /// 前の版から上げた直後は見張りがまだ無い。「消えた」と取り違えると、止めたアラームが鳴り直す
    func testFirstWatchBookingIsNotLoss() async throws {
        engine.bootMillis = Engine.nowMillis - 24 * hour
        let id = placeRungRow(minutesAgo: 1, timer: true)
        // 前の版の行の形
        engine.store.mutate { $0.scheduled[id]?.reservedBootMillis = nil }
        _ = placeFutureRow(booked: true)
        fake.watch = .missing

        await engine.resync(reason: "test")

        assertDismissedOnly(id)
        XCTAssertNil(auditDetail("RESERVATION_LOST"))
        XCTAssertNotNil(auditDetail("WATCH_BOOK"))
        XCTAssertNotNil(engine.store.state.reservationWatchRingsAtMillis)
    }

    /// 見張りを置けない端末で、置けなかった事を「OS が消した」と数えない
    func testRefusedWatchBookingIsNotLossOnTheNextResync() async throws {
        engine.bootMillis = Engine.nowMillis - 24 * hour
        engine.store.setReservationWatch(ringsAtMillis: Engine.nowMillis + 89 * 24 * hour)
        _ = placeFutureRow(booked: true)
        fake.watchRefused = true
        await engine.resync(reason: "test")
        XCTAssertNil(engine.store.state.reservationWatchRingsAtMillis)
        XCTAssertEqual(fake.watch, .missing)

        let id = placeRungRow(minutesAgo: 1, timer: true)
        await engine.resync(reason: "test")

        assertDismissedOnly(id)
        XCTAssertNil(auditDetail("RESERVATION_LOST"))
        XCTAssertEqual(engine.store.state.audit.filter { $0.type == "WATCH_BOOK_ERR" }.count, 1)
    }

    /// 予約が成功と返っても一覧に無ければ、置けなかったのと同じ。記録すると、次から毎回「OS が消した」と数える
    func testWatchThatIsNotListedAfterBookingIsNotRecorded() async throws {
        engine.bootMillis = Engine.nowMillis - 24 * hour
        _ = placeFutureRow(booked: true)
        fake.watch = .missing
        fake.watchVanishes = true
        await engine.resync(reason: "test")
        XCTAssertEqual(fake.watchBookings.count, 1)
        XCTAssertNil(engine.store.state.reservationWatchRingsAtMillis)
        XCTAssertNotNil(auditDetail("WATCH_BOOK_ERR"))
        XCTAssertNil(auditDetail("WATCH_BOOK"))

        let id = placeRungRow(minutesAgo: 1, timer: true)
        await engine.resync(reason: "test")

        assertDismissedOnly(id)
        XCTAssertNil(auditDetail("RESERVATION_LOST"))
    }

    /// アラームを1つも使っていない端末で、見張りだけが180日後に鳴らない
    func testWatchIsNotPlacedWithoutAnyReservation() async throws {
        fake.watch = .missing

        await engine.resync(reason: "test")

        XCTAssertEqual(fake.watchBookings, [])
        XCTAssertNil(engine.store.state.reservationWatchRingsAtMillis)
    }

    /// 最後の予約が無くなったら見張りも外す。外した事を、次の resync で「OS が消した」と数えない
    func testWatchIsRemovedWithTheLastReservationAndIsNotLoss() async throws {
        engine.bootMillis = Engine.nowMillis - 24 * hour
        engine.store.setReservationWatch(ringsAtMillis: Engine.nowMillis + 179 * 24 * hour)
        var savedAtCancel: [Int64?] = []
        fake.beforeWatchCancel = { [unowned self] in
            savedAtCancel.append(self.engine.store.savedState()?.reservationWatchRingsAtMillis)
        }

        await engine.resync(reason: "test")

        XCTAssertEqual(savedAtCancel, [nil], "ディスクの記録を空にする前に見張りを外した")
        XCTAssertEqual(fake.watch, .missing)
        XCTAssertNotNil(auditDetail("WATCH_CANCEL"))

        let id = placeRungRow(minutesAgo: 1, timer: true)
        await engine.resync(reason: "test")

        assertDismissedOnly(id)
        XCTAssertNil(auditDetail("RESERVATION_LOST"))
    }

    /// 記録を空にした事を保存できない間に見張りを外すと、起動し直した時に「OS が消した」と取り違える
    func testWatchStaysWhileItsClearedRecordCannotBeSaved() async throws {
        let ringsAt = Engine.nowMillis + 179 * 24 * hour
        engine.store.setReservationWatch(ringsAtMillis: ringsAt)
        XCTAssertEqual(engine.store.savedState()?.reservationWatchRingsAtMillis, ringsAt)
        let dir = storeURL.deletingLastPathComponent()
        try FileManager.default.setAttributes([.posixPermissions: 0o555], ofItemAtPath: dir.path)

        await engine.resync(reason: "test")

        XCTAssertEqual(engine.store.savedState()?.reservationWatchRingsAtMillis, ringsAt, "試験の前提: 保存は失敗している")
        XCTAssertEqual(fake.watch, .present)
        XCTAssertEqual(engine.store.state.reservationWatchRingsAtMillis, ringsAt, "残した見張りの記録を失った")
    }

    /// 見張りがもう無いのに記録を戻すと、保存できない間の resync が毎回「OS が消した」と数え、止めたアラームが鳴り直す
    func testVanishedWatchIsCountedAsLossOnlyOnceWhileSavingFails() async throws {
        engine.bootMillis = Engine.nowMillis - 24 * hour
        engine.store.setReservationWatch(ringsAtMillis: Engine.nowMillis + 179 * 24 * hour)
        engine.store.flush()
        try FileManager.default.setAttributes([.posixPermissions: 0o555], ofItemAtPath: storeURL.deletingLastPathComponent().path)
        fake.watch = .missing
        await engine.resync(reason: "test")
        XCTAssertNotNil(auditDetail("RESERVATION_LOST"))

        let id = placeRungRow(minutesAgo: 1, timer: true)
        await engine.resync(reason: "test")

        assertDismissedOnly(id)
    }

    /// 外せなかった見張りを「外した」と記録せず、次の resync でまた外す
    func testRefusedWatchRemovalIsReportedAndRetried() async throws {
        engine.store.setReservationWatch(ringsAtMillis: Engine.nowMillis + 179 * 24 * hour)
        fake.watchCancelRefused = true
        await engine.resync(reason: "test")
        await engine.resync(reason: "test")
        XCTAssertNil(auditDetail("WATCH_CANCEL"))
        XCTAssertEqual(engine.store.state.audit.filter { $0.type == "WATCH_CANCEL_ERR" }.count, 1)

        fake.watchCancelRefused = false
        await engine.resync(reason: "test")
        XCTAssertNotNil(auditDetail("WATCH_CANCEL"))
        XCTAssertEqual(fake.watch, .missing)
    }

    /// 最後の予約を取り消した後にアプリを開かなくても、見張りだけが残って鳴らない
    func testCancellingTheLastReservationRemovesTheWatch() async throws {
        engine.store.setReservationWatch(ringsAtMillis: Engine.nowMillis + 179 * 24 * hour)
        let first = placeFutureRow(booked: true)
        let last = placeFutureRow(booked: true)

        await engine.cancelInstance(first)
        XCTAssertEqual(fake.watch, .present, "まだ守る予約がある")
        await engine.cancelInstance(last)

        XCTAssertEqual(fake.watch, .missing)
        XCTAssertNil(engine.store.state.reservationWatchRingsAtMillis)
    }

    func testStoppingTheLastAlarmRemovesTheWatch() async throws {
        // 鳴動画面で止めた時
        engine.store.setReservationWatch(ringsAtMillis: Engine.nowMillis + 179 * 24 * hour)
        let id = placeRungRow(minutesAgo: 0, timer: true)
        engine.store.markState(id, .fired)
        engine.dismiss(try XCTUnwrap(engine.store.state.scheduled[id]?.instance))
        try await waitForWatchRemoval()

        // OS の画面で止めたのを見つけた時
        fake.watch = .present
        engine.store.setReservationWatch(ringsAtMillis: Engine.nowMillis + 179 * 24 * hour)
        engine.store.markState(id, .fired)
        engine.store.flush()
        var locked = true
        let store = Store(fileURL: storeURL) { url in
            if locked { throw CocoaError(.fileReadNoPermission) }
            return try Data(contentsOf: url)
        }
        let waking = Engine(scheduler: fake, store: store)
        locked = false
        store.loadIfUnread()
        try await waitForWatchRemoval()
        XCTAssertEqual(waking.store.state.scheduled[id]?.state, .dismissed)
    }

    private func waitForWatchRemoval(file: StaticString = #filePath, line: UInt = #line) async throws {
        let deadline = Date().addingTimeInterval(5)
        while fake.watch != .missing, Date() < deadline { try await Task.sleep(nanoseconds: 20_000_000) }
        XCTAssertEqual(fake.watch, .missing, "見張りが残っている", file: file, line: line)
    }

    /// 見張りが外れた後、resync を通らずに入れた予約にも見張りを付ける
    func testReservationsMadeOutsideResyncGetAWatch() async throws {
        let paths: [(name: String, book: @MainActor () async -> Void)] = [
            ("timer", { [self] in _ = await engine.scheduleTimer(durationMillis: hour, label: "test") }),
            ("snooze", { [self] in
                let id = placeRungRow(minutesAgo: 0, timer: true)
                engine.store.markState(id, .fired)
                if let inst = engine.store.state.scheduled[id]?.instance { engine.snooze(inst, minutes: 5) }
            }),
            ("stop confirm", { [self] in
                engine.store.mutate { $0.confirmAfterStop = true; $0.muteAll = false }
                engine.armStopConfirmIfNeeded(AlarmInstanceDTO(
                    id: "ev:c1:e1:b0", triggerAtMillis: Engine.nowMillis, title: "test", kind: "EVENT", eventId: "c1:e1",
                    minutesBefore: 0, eventStartMillis: Engine.nowMillis + 5 * 60_000))
            }),
        ]
        for path in paths {
            engine.store.mutate { $0.scheduled = [:] }
            engine.store.setReservationWatch(ringsAtMillis: nil)
            fake.watch = .missing
            fake.watchBookings = []

            await path.book()

            let deadline = Date().addingTimeInterval(5)
            while engine.store.state.reservationWatchRingsAtMillis == nil, Date() < deadline {
                try await Task.sleep(nanoseconds: 20_000_000)
            }
            XCTAssertEqual(fake.watch, .present, "\(path.name): 見張りが付かない")
            XCTAssertEqual(engine.store.state.reservationWatchRingsAtMillis, fake.watchBookings.first, path.name)
            XCTAssertEqual(fake.watchBookings.count, 1, path.name)
        }
    }

    /// 予約の後に列へ入った見張りの処理が終わるまで進める
    private func drainReservationQueue() async {
        for _ in 0..<20 { await Task.yield() }
        await engine.cancelInstance("tm:none")
    }

    /// 10秒後の鳴動テストのたびに見張りを出し入れしない
    func testShortTestRingDoesNotPlaceAWatch() async throws {
        fake.watch = .missing

        let booked = await engine.scheduleTimer(durationMillis: 10_000, label: "test")
        await drainReservationQueue()

        XCTAssertTrue(booked)
        XCTAssertEqual(fake.watchBookings, [])
    }

    /// OS が予約を消した後に始めたタイマーが見張りを置き直すと、消えた証拠が無くなり、鳴っていない行が止めた扱いになる
    func testTimerDoesNotHideThatTheWatchWasLost() async throws {
        engine.bootMillis = Engine.nowMillis - 24 * hour
        let id = placeRungRow(minutesAgo: 1, timer: true)
        engine.store.setReservationWatch(ringsAtMillis: Engine.nowMillis + 179 * 24 * hour)
        fake.watch = .missing

        _ = await engine.scheduleTimer(durationMillis: hour, label: "test")
        await drainReservationQueue()
        XCTAssertEqual(fake.watchBookings, [])
        await engine.resync(reason: "test")

        assertRecovered(id)
    }

    // MARK: - 日付をまたいで見つけた予約の消失 (#136)

    /// 東京の 2026-12-23 (水) 23:50 に鳴るアラームを、23:00 の resync で予約した所まで進める。行の id を返す
    private func bookLateEveningAlarm(repeatMode: String) async throws -> (alarmId: Int64, rowId: String) {
        let tokyo = try XCTUnwrap(TimeZone(identifier: "Asia/Tokyo"))
        engine.currentZone = { tokyo }
        setClock(minutesAfterMidnight: -60)
        engine.bootMillis = midnight - 48 * hour
        let alarmId = engine.store.upsertAlarm(StandaloneAlarmDTO(
            hour: 23, minute: 50, daysOfWeek: repeatMode == "WEEKLY" ? ["WEDNESDAY"] : [], label: "late", repeatMode: repeatMode))
        await engine.resync(reason: "test")
        let row = try XCTUnwrap(engine.store.state.scheduled.values.first { $0.instance.triggerAtMillis == midnight - 10 * 60_000 })
        XCTAssertTrue(fake.booked.contains(row.instance.id), "試験の前提: 予約できている")
        return (alarmId, row.instance.id)
    }

    /// 東京の 2026-12-24 0:00
    private let midnight: Int64 = 1_798_038_000_000

    private func setClock(minutesAfterMidnight minutes: Int64) {
        let at = midnight + minutes * 60_000
        engine.clockMillis = { at }
    }

    private func loseAllReservations() {
        fake.booked = []
        fake.scheduledIds = []
        fake.watch = .missing
    }

    func testReservationLostBeforeMidnightIsRungAgainAfterMidnight() async throws {
        for mode in ["WEEKLY", "ONCE"] {
            let (alarmId, rowId) = try await bookLateEveningAlarm(repeatMode: mode)
            loseAllReservations()
            setClock(minutesAfterMidnight: 5)

            await engine.resync(reason: "test")

            XCTAssertTrue(fake.scheduledIds.contains(rowId), "\(mode): 鳴らし直していない")
            XCTAssertEqual(engine.store.state.scheduled[rowId]?.state, .pending)
            if mode == "ONCE" {
                XCTAssertEqual(engine.store.state.scheduled.values.filter { $0.instance.standaloneAlarmId == alarmId }.count, 1,
                               "1回のみのアラームを次の日にも入れた")
            }

            // 鳴り始める前にもう一度走っても取り消さない
            await engine.resync(reason: "test")
            XCTAssertTrue(fake.booked.contains(rowId), "\(mode): 鳴らし直しの予約を取り消した")
            engine.store.mutate { $0.scheduled = [:]; $0.standaloneAlarms = [] }
            fake.booked = []
        }
    }

    /// 0時を過ぎてから名前とスヌーズの間隔を変えていたら、拾い直した回にも新しい方を使う
    func testReservationLostBeforeMidnightRingsWithTheCurrentSettings() async throws {
        let (alarmId, rowId) = try await bookLateEveningAlarm(repeatMode: "WEEKLY")
        loseAllReservations()
        setClock(minutesAfterMidnight: 5)
        var alarm = try XCTUnwrap(engine.store.state.standaloneAlarms.first { $0.id == alarmId })
        alarm.label = "renamed"
        alarm.snoozeMinutes = 17
        _ = engine.store.upsertAlarm(alarm)

        await engine.resync(reason: "test")

        let row = try XCTUnwrap(engine.store.state.scheduled[rowId])
        XCTAssertTrue(fake.scheduledIds.contains(rowId), "鳴らし直していない")
        XCTAssertEqual(row.instance.title, "renamed")
        XCTAssertEqual(row.instance.snoozeMinutes, 17)
    }

    /// 保存に失敗した後に読み直しても、OS に予約したタイマーの行を失わない
    func testReloadKeepsTheTimerThatCouldNotBeSaved() async throws {
        engine.store.mutate { _ in }
        XCTAssertTrue(engine.store.flush())
        let dir = storeURL.deletingLastPathComponent().path
        try FileManager.default.setAttributes([.posixPermissions: 0o555], ofItemAtPath: dir)
        let started = await engine.scheduleTimer(durationMillis: hour, label: "test")
        XCTAssertTrue(started)
        XCTAssertFalse(engine.store.flush(), "試験の前提: 保存は失敗している")

        engine.store.reload()

        XCTAssertEqual(engine.store.state.scheduled.values.filter { $0.instance.kind == "TIMER" }.count, 1, "タイマーの行を失った")

        try FileManager.default.setAttributes([.posixPermissions: 0o755], ofItemAtPath: dir)
        engine.store.mutate { _ in }
        XCTAssertTrue(engine.store.flush(), "保存できるようになっても書けていない")
        engine.store.reload()
        XCTAssertEqual(engine.store.state.scheduled.values.filter { $0.instance.kind == "TIMER" }.count, 1)
    }

    /// 0時前に鳴って止めた回は、0時を過ぎてから見つけても鳴らし直さない
    func testAlarmStoppedBeforeMidnightIsNotRungAgainAfterMidnight() async throws {
        for via in ["intent", "boot"] {
            for mode in ["WEEKLY", "ONCE"] {
                let (_, rowId) = try await bookLateEveningAlarm(repeatMode: mode)
                fake.booked.remove(rowId)
                fake.scheduledIds = []
                if via == "intent" {
                    OffAppStopLog().record(rowId, atMillis: midnight - 9 * 60_000)
                    engine.bootMillis = nil
                }
                setClock(minutesAfterMidnight: 5)

                await engine.resync(reason: "test")
                await engine.resync(reason: "test")

                XCTAssertEqual(engine.store.state.scheduled[rowId]?.state, .dismissed, "\(via) \(mode)")
                XCTAssertFalse(fake.scheduledIds.contains(rowId), "\(via) \(mode): 止めたのに鳴らし直した")
                XCTAssertNil(auditDetail("RECOVER"), "\(via) \(mode)")
                XCTAssertEqual(engine.store.state.audit.last { $0.type == "DISMISS_OFFAPP" }?.detail.hasSuffix("via=\(via)"), true,
                               "\(via) \(mode)")
                engine.store.mutate { $0.scheduled = [:]; $0.standaloneAlarms = []; $0.audit = [] }
                fake.booked = []
            }
        }
    }

    /// 時間帯を変えた後は、前の時間帯の 23:50 では鳴らさない。まだ 23:50 が来ていない時間帯へ移ったら、そこの 23:50 に入れ直す
    func testReservationLostBeforeMidnightIsNotRungAtTheOldTimeAfterTheZoneChanged() async throws {
        for (name, newTrigger) in [("Asia/Vladivostok", nil), ("Asia/Kolkata", midnight - 10 * 60_000 + 210 * 60_000)] as [(String, Int64?)] {
            let (_, rowId) = try await bookLateEveningAlarm(repeatMode: "WEEKLY")
            loseAllReservations()
            let zone = try XCTUnwrap(TimeZone(identifier: name))
            engine.currentZone = { zone }
            setClock(minutesAfterMidnight: 5)

            await engine.resync(reason: "test")

            XCTAssertEqual(engine.store.state.scheduled[rowId]?.instance.triggerAtMillis, newTrigger, name)
            XCTAssertEqual(fake.scheduledIds.contains(rowId), newTrigger != nil, name)
            engine.store.mutate { $0.scheduled = [:]; $0.standaloneAlarms = [] }
            fake.booked = []
        }
    }

    /// 鳴らし直しも断られたら、行を残して見逃しとして知らせる
    func testReservationLostBeforeMidnightIsReportedMissedWhenItCannotRing() async throws {
        let (_, rowId) = try await bookLateEveningAlarm(repeatMode: "WEEKLY")
        loseAllReservations()
        fake.refusesBooking = true
        setClock(minutesAfterMidnight: 5)
        await engine.resync(reason: "test")
        XCTAssertEqual(engine.store.state.scheduled[rowId]?.state, .pending)

        setClock(minutesAfterMidnight: 51)
        await engine.resync(reason: "test")

        XCTAssertEqual(engine.store.state.scheduled[rowId]?.state, .missed)
        XCTAssertEqual(engine.store.state.audit.last { $0.type == "MISSED" }?.instanceId, rowId)
    }

    /// 0時を過ぎてから時刻を変えた・切ったアラームは、前の日の時刻では鳴らさない
    func testReservationLostBeforeMidnightIsNotRungAfterTheAlarmChanged() async throws {
        for enabled in [true, false] {
            let (alarmId, rowId) = try await bookLateEveningAlarm(repeatMode: "WEEKLY")
            loseAllReservations()
            setClock(minutesAfterMidnight: 5)
            _ = engine.store.upsertAlarm(StandaloneAlarmDTO(
                id: alarmId, enabled: enabled, hour: enabled ? 7 : 23, minute: enabled ? 0 : 50, daysOfWeek: ["WEDNESDAY"],
                label: "late", repeatMode: "WEEKLY"))

            await engine.resync(reason: "test")

            XCTAssertFalse(fake.scheduledIds.contains(rowId), "enabled=\(enabled)")
            XCTAssertNil(engine.store.state.scheduled[rowId])
            engine.store.mutate { $0.scheduled = [:]; $0.standaloneAlarms = [] }
            fake.booked = []
        }
    }

    /// 保存データを読めない時は、記録を空にできたか分からない。見張りだけ外すと、次に「OS が消した」と取り違える
    func testWatchStaysWhileTheSavedDataCannotBeRead() async throws {
        let ringsAt = Engine.nowMillis + 179 * 24 * hour
        engine.store.setReservationWatch(ringsAtMillis: ringsAt)
        engine.store.flush()
        for lockedFromLaunch in [false, true] {
            var locked = lockedFromLaunch
            let store = Store(fileURL: storeURL) { url in
                if locked { throw CocoaError(.fileReadNoPermission) }
                return try Data(contentsOf: url)
            }
            locked = true
            let relaunched = Engine(scheduler: fake, store: store)

            await relaunched.resync(reason: "test")

            XCTAssertEqual(fake.watch, .present, "起動の時から読めない=\(lockedFromLaunch)")
            XCTAssertEqual(fake.watchBookings, [])
        }
    }

    /// 読めない間に鳴り始めたアラームは、OS の知らせがもう来ない。読めた時に1回だけ見直し、鳴動画面に出す
    func testRingingAlarmIsPickedUpOnceWhenSavedDataBecomesReadable() async throws {
        let id = placeRungRow(minutesAgo: 1, timer: true)
        engine.store.flush()
        fake.booked.insert(id)
        fake.observed = [ReservationUUID.from(id): .alerting]
        var locked = true
        let store = Store(fileURL: storeURL) { url in
            if locked { throw CocoaError(.fileReadNoPermission) }
            return try Data(contentsOf: url)
        }
        let waking = Engine(scheduler: fake, store: store)
        waking.bootMillis = nil
        await waking.resync(reason: "bg")
        XCTAssertEqual(waking.alertingIds, [])
        XCTAssertEqual(fake.observations, 0)

        locked = false
        var firedBeforeListing = false
        fake.whileListing = { firedBeforeListing = store.state.scheduled[id]?.state == .fired }
        await waking.resync(reason: "bg")

        XCTAssertEqual(waking.alertingIds, [id])
        XCTAssertEqual(store.state.scheduled[id]?.state, .fired)
        XCTAssertTrue(firedBeforeListing, "再同期が先に走った")
        XCTAssertTrue(fake.booked.contains(id))

        await waking.resync(reason: "bg")
        XCTAssertEqual(fake.observations, 1, "読めた後も見直しを繰り返した")
    }

    /// 保存データを読めた時に AlarmKit の一覧を読めなくても、次の再同期で鳴動中のアラームを拾う
    func testRingingAlarmIsPickedUpByTheNextResyncWhenTheListWasUnreadable() async throws {
        let id = placeRungRow(minutesAgo: 1, timer: true)
        fake.booked = [id]
        engine.store.flush()
        var locked = true
        let store = Store(fileURL: storeURL) { url in
            if locked { throw CocoaError(.fileReadNoPermission) }
            return try Data(contentsOf: url)
        }
        let waking = Engine(scheduler: fake, store: store)
        fake.observed = nil
        locked = false
        store.loadIfUnread()
        XCTAssertEqual(waking.alertingIds, [])

        fake.observed = [ReservationUUID.from(id): .alerting]
        await waking.resync(reason: "bg")

        XCTAssertEqual(waking.alertingIds, [id])
        XCTAssertEqual(store.state.scheduled[id]?.state, .fired)
    }

    /// アラームだった時の「鳴動中」が残ると、通知のみに変えた回の予約を取り消せなくなる
    func testRingingMarkIsClearedForARowThatBecameANotification() async throws {
        let id = "ev:c1:e1:1:b0"
        engine.store.putScheduled(ScheduledRecord(
            instance: AlarmInstanceDTO(id: id, triggerAtMillis: Engine.nowMillis - 60_000, title: "会議", kind: "EVENT",
                                       delivery: EventAction.notify.rawValue),
            state: .fired))
        engine.store.flush()
        var locked = true
        let store = Store(fileURL: storeURL) { url in
            if locked { throw CocoaError(.fileReadNoPermission) }
            return try Data(contentsOf: url)
        }
        let waking = Engine(scheduler: fake, store: store)
        waking.alertingIds = [id]
        locked = false
        await waking.resync(reason: "bg")
        XCTAssertEqual(waking.alertingIds, [])
        XCTAssertEqual(waking.store.state.scheduled[id]?.state, .fired, "止めたことにしない")
    }

    /// 読めない間に OS の画面で止めたアラームも、読めた時に止めた扱いにする。鳴動中のまま残すと鳴動画面が消えない
    func testRowThatStoppedWhileUnreadIsClosedWhenSavedDataBecomesReadable() async throws {
        let id = placeRungRow(minutesAgo: 1, timer: true)
        engine.store.markState(id, .fired)
        engine.store.flush()
        var locked = true
        let store = Store(fileURL: storeURL) { url in
            if locked { throw CocoaError(.fileReadNoPermission) }
            return try Data(contentsOf: url)
        }
        let waking = Engine(scheduler: fake, store: store)
        withExtendedLifetime(waking) {
            locked = false
            XCTAssertTrue(store.loadIfUnread())
        }

        XCTAssertEqual(store.state.scheduled[id]?.state, .dismissed)
        XCTAssertTrue(store.state.audit.contains { $0.type == "DISMISS_OFFAPP" })
    }

    /// 見張りは本当に鳴ることがあるので、夜中に置いても鳴るのは現地の昼12時
    func testWatchRingsAtLocalNoonAbout180DaysLater() throws {
        for name in ["Asia/Tokyo", "America/Los_Angeles", "Pacific/Auckland", "Asia/Kathmandu"] {
            let zone = try XCTUnwrap(TimeZone(identifier: name))
            var calendar = Calendar(identifier: .gregorian)
            calendar.timeZone = zone
            for step in 0..<48 {
                let now = 1_800_000_000_000 + Int64(step) * (hour / 2 + 11 * 24 * hour)
                let at = ReservationWatch.ringsAtMillis(nowMillis: now, zone: zone)
                let parts = calendar.dateComponents([.hour, .minute, .second], from: Date(timeIntervalSince1970: Double(at) / 1000))
                XCTAssertEqual([parts.hour, parts.minute, parts.second], [12, 0, 0], "\(name) \(now)")
                XCTAssertLessThanOrEqual(abs(at - now - 180 * 24 * hour), 13 * hour, "\(name) \(now)")
            }
        }
    }

    // MARK: - resync の途中でアプリが凍った時 (#136)

    /// 拾い直しの手前で凍り、解けるまでに鳴って止められたアラームを、凍る前の時刻のまま鳴らし直さない
    func testAlarmStoppedWhileResyncWasFrozenIsNotRungAgain() async throws {
        engine.bootMillis = Engine.nowMillis - 24 * hour
        let id = placeFutureRow(booked: true)
        var ahead: Int64 = 0
        engine.clockMillis = { Engine.nowMillis + ahead }
        fake.whileListing = { [unowned self] in
            guard ahead == 0 else { return }
            ahead = 90 * 60_000
            self.fake.booked.remove(id)
        }

        await engine.resync(reason: "test")

        assertDismissedOnly(id)
        XCTAssertNotNil(auditDetail("RESYNC_STALE"))
    }

    /// 再同期の途中で画面が戻って読み直しが入っても、始めの計画に無い行を余りと見て取り消さない
    func testReloadDuringResyncDoesNotCancelTimers() async throws {
        engine.store.flush()
        let other = Store(fileURL: storeURL)
        let id = "tm:reload-test"
        other.putScheduled(ScheduledRecord(
            instance: AlarmInstanceDTO(id: id, triggerAtMillis: Engine.nowMillis + hour, title: id, kind: "TIMER"),
            state: .pending, alarmKitId: ReservationUUID.from(id).uuidString))
        other.flush()
        fake.booked.insert(id)
        // 途中の保存がディスクの行を消さないよう、読み直しの直前に置き直す
        let saved = try Data(contentsOf: storeURL)
        var reloads = 0
        fake.whileListing = { [unowned self] in
            guard reloads == 0 else { return }
            reloads += 1
            self.engine.store.flush()
            try? saved.write(to: self.storeURL)
            self.engine.store.reload()
        }

        await engine.resync(reason: "test")

        XCTAssertEqual(reloads, 1)
        XCTAssertTrue(fake.booked.contains(id), "計画を作った後に現れたタイマーを取り消した")
    }

    /// 再同期が計画を作った後に始めたタイマーとスヌーズを、計画に無い余りと見て取り消さない
    func testTimerAndSnoozeStartedDuringResyncAreKept() async throws {
        let rung = placeRungRow(minutesAgo: 0, timer: true)
        engine.store.markState(rung, .fired)
        let parent = try XCTUnwrap(engine.store.state.scheduled[rung]?.instance)
        var started = false
        var snoozing: Task<Void, Never>?
        fake.whileListingAsync = { [unowned self] in
            started = await self.engine.scheduleTimer(durationMillis: self.hour, label: "test")
            snoozing = self.engine.snooze(parent, minutes: 5)
        }

        await engine.resync(reason: "test")
        await snoozing?.value

        XCTAssertTrue(started)
        let timer = try XCTUnwrap(engine.store.state.scheduled.values.first {
            $0.instance.kind == "TIMER" && $0.instance.id != rung && $0.instance.snoozeSeq == 0
        }, "始めたタイマーの行が消えた")
        XCTAssertEqual(timer.state, .pending)
        XCTAssertTrue(fake.booked.contains(timer.instance.id), "始めたタイマーの予約が消えた")
        XCTAssertEqual(engine.store.state.scheduled["\(rung):snz1"]?.state, .pending)
        XCTAssertTrue(fake.booked.contains("\(rung):snz1"))
        XCTAssertFalse(fake.cancelledIds.contains("\(rung):snz1"), "始めたスヌーズを取り消した")
    }

    /// 再同期が計画を作った後や、ほかの行を予約している間に止めたアラームを、予約の無い行と見て鳴らし直さない
    func testAlarmStoppedDuringResyncIsNotRungAgain() async throws {
        let id = placeFutureRow(booked: true)
        fake.whileListingAsync = { [unowned self] in
            self.fake.booked.remove(id)
            if let inst = self.engine.store.state.scheduled[id]?.instance { self.engine.dismiss(inst) }
        }
        await engine.resync(reason: "test")
        XCTAssertEqual(engine.store.state.scheduled[id]?.state, .dismissed, "計画の後に止めた行を戻した")
        XCTAssertFalse(fake.scheduledIds.contains(id))
        fake.whileListingAsync = nil

        let lost = [placeFutureRow(booked: false), placeFutureRow(booked: false)]
        var stopped: String?
        fake.whileBooking = { [unowned self] booking in
            guard stopped == nil, let other = lost.first(where: { $0 != booking }),
                  let inst = self.engine.store.state.scheduled[other]?.instance else { return }
            stopped = other
            self.engine.dismiss(inst)
        }
        await engine.resync(reason: "test")
        let other = try XCTUnwrap(stopped)
        XCTAssertEqual(engine.store.state.scheduled[other]?.state, .dismissed, "予約の間に止めた行を戻した")
        XCTAssertFalse(fake.scheduledIds.contains(other))
    }

    /// 待たせた読み直しは捨てず、再同期が終わった時に行う
    func testReloadDuringResyncRunsAfterwards() async throws {
        var loadedDuring: Date?
        fake.whileListing = { [unowned self] in
            self.engine.store.reload()
            loadedDuring = self.engine.store.loadedAt
        }
        let before = engine.store.loadedAt

        await engine.resync(reason: "test")

        XCTAssertEqual(loadedDuring, before, "再同期の途中で読み直した")
        XCTAssertGreaterThan(engine.store.loadedAt, before)
        XCTAssertFalse(engine.store.holdsReload)
    }

    /// 毎回ずれる端末でも終わり、古い時刻のまま予約を触らない
    func testResyncGivesUpAfterThreeStaleAttempts() async throws {
        _ = placeFutureRow(booked: false)
        var ahead: Int64 = 0
        var listings = 0
        engine.clockMillis = { Engine.nowMillis + ahead }
        fake.whileListing = {
            listings += 1
            ahead += 60_000
        }

        let result = await engine.resync(reason: "test")

        XCTAssertNil(result)
        XCTAssertEqual(listings, 3)
        XCTAssertEqual(fake.scheduledIds, [])
    }

    /// 180日開かず見張り自身が鳴った後は、見張りが無くて当たり前
    func testWatchThatAlreadyRangIsNotLoss() async throws {
        engine.bootMillis = Engine.nowMillis - 200 * 24 * hour
        let id = placeRungRow(minutesAgo: 1, timer: true)
        engine.store.setReservationWatch(ringsAtMillis: Engine.nowMillis - 24 * hour)
        _ = placeFutureRow(booked: true)
        fake.watch = .missing

        await engine.resync(reason: "test")

        assertDismissedOnly(id)
        XCTAssertNil(auditDetail("RESERVATION_LOST"))
        XCTAssertEqual(fake.watchBookings.count, 1)
    }

    func testWatchIsRenewedOnlyWhenLessThan90DaysAreLeft() async throws {
        let day = 24 * hour
        _ = placeFutureRow(booked: true)
        engine.store.setReservationWatch(ringsAtMillis: Engine.nowMillis + 91 * day)
        await engine.resync(reason: "test")
        XCTAssertEqual(fake.watchBookings, [])

        engine.store.setReservationWatch(ringsAtMillis: Engine.nowMillis + 89 * day)
        await engine.resync(reason: "test")
        XCTAssertEqual(fake.watchBookings.count, 1)
        XCTAssertEqual(engine.store.state.reservationWatchRingsAtMillis, fake.watchBookings.first)
        XCTAssertNil(auditDetail("RESERVATION_LOST"))
    }

    func testUnreadableWatchIsNotLoss() async throws {
        engine.bootMillis = Engine.nowMillis - 24 * hour
        let id = placeRungRow(minutesAgo: 1, timer: true)
        engine.store.setReservationWatch(ringsAtMillis: Engine.nowMillis + 179 * 24 * hour)
        fake.watch = .unreadable

        await engine.resync(reason: "test")

        assertDismissedOnly(id)
        XCTAssertNil(auditDetail("RESERVATION_LOST"))
        XCTAssertEqual(fake.watchBookings, [])
    }

    /// 見張りの題は、鳴ってしまった時に何の予約かを伝える。翻訳の表に無いと英語の端末で日本語のまま出る
    func testWatchTitleHasEnglish() throws {
        let path = try XCTUnwrap(Bundle(for: Engine.self).path(forResource: "en", ofType: "lproj"))
        let en = try XCTUnwrap(Bundle(path: path))
        XCTAssertEqual(en.localizedString(forKey: "アラームの予約の確認", value: "__missing__", table: nil), "Alarm booking check")
    }

    /// 予約に渡す設定に停止ボタンの intent が付いている。付け忘れると書き残しが残らず #61 が戻る
    func testReservationCarriesStopIntent() throws {
        guard #available(iOS 26.0, *) else { throw XCTSkip("AlarmKit は iOS 26 から") }
        let inst = AlarmInstanceDTO(id: "sa:7:2026-10-22", triggerAtMillis: Engine.nowMillis + 3_600_000,
                                    title: "t", kind: "STANDALONE")
        let children = Mirror(reflecting: AlarmKitScheduler.configuration(for: inst)).children
        let value = children.first { $0.label == "stopIntent" }?.value
        let labels = children.compactMap { $0.label }.joined(separator: ",")
        let stop = try XCTUnwrap(value.flatMap { $0 as? AlarmStopIntent },
                                 "停止ボタンに AlarmStopIntent が付いていない (設定の項目: \(labels))")
        XCTAssertEqual(stop.instanceId, inst.id)
    }
}
