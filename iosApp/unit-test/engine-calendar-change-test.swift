import XCTest
import EventKit
@testable import iosApp

private final class CalendarChangeFakeScheduler: AlarmScheduler {
    var usesRealAlarms: Bool { true }
    var authorizationGranted: Bool { true }
    var authorizationUndetermined: Bool { false }
    func requestAuthorization() async {}

    var booked: Set<String> = []
    /// schedule が呼ばれた順の instanceId
    var scheduledIds: [String] = []

    func schedule(_ inst: AlarmInstanceDTO, sound: String?) async throws -> String? {
        booked.insert(inst.id)
        scheduledIds.append(inst.id)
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

private final class CalendarChangeFakeCalendar: CalendarReading {
    var authorizationGranted = true
    var eventsToReturn: [CalendarEventDTO] = []
    func calendars() -> [CalendarSource] { [] }
    func events(from start: Date, to end: Date) -> [CalendarEventDTO] { eventsToReturn }
}

/// 見張りの登録の回数を数える
private final class CountingNotificationCenter: NotificationCenter, @unchecked Sendable {
    private(set) var addCount = 0

    override func addObserver(forName name: NSNotification.Name?, object obj: Any?, queue: OperationQueue?,
                              using block: @escaping @Sendable (Notification) -> Void) -> any NSObjectProtocol {
        addCount += 1
        return super.addObserver(forName: name, object: obj, queue: queue, using: block)
    }
}

/// 前面にいる間に端末のカレンダーが変わったら、まとめて1回だけ再同期すること (#259)
@MainActor
final class EngineCalendarChangeTests: XCTestCase {
    private let delay: UInt64 = 50_000_000
    private let hour: Int64 = 3_600_000
    /// NOTE: .default を使うと、端末のカレンダーの本物の知らせが混ざる
    private var center: CountingNotificationCenter!
    private var engine: Engine!
    private var fake: CalendarChangeFakeScheduler!
    private var calendar: CalendarChangeFakeCalendar!
    private var dir: URL!
    private var inFront = true

    override func setUp() async throws {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("calendar-change-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        center = CountingNotificationCenter()
        fake = CalendarChangeFakeScheduler()
        calendar = CalendarChangeFakeCalendar()
        engine = Engine(scheduler: fake, store: Store(fileURL: dir.appendingPathComponent("store.json")),
                        notifications: FakeNotificationCenter(), calendar: calendar)
        engine.bootMillis = nil
        inFront = true
    }

    override func tearDown() async throws {
        engine.stopCalendarChangeWatch()
        try? FileManager.default.removeItem(at: dir)
    }

    private func startWatch() {
        engine.startCalendarChangeWatch(center: center, delayNanos: delay) { [unowned self] in self.inFront }
    }

    private func postChange() { center.post(name: .EKEventStoreChanged, object: nil) }

    private var resyncCount: Int {
        engine.store.state.audit.filter { $0.type == "RESYNC" && $0.detail.hasPrefix("calendar change:") }.count
    }

    private func waitForResync(_ count: Int = 1) async throws {
        let deadline = Date().addingTimeInterval(3)
        while resyncCount < count && Date() < deadline { try await Task.sleep(nanoseconds: 20_000_000) }
    }

    private func settle() async throws { try await Task.sleep(nanoseconds: 300_000_000) }

    private func event(_ start: Int64) -> CalendarEventDTO {
        CalendarEventDTO(id: "e1", calendarId: "c1", title: "会議", startMillis: start, endMillis: start + hour, allDay: false)
    }

    func testCalendarChangeTriggersOneResync() async throws {
        startWatch()
        for _ in 0..<3 { postChange() }

        try await waitForResync()
        try await settle()

        XCTAssertEqual(resyncCount, 1)
    }

    func testMovedEventIsRebookedOnceAtTheNewTime() async throws {
        let start = Engine.nowMillis + 3 * hour
        calendar.eventsToReturn = [event(start)]
        await engine.resync(reason: "test")
        XCTAssertEqual(fake.booked.count, 1)
        startWatch()

        calendar.eventsToReturn = [event(start + hour)]
        postChange()
        try await waitForResync()

        XCTAssertEqual(fake.booked.count, 1)
        XCTAssertTrue(try XCTUnwrap(fake.booked.first).hasPrefix("ev:c1:e1:\(start + hour):"))

        postChange()
        try await waitForResync(2)

        XCTAssertEqual(resyncCount, 2)
        XCTAssertEqual(fake.scheduledIds.count, 2, "変わっていない予定を予約し直した")
    }

    func testLosingCalendarAccessKeepsTheReservation() async throws {
        calendar.eventsToReturn = [event(Engine.nowMillis + 3 * hour)]
        await engine.resync(reason: "test")
        let before = fake.booked
        XCTAssertEqual(before.count, 1)
        startWatch()

        calendar.authorizationGranted = false
        calendar.eventsToReturn = []
        postChange()
        try await waitForResync()

        XCTAssertEqual(resyncCount, 1)
        XCTAssertEqual(fake.booked, before)
    }

    func testChangeWhileInBackgroundDoesNotResync() async throws {
        inFront = false
        startWatch()
        postChange()
        try await settle()
        XCTAssertEqual(resyncCount, 0)
    }

    func testGoingToBackgroundDuringTheDelayCancelsTheResync() async throws {
        engine.startCalendarChangeWatch(center: center, delayNanos: 1_000_000_000) { [unowned self] in self.inFront }
        postChange()
        // NOTE: 知らせの受け口は次の回で走る。先に裏へ回すと、待つ前に捨てる経路を試してしまう
        try await Task.sleep(nanoseconds: 100_000_000)
        inFront = false
        try await Task.sleep(nanoseconds: 1_300_000_000)
        XCTAssertEqual(resyncCount, 0)
    }

    func testChangeAfterAResyncSchedulesAnotherResync() async throws {
        startWatch()
        postChange()
        try await waitForResync()
        postChange()
        try await waitForResync(2)
        XCTAssertEqual(resyncCount, 2)
    }

    func testStopEndsTheWatch() async throws {
        startWatch()
        engine.stopCalendarChangeWatch()
        postChange()
        try await settle()
        XCTAssertEqual(resyncCount, 0)
    }

    func testStartTwiceRegistersOnce() async throws {
        startWatch()
        startWatch()
        XCTAssertEqual(center.addCount, 1)
        postChange()
        try await waitForResync()
        try await settle()
        XCTAssertEqual(resyncCount, 1)
    }

    /// NOTE: 知らせのたびに数え直すと、待ち (60秒) も上限も終わらず、3秒たっても再同期が走らない
    func testChangesThatNeverPauseStillResyncAtTheLimit() async throws {
        engine.startCalendarChangeWatch(center: center, delayNanos: 60_000_000_000, maxDelayNanos: 500_000_000) {
            [unowned self] in self.inFront
        }
        let deadline = Date().addingTimeInterval(3)
        while resyncCount == 0 && Date() < deadline {
            postChange()
            try await Task.sleep(nanoseconds: 20_000_000)
        }
        XCTAssertGreaterThanOrEqual(resyncCount, 1)
    }
}
