import SharedKit
import XCTest
@testable import iosApp

/// 診断の記録の共有 (#287)
@MainActor
final class DiagnosticShareTests: XCTestCase {
    private func report(_ state: Store.Persisted, items: [DiagnosisItem] = []) throws -> String {
        try XCTUnwrap(SharedDomain.diagnosticReport(DiagnosticShare.collect(
            state: state, items: items,
            ringStatus: RingStatusSummary(missingPermissions: 0, recentMissed: 0, hasNextAlarm: false, allMuted: true),
            usesRealAlarms: true, nowMillis: 1_800_000_000_000)))
    }

    func testReportHasTheStateButNeverATitle() throws {
        var s = Store.Persisted()
        s.muteAll = true
        s.standaloneAlarms = [StandaloneAlarmDTO(id: 1, hour: 7, minute: 0, label: "朝活")]
        s.lastEvents = [CalendarEventDTO(id: "e", calendarId: "c", title: "歯医者", startMillis: 0, endMillis: 1, allDay: false)]
        s.audit = [
            AuditEntry(id: 1, atMillis: 1000, type: "RESYNC", detail: "launch: desired=1 sched=1 cancel=0"),
            // 予定が消えて、どの一覧にも題が残っていない記録
            AuditEntry(id: 2, atMillis: 2000, type: "MISSED", detail: "消えた予定 @11/16 08:00"),
            AuditEntry(id: 3, atMillis: 3000, type: "ERROR", detail: "歯医者 failed"),
            AuditEntry(id: 4, atMillis: 4000, type: "ALARM_OFF", detail: "単発アラーム消費で停止: 朝活 (id=1)"),
        ]
        let text = try report(s, items: [DiagnosisItem(id: "calendar", state: .ng, title: "カレンダー", detail: "", fix: nil)])
        for line in ["platform: ios", "ring_status: ALL_MUTED", "mute_all: true", "- calendar: NG", "- rings_with: alarmkit",
                     "| [title] @11/16 08:00", "| [title] failed", "| [title] (id=1)", " via=launch"] {
            XCTAssertTrue(text.contains(line), line)
        }
        for title in ["朝活", "歯医者", "消えた予定"] { XCTAssertFalse(text.contains(title), title) }
    }

    func testLogMergesTheSevenDayHistoryWithoutDoubles() {
        func entry(_ id: Int64) -> AuditEntry { AuditEntry(id: id, atMillis: id * 1000, type: "DISMISS", detail: "") }
        var s = Store.Persisted()
        s.audit = [entry(2), entry(3)]
        s.ringHistory = [entry(1), entry(2)]
        XCTAssertEqual(DiagnosticShare.mergedLog(s).map(\.id), [3, 2, 1])
    }

    func testTitleEndingLikeATimeIsHiddenInAnOldLogRow() throws {
        let title = "相談 @11/16 08:00"
        var s = Store.Persisted()
        // 前の版の監査ログは題の欄が無く、更新の時に作り直した7日の記録にだけ題がある
        s.audit = [AuditEntry(id: 2, atMillis: 2000, type: "DISMISS_OFFAPP", detail: title)]
        s.ringHistory = [AuditEntry(id: 2, atMillis: 2000, type: "DISMISS_OFFAPP", detail: title, title: title)]
        let text = try report(s)
        XCTAssertTrue(text.contains("title=[title] | [title]"), text)
        XCTAssertFalse(text.contains("11/16 08:00"), text)
    }

    func testBlankTitlesAreNotUsedForHiding() {
        var s = Store.Persisted()
        s.standaloneAlarms = [StandaloneAlarmDTO(id: 1, hour: 7, minute: 0, label: " ")]
        XCTAssertEqual(DiagnosticShare.knownTitles(s), [])
    }

    func testBrokenRequestReturnsEmptyInsteadOfCrashing() {
        XCTAssertEqual(SharedBridge.shared.diagnosticReport(requestJson: "{"), "")
    }
}
