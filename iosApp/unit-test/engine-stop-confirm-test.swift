import XCTest
@testable import iosApp

/// 予定のアラームを止めた後の確認と鳴り直し (#483)。数と窓は Android と同じ shared の StopConfirmRule。
/// 止めると2分後の鳴り直し (スヌーズの子 id:snz1) を予約し、「確認した」で取り消す
@MainActor
final class EngineStopConfirmTests: XCTestCase {
    private var engine: Engine!
    private var fake: FakeScheduler!

    override func setUp() async throws {
        fake = FakeScheduler()
        engine = Engine(scheduler: fake, store: Store(fileURL: FileManager.default.temporaryDirectory.appendingPathComponent("store-\(UUID().uuidString).json")))
        engine.store.mutate {
            $0.scheduled = [:]
            $0.standaloneAlarms = []
            $0.stopConfirms = [:]
            $0.confirmAfterStop = true
            $0.muteAll = false
        }
    }

    /// 開始の [startInMinutes] 分後の予定の、[minutesBefore] 分前のアラームが鳴っているところを作る
    private func ringing(id: String = "ev:c1:e1:b0", kind: String = "EVENT", minutesBefore: Int = 0,
                         startInMinutes: Int64 = 3, delivery: String = EventAction.alarm.rawValue) -> AlarmInstanceDTO {
        let now = Engine.nowMillis
        let inst = AlarmInstanceDTO(
            id: id, triggerAtMillis: now, title: "朝会", kind: kind,
            minutesBefore: minutesBefore,
            eventStartMillis: kind == "EVENT" ? now + startInMinutes * 60_000 : nil,
            delivery: delivery
        )
        engine.store.putScheduled(ScheduledRecord(instance: inst, state: .fired, alarmKitId: "fake-\(id)"))
        return inst
    }

    /// 子の予約は列で走るので、OS に入るまで待つ
    private func waitBooked(_ id: String) async {
        for _ in 0..<100 where fake.booked[id] == nil {
            try? await Task.sleep(nanoseconds: 20_000_000)
        }
    }

    func testStoppingEventAlarmBooksReringInTwoMinutes() async throws {
        let inst = ringing()
        let before = Engine.nowMillis
        engine.dismiss(inst)

        let childId = "\(inst.id):snz1"
        XCTAssertEqual(engine.store.state.scheduled[childId]?.state, .pending, "鳴り直しの記録が無い")
        await waitBooked(childId)
        let child = try XCTUnwrap(fake.booked[childId]?.inst, "鳴り直しが OS に予約されていない")
        XCTAssertGreaterThanOrEqual(child.triggerAtMillis, before + 2 * 60_000)
        XCTAssertLessThan(child.triggerAtMillis, before + 2 * 60_000 + 10_000)
        XCTAssertEqual(child.snoozeSeq, 1)
        XCTAssertEqual(engine.store.state.stopConfirms[inst.id]?.rerings, 1)
        XCTAssertEqual(engine.store.state.stopConfirms[inst.id]?.childId, childId)
        XCTAssertTrue(engine.store.state.audit.contains { $0.type == "STOP_CONFIRM_ARM" })
    }

    func testConfirmCancelsRering() async throws {
        let inst = ringing()
        engine.dismiss(inst)
        let childId = "\(inst.id):snz1"
        await waitBooked(childId)

        await engine.confirmStop(root: inst.id)

        XCTAssertNil(engine.store.state.scheduled[childId], "確認しても鳴り直しが残った")
        XCTAssertNil(engine.store.state.stopConfirms[inst.id])
        XCTAssertTrue(engine.store.state.audit.contains { $0.type == "STOP_CONFIRM" })
    }

    func testRingsAtMostThreeTimesThenEnds() async throws {
        var current = ringing()
        for n in 1...3 {
            engine.dismiss(current)
            let childId = "\(current.id):snz\(current.snoozeSeq + 1)"
            await waitBooked(childId)
            XCTAssertEqual(engine.store.state.stopConfirms["ev:c1:e1:b0"]?.rerings, n)
            current = try XCTUnwrap(engine.store.state.scheduled[childId]?.instance)
            engine.store.markState(current.id, .fired)
        }
        // 3回鳴り直した後に止めたら、もう鳴り直さない
        engine.dismiss(current)
        XCTAssertNil(engine.store.state.scheduled["\(current.id):snz\(current.snoozeSeq + 1)"])
        XCTAssertNil(engine.store.state.stopConfirms["ev:c1:e1:b0"])
        XCTAssertTrue(engine.store.state.audit.contains { $0.type == "STOP_CONFIRM_END" })
    }

    func testWakeAlarmIsUnchanged() {
        let inst = ringing(id: "sa:1:2026-12-21:0700", kind: "STANDALONE")
        engine.dismiss(inst)
        XCTAssertNil(engine.store.state.scheduled["\(inst.id):snz1"], "目覚ましに鳴り直しが付いた")
        XCTAssertTrue(engine.store.state.stopConfirms.isEmpty)
    }

    func testEarlyReminderIsExcluded() {
        let inst = ringing(minutesBefore: 30, startInMinutes: 30)
        engine.dismiss(inst)
        XCTAssertNil(engine.store.state.scheduled["\(inst.id):snz1"], "30分前の知らせに鳴り直しが付いた")
    }

    func testSettingOffMeansNoRering() async {
        engine.store.setConfirmAfterStop(false)
        let inst = ringing()
        engine.dismiss(inst)
        XCTAssertNil(engine.store.state.scheduled["\(inst.id):snz1"])
    }

    func testTurningSettingOffCancelsPendingRerings() async throws {
        let inst = ringing()
        engine.dismiss(inst)
        let childId = "\(inst.id):snz1"
        await waitBooked(childId)

        engine.store.setConfirmAfterStop(false)
        await engine.cancelStopConfirms()

        XCTAssertNil(engine.store.state.scheduled[childId])
        XCTAssertTrue(engine.store.state.stopConfirms.isEmpty)
    }

    /// 鳴る前 (予約のまま) に取り消した行には付けない
    func testCancellingPendingAlarmDoesNotArm() {
        let inst = ringing()
        engine.store.markState(inst.id, .pending)
        engine.dismiss(inst)
        XCTAssertNil(engine.store.state.scheduled["\(inst.id):snz1"])
    }

    func testOldSaveWithoutKeysDefaultsOn() throws {
        let data = Data("{}".utf8)
        let s = try JSONDecoder().decode(Store.Persisted.self, from: data)
        XCTAssertTrue(s.confirmAfterStop)
        XCTAssertTrue(s.stopConfirms.isEmpty)
    }
}
