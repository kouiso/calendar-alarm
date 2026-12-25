import XCTest
import SwiftUI
@testable import iosApp

/// 手動の取り込み直しの、2度押しと結果の出し方 (#218, #222)
@MainActor
final class ManualSyncTests: XCTestCase {
    private let booked = Engine.ResyncResult(bookedIds: [], firstUnbookedMillis: [:])
    private let failedNote: LocalizedStringKey = "取り込み直せませんでした。もう一度押してください。"

    private func note(_ sync: ManualSync) -> LocalizedStringKey? {
        CalendarActionRows(status: sync.status, onResync: {}, onAbout: {}).note
    }

    private func waitUntilFinished(_ sync: ManualSync) async throws {
        for _ in 0..<200 where sync.status.phase == .running { try await Task.sleep(nanoseconds: 10_000_000) }
        XCTAssertNotEqual(sync.status.phase, .running)
    }

    func testSecondRequestIsIgnoredWhileRunning() async throws {
        let sync = ManualSync(calendarReadable: { true }, minimumRunning: .zero)
        var runs = 0
        var release: CheckedContinuation<Void, Never>?
        let resync: @MainActor () async -> Engine.ResyncResult? = {
            runs += 1
            await withCheckedContinuation { release = $0 }
            return self.booked
        }
        XCTAssertTrue(sync.request(resync))
        // NOTE: 1回目の中身がまだ始まっていない時の2度押し
        XCTAssertFalse(sync.request(resync))
        for _ in 0..<200 where release == nil { try await Task.sleep(nanoseconds: 10_000_000) }
        XCTAssertFalse(sync.request(resync))
        XCTAssertNil(note(sync))
        release?.resume()
        try await waitUntilFinished(sync)
        XCTAssertEqual(runs, 1)
        XCTAssertEqual(sync.status.phase, .done)
        XCTAssertNotNil(sync.status.finishedAt)
    }

    func testNilResultShowsFailureAndCanBePressedAgain() async throws {
        let sync = ManualSync(calendarReadable: { true }, minimumRunning: .zero)
        sync.request { nil }
        try await waitUntilFinished(sync)
        XCTAssertEqual(sync.status.phase, .failed)
        XCTAssertEqual(note(sync), failedNote)
        XCTAssertTrue(sync.request { self.booked })
        try await waitUntilFinished(sync)
        XCTAssertEqual(sync.status.phase, .done)
        XCTAssertNotEqual(note(sync), failedNote)
    }

    func testMissingPermissionIsNotReportedAsImported() async throws {
        let sync = ManualSync(calendarReadable: { false }, minimumRunning: .zero)
        sync.request { self.booked }
        try await waitUntilFinished(sync)
        XCTAssertEqual(sync.status.phase, .noCalendarPermission)
        XCTAssertNil(sync.status.finishedAt)
        XCTAssertEqual(note(sync), "カレンダーの許可が無いので、予定を取り込めません。")
    }

    func testRunningMarkStaysForAtLeastTheMinimum() async throws {
        let sync = ManualSync(calendarReadable: { true })
        let began = ContinuousClock.now
        sync.request { self.booked }
        try await waitUntilFinished(sync)
        XCTAssertGreaterThanOrEqual(ContinuousClock.now - began, .milliseconds(400))
    }

    func testEachFinishHasItsOwnMessage() {
        XCTAssertNil(ManualSyncStatus(phase: .idle).message)
        XCTAssertNil(ManualSyncStatus(phase: .running).message)
        let texts = [ManualSyncStatus.Phase.done, .noCalendarPermission, .failed]
            .compactMap { ManualSyncStatus(phase: $0).message.map { String(localized: $0) } }
        XCTAssertEqual(Set(texts).count, 3)
    }

    func testNoteShowsTheDateOnceTheDayHasChanged() throws {
        let at = try XCTUnwrap(Calendar.current.date(from: DateComponents(year: 2026, month: 12, day: 24, hour: 14, minute: 5)))
        func note(hoursLater: Double) -> LocalizedStringKey? {
            CalendarActionRows(status: ManualSyncStatus(phase: .done, finishedAt: at), onResync: {}, onAbout: {},
                               today: at.addingTimeInterval(hoursLater * 3600)).note
        }
        let time = Date.FormatStyle.dateTime.hour().minute()
        XCTAssertEqual(note(hoursLater: 9), "取り込み直しました（\(at, format: time)）")
        XCTAssertEqual(note(hoursLater: 10), "取り込み直しました（\(at, format: time.month(.defaultDigits).day())）")
        XCTAssertNotEqual(note(hoursLater: 9), note(hoursLater: 10))
    }

    func testSavedAlarmNoticeReplacesTheSyncResult() {
        let toast = ToastCenter()
        toast.show("取り込み直しました。")
        toast.show(text: "明日 7:00 に鳴ります")
        XCTAssertEqual(toast.text, "明日 7:00 に鳴ります")
    }

    func testLaterToastIsNotHiddenByTheEarlierOne() async throws {
        let toast = ToastCenter(visible: .milliseconds(400))
        toast.show("地点を保存しました")
        try await Task.sleep(for: .milliseconds(250))
        toast.show("取り込み直しました。")
        try await Task.sleep(for: .milliseconds(250))
        XCTAssertEqual(toast.text, String(localized: "取り込み直しました。"))
        try await Task.sleep(for: .milliseconds(400))
        XCTAssertNil(toast.text)
    }
}
