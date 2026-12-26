import EventKit
import XCTest
@testable import iosApp

/// 終日の予定を、端末の時間帯に関わらず当日に鳴らす (#276, #239)
final class AllDayContractTests: XCTestCase {
    private let day: Int64 = 86_400_000

    private func at(_ iso: String) throws -> Int64 {
        Int64(try XCTUnwrap(ISO8601DateFormatter().date(from: iso)).timeIntervalSince1970 * 1000)
    }

    private func zone(_ id: String) throws -> TimeZone { try XCTUnwrap(TimeZone(identifier: id)) }

    private func event(_ start: Int64, end: Int64? = nil, allDay: Bool = true) -> CalendarEventDTO {
        CalendarEventDTO(id: "e1", calendarId: "c1", title: "出張", startMillis: start, endMillis: end ?? start + day - 1000, allDay: allDay)
    }

    func testLocalMidnightBecomesTheSameDayInUTC() throws {
        let nov12 = try at("2026-11-12T00:00:00Z")
        XCTAssertEqual(AllDay.contractStart(fromEventKit: try at("2026-11-11T15:00:00Z"), zone: try zone("Asia/Tokyo")), nov12)
        XCTAssertEqual(AllDay.contractStart(fromEventKit: try at("2026-11-12T08:00:00Z"), zone: try zone("America/Los_Angeles")), nov12)
        XCTAssertEqual(AllDay.contractStart(fromEventKit: nov12, zone: try zone("Asia/Tokyo")), nov12)
    }

    func testDayIsKeptThereAndBackInEveryZone() throws {
        let nov12 = try at("2026-11-12T00:00:00Z")
        for id in ["Asia/Tokyo", "America/Los_Angeles", "Pacific/Kiritimati", "Pacific/Pago_Pago", "Asia/Kolkata", "UTC"] {
            let local = AllDay.localMidnight(ofContract: nov12, zone: try zone(id))
            XCTAssertEqual(AllDay.contractStart(fromEventKit: local, zone: try zone(id)), nov12, id)
        }
    }

    func testEndIsTheMidnightAfterTheLastDay() throws {
        let tokyo = try zone("Asia/Tokyo")
        let (nov12, nov13) = (try at("2026-11-12T00:00:00Z"), try at("2026-11-13T00:00:00Z"))
        // 終わりが 23:59:59・次の日の0時・開始と同じ、のどれで届いても1日の予定
        for end in ["2026-11-12T14:59:59Z", "2026-11-12T15:00:00Z", "2026-11-11T15:00:00Z"] {
            XCTAssertEqual(AllDay.contractEnd(fromEventKit: try at(end), contractStart: nov12, zone: tokyo), nov13, end)
        }
        XCTAssertEqual(AllDay.contractEnd(fromEventKit: try at("2026-11-14T14:59:59Z"), contractStart: nov12, zone: tokyo), try at("2026-11-15T00:00:00Z"))
    }

    func testAllDayEventFromEventKitRingsOnItsOwnDay() throws {
        let tokyo = try zone("Asia/Tokyo")
        func rings(_ e: CalendarEventDTO) throws -> [Int64] {
            let now = try at("2026-11-10T00:00:00Z")
            return try XCTUnwrap(SharedDomain.expand(ExpandRequest(
                events: [e], nowMillis: now, horizonMillis: now + 14 * day, zoneId: "Asia/Tokyo"))).instances.map(\.triggerAtMillis)
        }
        // 日本時間 11/12 9:00
        XCTAssertEqual(try rings(event(AllDay.contractStart(fromEventKit: try at("2026-11-11T15:00:00Z"), zone: tokyo))), [try at("2026-11-12T00:00:00Z")])
        // 直さずに渡すと 11/11 9:00 に鳴る
        XCTAssertEqual(try rings(event(try at("2026-11-11T15:00:00Z"))), [try at("2026-11-11T00:00:00Z")])
    }

