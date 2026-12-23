import XCTest
@testable import iosApp

private final class CapacityFakeScheduler: AlarmScheduler {
    var usesRealAlarms: Bool { true }
    var authorizationGranted: Bool { true }
    var authorizationUndetermined: Bool { false }
    func requestAuthorization() async {}

    var booked: Set<String> = []

    func schedule(_ inst: AlarmInstanceDTO, sound: String?) async throws -> String? {
        booked.insert(inst.id)
        return ReservationUUID.from(inst.id).uuidString
    }

    func cancel(instanceId: String, reservationId: String?) async {
        booked.remove(instanceId)
    }

    var liveReservationIdsIfReadable: Set<UUID>? { Set(booked.map(ReservationUUID.from)) }

    func hasReservation(instanceId: String) async -> Bool { booked.contains(instanceId) }

    func unreservedPendingIds(_ scheduled: [String: ScheduledRecord]) async -> Set<String>? {
        ReservationGap.unreserved(scheduled) { booked.contains($0) }
    }

    var reservedCountIfKnown: Int? { booked.count }
}

final class CapacityWaitTests: XCTestCase {
    func testAuditDetailOnlyWhenTheCountChanges() {
        let twelve = CapacityWait(count: 12)
        XCTAssertNil(CapacityWait.auditDetail(previous: nil, waiting: 0))
        XCTAssertEqual(CapacityWait.auditDetail(previous: nil, waiting: 12), "予約待ち 12件")
        XCTAssertNil(CapacityWait.auditDetail(previous: twelve, waiting: 12))
        XCTAssertEqual(CapacityWait.auditDetail(previous: twelve, waiting: 15), "予約待ち 15件")
        XCTAssertNil(CapacityWait.auditDetail(previous: twelve, waiting: 0))
    }

    func testOldStoreWithoutTheKeyHasNoWait() throws {
        let state = try JSONDecoder().decode(Store.Persisted.self, from: Data("{}".utf8))
        XCTAssertNil(state.capacityWait)
    }

    func testWaitSurvivesEncodeAndDecode() throws {
        var state = Store.Persisted()
        state.capacityWait = CapacityWait(count: 7)
        let restored = try JSONDecoder().decode(Store.Persisted.self, from: JSONEncoder().encode(state))
        XCTAssertEqual(restored.capacityWait, CapacityWait(count: 7))
    }

    func testReservedThroughIsTheLastReservationBeforeTheFirstWaiting() {
        XCTAssertEqual(CapacityWait.reservedThrough(reserved: [10, 20, 30], waiting: [40, 50]), 30)
        XCTAssertEqual(CapacityWait.reservedThrough(reserved: [10, 20, 60], waiting: [40]), 20)
        XCTAssertNil(CapacityWait.reservedThrough(reserved: [10], waiting: []))
        XCTAssertNil(CapacityWait.reservedThrough(reserved: [50], waiting: [40]))
    }

    func testWaitWithoutTheTimeStillLoads() throws {
        let state = try JSONDecoder().decode(Store.Persisted.self, from: Data(#"{"capacityWait":{"count":3}}"#.utf8))
        XCTAssertEqual(state.capacityWait?.count, 3)
        XCTAssertNil(state.capacityWait?.reservedThroughMillis)
    }
}

@MainActor
final class EngineCapacityTests: XCTestCase {
    private var engine: Engine!
    private var fake: CapacityFakeScheduler!
    private var dir: URL!

    override func setUp() async throws {
        fake = CapacityFakeScheduler()
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("capacity-store-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        engine = Engine(scheduler: fake, store: Store(fileURL: dir.appendingPathComponent("store.json")),
                        notifications: FakeNotificationCenter())
        UserDefaults.standard.removeObject(forKey: OffAppStopLog.key)
        engine.bootMillis = nil
    }

    override func tearDown() async throws {
        UserDefaults.standard.removeObject(forKey: OffAppStopLog.key)
        try? FileManager.default.removeItem(at: dir)
    }

    /// NOTE: 毎日鳴る6つは14日ぶんで84件前後になり、偽物の枠 (通知と同じ55) を必ず超える
    private func addSixDailyAlarms() -> [Int64] {
        (1...6).map { hour in
            engine.store.upsertAlarm(StandaloneAlarmDTO(
                hour: hour, minute: 0,
                daysOfWeek: ["SUNDAY", "MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY"]))
        }
    }

    private var capacityRows: [AuditEntry] {
        engine.store.state.audit.filter { $0.type == "CAPACITY_SKIP" }
    }

    func testOverCapacityWritesOneRowWithTheCount() async throws {
        _ = addSixDailyAlarms()

        await engine.resync(reason: "test")

        XCTAssertEqual(fake.booked.count, NotificationScheduler.maxCapacity)
        let count = try XCTUnwrap(engine.store.state.capacityWait?.count)
        XCTAssertGreaterThanOrEqual(count, 1)
        XCTAssertEqual(capacityRows.map { $0.detail }, ["予約待ち \(count)件"])
    }

    func testSameCountAddsNoRowOnTheNextResync() async throws {
        _ = addSixDailyAlarms()
        await engine.resync(reason: "test")
        let first = try XCTUnwrap(engine.store.state.capacityWait)

        await engine.resync(reason: "test")

        XCTAssertEqual(capacityRows.count, 1)
        XCTAssertEqual(fake.booked.count, NotificationScheduler.maxCapacity)
        XCTAssertEqual(engine.store.state.capacityWait, first)
    }

    func testReservedThroughIsSavedWithTheWait() async throws {
        _ = addSixDailyAlarms()

        await engine.resync(reason: "test")

        let last = try XCTUnwrap(engine.store.state.scheduled.values
            .filter { $0.state == .pending && $0.alarmKitId != nil }
            .map { $0.instance.triggerAtMillis }.max())
        XCTAssertEqual(engine.store.state.capacityWait?.reservedThroughMillis, last)
    }

    func testWaitClearsWhenEverythingFits() async {
        let ids = addSixDailyAlarms()
        await engine.resync(reason: "test")
        XCTAssertNotNil(engine.store.state.capacityWait)

        for id in ids.dropFirst() { engine.store.deleteAlarm(id: id) }
        await engine.resync(reason: "test")

        XCTAssertNil(engine.store.state.capacityWait)
        XCTAssertEqual(capacityRows.count, 1)
    }
}
