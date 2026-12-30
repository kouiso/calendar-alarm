import XCTest
@testable import iosApp

private final class OverrideCarryFakeScheduler: AlarmScheduler {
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
}

private final class OverrideCarryFakeCalendar: CalendarReading {
    var authorizationGranted = true
    var eventsToReturn: [CalendarEventDTO] = []
    func calendars() -> [CalendarSource] { [] }
    func events(from start: Date, to end: Date) -> [CalendarEventDTO] { eventsToReturn }
}

/// NOTE: 予定の時刻が動いても予定ごとの指定が残り、終わった回の指定は消えること (#283)
@MainActor
final class EngineOverrideCarryTests: XCTestCase {
    private let hour: Int64 = 3_600_000
    private var engine: Engine!
    private var fake: OverrideCarryFakeScheduler!
    private var calendar: OverrideCarryFakeCalendar!
    private var dir: URL!
    private var now: Int64 = 0

    override func setUp() async throws {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("carry-store-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        fake = OverrideCarryFakeScheduler()
        calendar = OverrideCarryFakeCalendar()
        engine = Engine(scheduler: fake, store: Store(fileURL: dir.appendingPathComponent("store.json")),
                        notifications: FakeNotificationCenter(), calendar: calendar)
        engine.bootMillis = nil
        now = Engine.nowMillis
    }

    override func tearDown() async throws {
        try? FileManager.default.removeItem(at: dir)
    }

    private func event(_ start: Int64, recurring: Bool = false) -> CalendarEventDTO {
        CalendarEventDTO(id: "e1", calendarId: "c1", title: "会議", startMillis: start, endMillis: start + hour,
                         allDay: false, recurring: recurring)
    }

    private func key(_ start: Int64) -> String { "c1:e1:\(start)" }

    private func setOverride(_ start: Int64, _ ov: EventOverrideDTO) {
        engine.store.replaceOverride(instanceKey: key(start), with: ov)
    }

    private var carryAudit: [String] {
        engine.store.state.audit.filter { $0.type.hasPrefix("OVERRIDE_CARRY") }.map { "\($0.type) \($0.detail)" }
    }

    /// 触っていない項目まで書くと、続けて選んだ時に前の選択が消える (#222)
    func testChangingOneItemKeepsTheOthers() {
        let k = key(now + 2 * hour)
        engine.store.updateOverride(instanceKey: k) { $0.action = EventAction.mute.rawValue }
        engine.store.updateOverride(instanceKey: k) { $0.minutesBefore = 30 }
        XCTAssertEqual(engine.store.state.overrides[k], EventOverrideDTO(action: EventAction.mute.rawValue, minutesBefore: 30))
        engine.store.updateOverride(instanceKey: k) { $0.action = EventAction.notify.rawValue }
        XCTAssertEqual(engine.store.state.overrides[k], EventOverrideDTO(action: EventAction.notify.rawValue, minutesBefore: 30))
        engine.store.updateOverride(instanceKey: k) { $0 = EventOverrideDTO() }
        XCTAssertNil(engine.store.state.overrides[k])
    }

    func testMovedEventKeepsItsMinutes() async {
        let thirty = EventOverrideDTO(minutesBefore: 30)
        setOverride(now + 2 * hour, thirty)
        calendar.eventsToReturn = [event(now + 3 * hour)]

        await engine.resync(reason: "test")

        XCTAssertEqual(engine.store.state.overrides, [key(now + 3 * hour): thirty])
        XCTAssertEqual(fake.booked, ["ev:\(key(now + 3 * hour)):b30"])
        XCTAssertEqual(carryAudit, ["OVERRIDE_CARRY moved=1 dropped=0 origin=0"])
    }

    func testMovedEventStaysMuted() async {
        let mute = EventOverrideDTO(action: EventAction.mute.rawValue)
        setOverride(now + 2 * hour, mute)
        calendar.eventsToReturn = [event(now + 3 * hour)]

        await engine.resync(reason: "test")

        XCTAssertEqual(engine.store.state.overrides, [key(now + 3 * hour): mute])
        XCTAssertEqual(fake.booked, [])
    }

    func testPastOverrideIsDropped() async {
        setOverride(now - 72 * hour, EventOverrideDTO(minutesBefore: 30))

        await engine.resync(reason: "test")

        XCTAssertEqual(engine.store.state.overrides, [:])
    }

    func testRecurringInstanceWithoutOriginalStartIsNotCarried() async {
        let thirty = EventOverrideDTO(minutesBefore: 30)
        setOverride(now + 2 * hour, thirty)
        calendar.eventsToReturn = [event(now + 3 * hour, recurring: true)]

        await engine.resync(reason: "test")

        XCTAssertEqual(engine.store.state.overrides, [key(now + 2 * hour): thirty])
        XCTAssertEqual(carryAudit, [])
    }

    /// 毎週の予定 e1 の original の回だけが start へ動いた姿
    private func movedInstance(_ original: Int64, to start: Int64) -> CalendarEventDTO {
        var ev = event(start, recurring: true)
        ev.seriesId = "e1"
        ev.originalStartMillis = original
        return ev
    }

    func testOneMovedInstanceOfRecurringEventKeepsItsMinutes() async {
        let x = now + 5 * hour
        setOverride(x, EventOverrideDTO(minutesBefore: 30))
        calendar.eventsToReturn = [event(now + 3 * hour, recurring: true), movedInstance(x, to: x + hour)]

        await engine.resync(reason: "test")

        XCTAssertEqual(engine.store.state.overrides, [key(x + hour): EventOverrideDTO(minutesBefore: 30, originKey: key(x))])
        XCTAssertTrue(fake.booked.contains("ev:\(key(x + hour)):b30"), "\(fake.booked)")
        XCTAssertEqual(carryAudit, ["OVERRIDE_CARRY moved=1 dropped=0 origin=0"])
    }

    func testMovedTwiceKeepsItsMinutes() async {
        let x = now + 5 * hour
        setOverride(x, EventOverrideDTO(minutesBefore: 30))
        for start in [x + hour, x + 2 * hour] {
            calendar.eventsToReturn = [event(now + 3 * hour, recurring: true), movedInstance(x, to: start)]
            await engine.resync(reason: "test")
        }

        XCTAssertEqual(engine.store.state.overrides, [key(x + 2 * hour): EventOverrideDTO(minutesBefore: 30, originKey: key(x))])
    }

    func testChangingAMovedInstanceKeepsItsOrigin() throws {
        let k = key(now + 2 * hour), origin = key(now + hour)
        setOverride(now + 2 * hour, EventOverrideDTO(minutesBefore: 30, originKey: origin))
        engine.store.updateOverride(instanceKey: k) { $0.minutesBefore = 15 }
        XCTAssertEqual(engine.store.state.overrides[k], EventOverrideDTO(minutesBefore: 15, originKey: origin))
        let off = overrideAfterRingSwitch(engine.store.state.overrides[k], on: false, defaultSilenced: false)
        engine.store.replaceOverride(instanceKey: k, with: off)
        let muted = EventOverrideDTO(action: EventAction.mute.rawValue, minutesBefore: 15, originKey: origin)
        XCTAssertEqual(engine.store.state.overrides[k], muted)
        XCTAssertEqual(try JSONDecoder().decode(EventOverrideDTO.self, from: JSONEncoder().encode(muted)), muted)
        engine.store.updateOverride(instanceKey: k) { $0 = EventOverrideDTO() }
        XCTAssertNil(engine.store.state.overrides[k])
    }

    func testMuteOfAnotherInstanceIsDroppedWhenRecurrenceEnds() async {
        let first = now + 2 * hour, next = first + 7 * 24 * hour
        calendar.eventsToReturn = [event(first, recurring: true), event(next, recurring: true)]
        await engine.resync(reason: "test")
        setOverride(next, EventOverrideDTO(action: EventAction.mute.rawValue))

        calendar.eventsToReturn = [event(first)]
        await engine.resync(reason: "test")
        await engine.resync(reason: "test")

        XCTAssertEqual(engine.store.state.overrides, [:])
        XCTAssertEqual(fake.booked.count, 1)
    }

    func testMuteOfDeletedInstanceIsDroppedWhenRecurrenceEndsLater() async {
        let first = now + 2 * hour, next = first + 7 * 24 * hour
        calendar.eventsToReturn = [event(first, recurring: true), event(next, recurring: true)]
        await engine.resync(reason: "test")
        setOverride(next, EventOverrideDTO(action: EventAction.mute.rawValue))
        calendar.eventsToReturn = [event(first, recurring: true)]
        await engine.resync(reason: "test")

        calendar.eventsToReturn = [event(first)]
        await engine.resync(reason: "test")

        XCTAssertEqual(engine.store.state.overrides, [:])
    }

    func testNoCalendarAccessKeepsOverrides() async {
        let thirty = EventOverrideDTO(minutesBefore: 30)
        // NOTE: カレンダーを読めた時なら消える、終わった回の指定で確かめる
        setOverride(now - 72 * hour, thirty)
        calendar.authorizationGranted = false

        await engine.resync(reason: "test")

        XCTAssertEqual(engine.store.state.overrides, [key(now - 72 * hour): thirty])
    }

    func testOpenedEventIsGoneAfterItMoved() async {
        calendar.eventsToReturn = [event(now + 2 * hour)]
        await engine.resync(reason: "test")
        XCTAssertFalse(openedEventIsGone(key(now + 2 * hour), from: engine.store.state.lastEvents))

        calendar.eventsToReturn = [event(now + 3 * hour)]
        await engine.resync(reason: "test")

        XCTAssertTrue(openedEventIsGone(key(now + 2 * hour), from: engine.store.state.lastEvents))
    }

    func testOpenedEventStaysWhenCalendarIsNotReadable() async {
        calendar.eventsToReturn = [event(now + 2 * hour)]
        await engine.resync(reason: "test")

        calendar.authorizationGranted = false
        calendar.eventsToReturn = []
        await engine.resync(reason: "test")
        XCTAssertFalse(openedEventIsGone(key(now + 2 * hour), from: engine.store.state.lastEvents))

        calendar.authorizationGranted = true
        await engine.resync(reason: "test")
        XCTAssertFalse(openedEventIsGone(key(now + 2 * hour), from: engine.store.state.lastEvents))
    }

    func testCarryReturnsNilWhenSharedCannotReadTheRequest() {
        let request = CarryRequest(overrides: [key(now): EventOverrideDTO(action: "BOGUS")], events: [], nowMillis: now,
                                   keepPastMillis: 86_400_000, fromMillis: now, untilMillis: now)
        XCTAssertNil(SharedDomain.carryOverrides(request))
    }

    func testOldStoreFileWithoutRecurringStillLoads() throws {
        let url = dir.appendingPathComponent("old.json")
        let json = """
        {"standaloneAlarms":[{"id":1,"hour":7,"minute":0}],
         "overrides":{"c1:e1:1800000000000":{"minutesBefore":30}},
         "lastEvents":[{"id":"e1","calendarId":"c1","title":"会議","description":"","location":"",
           "startMillis":1800000000000,"endMillis":1800003600000,"allDay":false,"calendarReminderMinutes":[]}]}
        """
        try Data(json.utf8).write(to: url)

        let store = Store(fileURL: url)

        XCTAssertEqual(store.state.standaloneAlarms.count, 1)
        XCTAssertEqual(store.state.overrides, ["c1:e1:1800000000000": EventOverrideDTO(minutesBefore: 30)])
        XCTAssertEqual(store.state.lastEvents.map(\.recurring), [nil])
    }
}