    /// 端末の EventKit が返す値そのものを、読み取りの口に通す
    func testReaderReturnsTheContractFormForARealEKEvent() throws {
        let store = EKEventStore()
        var local = Calendar(identifier: .gregorian)
        local.timeZone = .current
        let start = try XCTUnwrap(local.date(from: DateComponents(year: 2026, month: 11, day: 12)))
        let ev = EKEvent(eventStore: store)
        ev.title = "出張"
        ev.isAllDay = true
        ev.startDate = start
        ev.endDate = start
        let dto = EventKitReader.dto(from: ev, calendar: EKCalendar(for: .event, eventStore: store))
        XCTAssertEqual(dto.startMillis, try at("2026-11-12T00:00:00Z"))
        XCTAssertEqual(dto.endMillis, try at("2026-11-13T00:00:00Z"))
        XCTAssertEqual(dto.displayStartMillis, Int64(start.timeIntervalSince1970 * 1000))
    }

    func testImportedAllDayEventIsSavedOnTheLocalDay() throws {
        let la = try zone("America/Los_Angeles")
        let one = try XCTUnwrap(EventKitReader.allDayRange(startIso: "2026-11-12", endIso: nil, zone: la))
        XCTAssertEqual(one.start.timeIntervalSince1970 * 1000, Double(try at("2026-11-12T08:00:00Z")))
        XCTAssertEqual(one.end.timeIntervalSince1970 * 1000, Double(try at("2026-11-13T07:59:59Z")))
        let three = try XCTUnwrap(EventKitReader.allDayRange(startIso: "2026-11-12", endIso: "2026-11-14", zone: la))
        XCTAssertEqual(three.end.timeIntervalSince1970 * 1000, Double(try at("2026-11-15T07:59:59Z")))
        XCTAssertNil(EventKitReader.allDayRange(startIso: "あした", endIso: nil, zone: la))
    }

    // MARK: - 前の版の保存データ

    private func oldData(_ s: Store.Persisted) throws -> Data {
        var json = try XCTUnwrap(JSONSerialization.jsonObject(with: JSONEncoder().encode(s)) as? [String: Any])
        json["allDayContract"] = nil
        return try JSONSerialization.data(withJSONObject: json)
    }

    private func oldState(_ e: CalendarEventDTO, row: InstanceState? = nil) -> Store.Persisted {
        var s = Store.Persisted()
        s.lastEvents = [e]
        s.overrides = [e.instanceKey: EventOverrideDTO(minutesBefore: 30)]
        if let row {
            let id = "ev:\(e.instanceKey):b0"
            s.scheduled = [id: ScheduledRecord(instance: AlarmInstanceDTO(id: id, triggerAtMillis: e.startMillis, title: e.title, kind: "EVENT", eventId: e.instanceKey), state: row)]
        }
        return s
    }

    func testOldSavedDataIsConvertedOnceWithItsOverride() throws {
        let tokyo = try zone("Asia/Tokyo")
        let nov12 = try at("2026-11-12T00:00:00Z")
        let s = try XCTUnwrap(Store.decodePersisted(try oldData(oldState(event(try at("2026-11-11T15:00:00Z")))), zone: tokyo))
        XCTAssertEqual(s.lastEvents.map(\.startMillis), [nov12])
        XCTAssertEqual(s.lastEvents.map(\.endMillis), [nov12 + day])
        XCTAssertEqual(s.overrides, ["c1:e1:\(nov12)": EventOverrideDTO(minutesBefore: 30)])
        XCTAssertEqual(s.allDayContract, 1)

        let again = try XCTUnwrap(Store.decodePersisted(JSONEncoder().encode(s), zone: try zone("America/Los_Angeles")))
        XCTAssertEqual(again.lastEvents, s.lastEvents)
        XCTAssertEqual(again.overrides, s.overrides)
    }

