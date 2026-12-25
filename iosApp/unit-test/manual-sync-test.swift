import XCTest
import SwiftUI
@testable import iosApp

/// 手動の取り込み直しの、2度押しと結果の出し方 (#218)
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
        let sync = ManualSync()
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
        let sync = ManualSync()
        sync.request { nil }
        try await waitUntilFinished(sync)
        XCTAssertEqual(sync.status.phase, .failed)
        XCTAssertEqual(note(sync), failedNote)
        XCTAssertTrue(sync.request { self.booked })
        try await waitUntilFinished(sync)
        XCTAssertEqual(sync.status.phase, .done)
        XCTAssertNotEqual(note(sync), failedNote)
    }
}
