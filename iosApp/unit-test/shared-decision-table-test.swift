import XCTest
@testable import iosApp

/// NOTE: リポジトリ直下 testdata/shared-decisions.json の「入力 -> 期待値」の表で、iOS が使う判定を確かめる (#302)。
/// 行の読み方の正本は shared の SharedDecisionTableTest.kt。知らない節は見ない
final class SharedDecisionTableTests: XCTestCase {
    private typealias Row = [String: Any]

    private func rows(_ key: String) throws -> [Row] {
        guard let url = Bundle(for: SharedDecisionTableTests.self).url(forResource: "shared-decisions", withExtension: "json") else {
            throw TableError("shared-decisions.json が束に無い。project.yml を確かめて xcodegen generate をやり直す")
        }
        let root = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? Row)
        let rows = try XCTUnwrap(root[key] as? [Row], "\(key) の節が表に無い")
        guard !rows.isEmpty else { throw TableError("\(key) の表が空") }
        return rows
    }

    private struct TableError: LocalizedError {
        let errorDescription: String?
        init(_ message: String) { errorDescription = message }
    }

    private func value<T>(_ row: Row, _ key: String, as type: T.Type = T.self) throws -> T {
        try XCTUnwrap(row[key] as? T, "\(row["name"] ?? "?") の \(key) が読めない")
    }

    private func millis(_ row: Row, _ key: String) throws -> Int64 {
        let date = try XCTUnwrap(ISO8601DateFormatter().date(from: value(row, key)), "\(key) の時刻が読めない")
        return Int64(date.timeIntervalSince1970 * 1000)
    }

    private struct Ring: Equatable {
        let triggerAtMillis: Int64
        let minutesBefore: Int
        let delivery: String
    }

    func testExpandEvents() throws {
        for row in try rows("expandEvents") {
            let name: String = try value(row, "name")
            let ev: Row = try value(row, "event")
            let start = try millis(ev, "start")
            let event = CalendarEventDTO(id: "e", calendarId: "c1", title: "会議", startMillis: start, endMillis: start + 3_600_000,
                                         allDay: try value(ev, "allDay"), calendarReminderMinutes: ev["reminders"] as? [Int] ?? [])
            let r: Row = try value(row, "rule")
            let rule = AlarmRuleDTO(minutesBefore: r["minutesBefore"] as? Int ?? 0, allDayMinutes: r["allDayMinutes"] as? Int ?? 540,
                                    extraOffsets: r["extraOffsets"] as? [Int] ?? [],
                                    startAction: r["startAction"] as? String ?? EventAction.alarm.rawValue)
            var overrides: [String: EventOverrideDTO] = [:]
            if let o = row["override"] as? Row {
                overrides[event.instanceKey] = EventOverrideDTO(action: o["action"] as? String, minutesBefore: o["minutesBefore"] as? Int)
            }
            let request = ExpandRequest(
                events: [event], calendarRules: ["c1": rule], overrides: overrides,
                nowMillis: try millis(row, "now"), horizonMillis: try millis(row, "horizon"), zoneId: "Asia/Tokyo",
                // NOTE: SharedBridge は「既定の通知」(-1) をこの値で解決する。c1 にはルールがあるので「何分前」には効かない
                defaultMinutesBefore: row["defaultReminderMinutes"] as? Int ?? 0,
                importEventReminders: row["importEventReminders"] as? Bool ?? false)
            let actual = try XCTUnwrap(SharedDomain.expand(request), "expandEvents: \(name)").instances
                .map { Ring(triggerAtMillis: $0.triggerAtMillis, minutesBefore: $0.minutesBefore, delivery: $0.delivery) }
            let expected = try value(row, "expected", as: [Row].self).map {
                Ring(triggerAtMillis: try millis($0, "trigger"), minutesBefore: try value($0, "minutesBefore"), delivery: try value($0, "delivery"))
            }
            XCTAssertEqual(actual, expected, "expandEvents: \(name)")
        }
    }

    func testRingStatus() throws {
        var skipped = 0
        for row in try rows("ringStatus") {
            let name: String = try value(row, "name")
            let i: Row = try value(row, "in")
            let e: Row = try value(row, "expected")
            let kind: String = try value(e, "kind")
            // WHY: iOS は端末のアラームの音量を読めないので、音量0が答えの行だけは作れない
            if kind == "ALARM_MUTED" { skipped += 1; continue }
            let s = RingStatusSummary(missingPermissions: try value(i, "missingPermissions"),
                                      recentMissed: try value(i, "recentMissed"), hasNextAlarm: try value(i, "hasNextAlarm"),
                                      allMuted: i["allMuted"] as? Bool ?? false)
            XCTAssertEqual(s.kind.rawValue, kind, "ringStatus kind: \(name)")
            XCTAssertEqual(s.shownMissingPermissions, try value(e, "missingPermissions"), "ringStatus missingPermissions: \(name)")
            XCTAssertEqual(s.shownRecentMissed, try value(e, "recentMissed"), "ringStatus recentMissed: \(name)")
            XCTAssertEqual(s.showPermissionBanner, try value(e, "showPermissionBanner"), "ringStatus showPermissionBanner: \(name)")
            XCTAssertEqual(s.showMissedBanner, try value(e, "showMissedBanner"), "ringStatus showMissedBanner: \(name)")
        }
        XCTAssertEqual(skipped, 1, "照合から外す行は「許可OKなら音量0が次」の1行だけ")
    }

    func testEventTypeFilter() throws {
        for row in try rows("eventTypeFilter") {
            let name: String = try value(row, "name")
            let f = row["filter"] as? Row ?? [:]
            var filter = EventTypeFilter()
            filter.birthday = f["birthday"] as? Bool ?? filter.birthday
            filter.absence = f["absence"] as? Bool ?? filter.absence
            filter.workplace = f["workplace"] as? Bool ?? filter.workplace
            filter.focusTime = f["focusTime"] as? Bool ?? filter.focusTime
            filter.task = f["task"] as? Bool ?? filter.task
            filter.event = f["event"] as? Bool ?? filter.event
            filter.free = f["free"] as? Bool ?? filter.free
            let ev: Row = try value(row, "event")
            let event = CalendarEventDTO(id: "e", calendarId: "c1", title: "会議", startMillis: 1_800_000_000_000, endMillis: 1_800_003_600_000,
                                         allDay: false, googleEventType: try value(ev, "googleEventType"),
                                         availability: try value(ev, "availability"))
            let override = (row["override"] as? Row).map { EventOverrideDTO(action: $0["action"] as? String) }
            let result = try XCTUnwrap(SharedDomain.eventFilters(FilterRequest(
                events: [event], overrides: override.map { [event.instanceKey: $0] } ?? [:],
                inviteFilter: InviteFilter(), eventTypeFilter: filter)), "eventTypeFilter: \(name)")
            XCTAssertEqual(result.blocked[event.instanceKey] == nil, try value(row, "expected"), "eventTypeFilter: \(name)")
        }
    }

    func testClockMath() throws {
        let japan = Locale(identifier: "ja_JP")
        for row in try rows("snoozeClock") {
            let minute: Int = try value(row, "alarmMinuteOfDay")
            let snooze: Int = try value(row, "snoozeMinutes")
            XCTAssertEqual(PreviewClock.clock(minute + snooze, locale: japan), try value(row, "expected"), "snoozeClock: \(row["name"] ?? "?")")
        }
        for row in try rows("ringClock") {
            let minute: Int = try value(row, "eventMinuteOfDay")
            let before: Int = try value(row, "minutesBefore")
            XCTAssertEqual(PreviewClock.clock(minute - before, locale: japan), try value(row, "expected"), "ringClock: \(row["name"] ?? "?")")
        }
    }
}