    func testOldDayIsKeptWhenTheZoneChangedBeforeTheUpdate() throws {
        let nov12 = try at("2026-11-12T00:00:00Z")
        let s = try XCTUnwrap(Store.decodePersisted(try oldData(oldState(event(try at("2026-11-11T15:00:00Z")))), zone: try zone("America/Los_Angeles")))
        XCTAssertEqual(s.lastEvents.map(\.startMillis), [nov12])
        XCTAssertEqual(AllDayMigration.legacyContractStart(try at("2026-11-12T08:00:00Z"), zone: try zone("Asia/Tokyo")), nov12)
        XCTAssertEqual(AllDayMigration.legacyContractStart(try at("2026-11-11T11:00:00Z"), zone: try zone("Asia/Tokyo")), nov12, "夏のニュージーランド")
        XCTAssertEqual(AllDayMigration.legacyContractStart(try at("2026-11-11T10:15:00Z"), zone: try zone("Asia/Tokyo")), nov12, "夏のチャタム諸島")
        XCTAssertEqual(AllDayMigration.legacyContractStart(try at("2026-11-12T10:00:00Z"), zone: try zone("Asia/Tokyo")), nov12, "ハワイ")
    }

    func testStoppedRowMovesOnlyWhereItRangOnTheRightDay() throws {
        let newId = "ev:c1:e1:\(try at("2026-11-12T00:00:00Z")):b0"
        func ids(_ start: String, _ zoneId: String, _ state: InstanceState) throws -> [String] {
            let old = oldState(event(try at(start)), row: state)
            return try XCTUnwrap(Store.decodePersisted(try oldData(old), zone: try zone(zoneId))).scheduled.map(\.key)
        }
        XCTAssertEqual(try ids("2026-11-12T08:00:00Z", "America/Los_Angeles", .dismissed), [newId])
        XCTAssertNotEqual(try ids("2026-11-11T15:00:00Z", "Asia/Tokyo", .dismissed), [newId])
        XCTAssertNotEqual(try ids("2026-11-12T08:00:00Z", "America/Los_Angeles", .pending), [newId])
    }

    func testRingingOrSnoozedRowKeepsItsReservationAndIsNotRungAgain() throws {
        let old = event(try at("2026-11-12T08:00:00Z"))
        let oldId = "ev:\(old.instanceKey):b0"
        let newKey = "c1:e1:\(try at("2026-11-12T00:00:00Z"))"
        let again = AlarmInstanceDTO(id: "ev:\(newKey):b0", triggerAtMillis: old.startMillis, title: old.title, kind: "EVENT", eventId: newKey)
        for state in [InstanceState.fired, .snoozed] {
            let s = try XCTUnwrap(Store.decodePersisted(try oldData(oldState(old, row: state)), zone: try zone("America/Los_Angeles")))
            XCTAssertEqual(s.scheduled.map(\.key), [oldId], "OS の予約の識別子は id から作る")
            XCTAssertEqual(s.scheduled[oldId]?.instance.eventId, newKey)
            XCTAssertEqual(Engine.legacyRowId(sameOccurrenceAs: again, in: s.scheduled), oldId)
            var retimed = again
            retimed.triggerAtMillis += 3_600_000
            XCTAssertNil(Engine.legacyRowId(sameOccurrenceAs: retimed, in: s.scheduled), "時刻を変えた回は鳴らす")
        }
    }

    func testRowThatRangADayEarlyDoesNotSilenceTheRightDay() throws {
        let old = event(try at("2026-11-11T15:00:00Z"))
        let s = try XCTUnwrap(Store.decodePersisted(try oldData(oldState(old, row: .fired)), zone: try zone("Asia/Tokyo")))
        let newKey = "c1:e1:\(try at("2026-11-12T00:00:00Z"))"
        let right = AlarmInstanceDTO(id: "ev:\(newKey):b0", triggerAtMillis: old.startMillis, title: old.title, kind: "EVENT", eventId: newKey)
        XCTAssertNil(Engine.legacyRowId(sameOccurrenceAs: right, in: s.scheduled))
    }

    func testTimedEventIsUntouched() throws {
        let timed = event(try at("2026-11-11T15:00:00Z"), end: try at("2026-11-11T16:00:00Z"), allDay: false)
        let s = try XCTUnwrap(Store.decodePersisted(try oldData(oldState(timed)), zone: try zone("Asia/Tokyo")))
        XCTAssertEqual(s.lastEvents, [timed])
        XCTAssertEqual(Array(s.overrides.keys), [timed.instanceKey])
        XCTAssertEqual([timed.displayStartMillis, timed.displayEndMillis], [timed.startMillis, timed.endMillis])
        XCTAssertNil(timed.legacyInstanceKey())
    }
}
