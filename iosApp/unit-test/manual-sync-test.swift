import XCTest
import SwiftUI
@testable import iosApp

/// 手動の取り込み直しの、2度押しと結果の出し方 (#218, #222)
@MainActor
final class ManualSyncTests: XCTestCase {
    private let done = Engine.ResyncOutcome.done(Engine.ResyncResult(bookedIds: [], firstUnbookedMillis: [:]))
    private let failedNote: LocalizedStringKey = "取り込み直せませんでした。もう一度押してください。"

    private func note(_ sync: ManualSync) -> LocalizedStringKey? {
        CalendarActionRows(status: sync.status, onResync: {}, onAbout: {}).note
    }

    private func waitUntilFinished(_ sync: ManualSync) async throws {
        for _ in 0..<200 where sync.status.phase == .running { try await Task.sleep(nanoseconds: 10_000_000) }
        XCTAssertNotEqual(sync.status.phase, .running)
    }

    func testSecondRequestIsIgnoredWhileRunning() async throws {
        let sync = ManualSync(minimumRunning: .zero)
        var runs = 0
        var release: CheckedContinuation<Void, Never>?
        let resync: @MainActor () async -> Engine.ResyncOutcome = {
            runs += 1
            await withCheckedContinuation { release = $0 }
            return self.done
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

    func testFailedOutcomeShowsFailureAndCanBePressedAgain() async throws {
        let sync = ManualSync(minimumRunning: .zero)
        sync.request { .failed(.expand) }
        try await waitUntilFinished(sync)
        XCTAssertEqual(sync.status.phase, .failed)
        XCTAssertEqual(note(sync), failedNote)
        XCTAssertTrue(sync.request { self.done })
        try await waitUntilFinished(sync)
        XCTAssertEqual(sync.status.phase, .done)
        XCTAssertNotEqual(note(sync), failedNote)
    }

    func testMissingPermissionIsNotReportedAsImported() async throws {
        let sync = ManualSync(minimumRunning: .zero)
        sync.request { .done(Engine.ResyncResult(bookedIds: [], firstUnbookedMillis: [:], calendarRead: false, refusedIds: ["ev:2"])) }
        try await waitUntilFinished(sync)
        XCTAssertEqual(sync.status.phase, .noCalendarPermission)
        XCTAssertNil(sync.status.finishedAt)
        XCTAssertEqual(note(sync), "カレンダーの許可が無いので、予定を取り込めません。")
    }

    func testRefusedBookingIsNeverReportedAsImported() async throws {
        let sync = ManualSync(minimumRunning: .zero)
        sync.request { .done(Engine.ResyncResult(bookedIds: ["ev:1"], firstUnbookedMillis: [:], refusedIds: ["ev:2"], changed: true)) }
        try await waitUntilFinished(sync)
        XCTAssertEqual(sync.status.phase, .refused)
        XCTAssertNil(sync.status.finishedAt)
        XCTAssertEqual(note(sync), "予約できなかったアラームがあります。")
        XCTAssertEqual(sync.status.message.map { String(localized: $0) }, String(localized: "予約できなかったアラームがあります。"))

        sync.request { .done(Engine.ResyncResult(bookedIds: [], firstUnbookedMillis: [:], refusedIds: ["ev:2"], refusedForPermission: true)) }
        try await waitUntilFinished(sync)
        XCTAssertEqual(note(sync), "予約できなかったアラームがあります。許可を確かめてください。")
        XCTAssertEqual(sync.status.message.map { String(localized: $0) },
                       String(localized: "予約できなかったアラームがあります。許可を確かめてください。"))
    }

    func testDoneSaysWhetherAlarmsChanged() async throws {
        let sync = ManualSync(minimumRunning: .zero)
        for (changed, expected) in [(true, "取り込み直しました。アラームを更新しました。"), (false, "取り込み直しました。変更はありません。")]
            as [(Bool, LocalizedStringResource)] {
            sync.request { .done(Engine.ResyncResult(bookedIds: [], firstUnbookedMillis: [:], changed: changed)) }
            try await waitUntilFinished(sync)
            XCTAssertEqual(sync.status.phase, .done)
            XCTAssertEqual(sync.status.message.map { String(localized: $0) }, String(localized: expected))
        }
    }

    func testRunningMarkStaysForAtLeastTheMinimum() async throws {
        let sync = ManualSync()
        let began = ContinuousClock.now
        sync.request { self.done }
        try await waitUntilFinished(sync)
        XCTAssertGreaterThanOrEqual(ContinuousClock.now - began, .milliseconds(400))
    }

    func testEachFinishHasItsOwnMessage() {
        XCTAssertNil(ManualSyncStatus(phase: .idle).message)
        XCTAssertNil(ManualSyncStatus(phase: .running).message)
        let texts = [ManualSyncStatus.Phase.done, .noCalendarPermission, .refused, .failed]
            .compactMap { ManualSyncStatus(phase: $0).message.map { String(localized: $0) } }
        XCTAssertEqual(Set(texts).count, 4)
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
        toast.show("取り込み直しました。変更はありません。")
        toast.show(text: "明日 7:00 に鳴ります")
        XCTAssertEqual(toast.text, "明日 7:00 に鳴ります")
    }

    /// 前の知らせの時間切れは、次の知らせに替わった後に来る
    func testLaterToastIsNotHiddenByTheEarlierOne() async {
        var timeouts: [CheckedContinuation<Void, Never>] = []
        let toast = ToastCenter(wait: { _ in
            await withCheckedContinuation { timeouts.append($0) }
            try Task.checkCancellation()
        })
        toast.show("地点を保存しました")
        let first = toast.hiding
        while timeouts.isEmpty { await Task.yield() }
        toast.show("取り込み直しました。変更はありません。")
        let second = toast.hiding
        while timeouts.count < 2 { await Task.yield() }
        timeouts[0].resume()
        await first?.value
        XCTAssertEqual(toast.text, String(localized: "取り込み直しました。変更はありません。"))
        timeouts[1].resume()
        await second?.value
        XCTAssertNil(toast.text)
    }

    /// 3秒が過ぎたのと同時に次の知らせへ替わると、待ちは取り消しで投げずに、ふつうに終わる
    func testLaterToastIsNotHiddenByAWaitThatHadAlreadyEnded() async {
        var timeouts: [CheckedContinuation<Void, Never>] = []
        let toast = ToastCenter(wait: { _ in await withCheckedContinuation { timeouts.append($0) } })
        toast.show("地点を保存しました")
        let first = toast.hiding
        while timeouts.isEmpty { await Task.yield() }
        timeouts[0].resume()
        toast.show("取り込み直しました。変更はありません。")
        let second = toast.hiding
        await first?.value
        XCTAssertEqual(toast.text, String(localized: "取り込み直しました。変更はありません。"))
        while timeouts.count < 2 { await Task.yield() }
        timeouts[1].resume()
        await second?.value
        XCTAssertNil(toast.text)
    }

    /// 鳴動画面の裏で出すと、見えないまま3秒で消える
    func testToastWaitsUntilTheRingingScreenCloses() async {
        var waits = 0
        let toast = ToastCenter(wait: { _ in waits += 1 })
        toast.covered = true
        toast.show("取り込みに時間がかかっています。終わったら知らせます。")
        toast.show("取り込み直しました。変更はありません。")
        XCTAssertNil(toast.text)
        XCTAssertNil(toast.hiding)
        toast.covered = false
        XCTAssertEqual(toast.text, String(localized: "取り込み直しました。変更はありません。"))
        await toast.hiding?.value
        XCTAssertEqual(waits, 1)
        XCTAssertNil(toast.text)
        toast.covered = true
        toast.covered = false
        XCTAssertNil(toast.text, "1回だけ")
    }

    /// 出た直後に鳴り始めると、残りの時間が鳴動画面の裏で過ぎる
    func testToastShownJustBeforeRingingComesBackAfterwards() async {
        let toast = ToastCenter(wait: { _ in try await Task.sleep(for: .seconds(60)) })
        toast.show("地点を保存しました")
        toast.covered = true
        XCTAssertNil(toast.text)
        toast.covered = false
        XCTAssertEqual(toast.text, String(localized: "地点を保存しました"))
        toast.dismiss()
    }

    /// 予約がとても遅い時は、押せるようになった後に前の回の答えが返る
    func testLateRefusalOfAnEarlierPressIsSilentAndKeepsTheLaterOneWaiting() async {
        var ringAt = 0.0
        let mark = Binding(get: { ringAt }, set: { ringAt = $0 })
        var latestAt = 0.0
        let latest = Binding(get: { latestAt }, set: { latestAt = $0 })
        var answers: [CheckedContinuation<Engine.TimerBooking, Never>] = []
        var told: [String] = []
        func press(now: Int64) -> Task<Void, Never> {
            TestRingButton.press(mark, latest: latest, now: now) {
                await withCheckedContinuation { answers.append($0) }
            } onRefused: {
                told.append(String(localized: $0))
            }
        }
        let first = press(now: 0)
        while answers.isEmpty { await Task.yield() }
        // 10秒が過ぎて押せるようになり、もう一度押した
        ringAt = 0
        let second = press(now: 20_000)
        while answers.count < 2 { await Task.yield() }
        answers[0].resume(returning: .failed)
        await first.value
        XCTAssertEqual(ringAt, 30_000, "後の回の待ち")
        XCTAssertEqual(told, [], "後の回が失敗したように見える")
        answers[1].resume(returning: .refusedForPermission)
        await second.value
        XCTAssertEqual(ringAt, 0)
        XCTAssertEqual(told, [String(localized: TestRingButton.refusedMessage)])
    }

    func testLateRefusalIsSilentAfterTheLaterPressFinishedWaiting() async {
        var ringAt = 0.0
        var latestAt = 0.0
        var told: [String] = []
        await TestRingButton.press(
            Binding(get: { ringAt }, set: { ringAt = $0 }), latest: Binding(get: { latestAt }, set: { latestAt = $0 }), now: 0
        ) {
            // 答えを待つ間に、押し直した回が 10秒を待ち終えた
            latestAt = 30_000
            ringAt = 0
            return .failed
        } onRefused: {
            told.append(String(localized: $0))
        }.value
        XCTAssertEqual(told, [], "後の回が失敗したように見える")
    }

    func testLateRefusalIsToldWhenNotPressedAgain() async {
        var ringAt = 0.0
        var latestAt = 0.0
        var told: [String] = []
        await TestRingButton.press(
            Binding(get: { ringAt }, set: { ringAt = $0 }), latest: Binding(get: { latestAt }, set: { latestAt = $0 }), now: 0
        ) {
            ringAt = 0
            return .failed
        } onRefused: {
            told.append(String(localized: $0))
        }.value
        XCTAssertEqual(told, [String(localized: TestRingButton.failedMessage)])
    }
}
