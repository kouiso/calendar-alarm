import XCTest
@testable import iosApp

/// タイマーで選べる分と、ストップウォッチで見せるラップ (#415)
@MainActor
final class TimerChoicesTests: XCTestCase {
    func testMinuteChoicesAreOneToNinety() {
        XCTAssertEqual(TimerFace.minuteChoices, Array(1...90))
    }

    func testVisibleLapsNewestFirstUpToFive() {
        XCTAssertEqual(StopwatchFace.visibleLaps([6, 5, 4, 3, 2, 1]).map(\.number), [6, 5, 4, 3, 2])
        XCTAssertEqual(StopwatchFace.visibleLaps([6, 5, 4, 3, 2, 1]).map(\.time), [6, 5, 4, 3, 2])
    }

    func testVisibleLapsUnderLimit() {
        XCTAssertEqual(StopwatchFace.visibleLaps([2, 1]), [.init(number: 2, time: 2), .init(number: 1, time: 1)])
    }

    func testVisibleLapsEmpty() {
        XCTAssertEqual(StopwatchFace.visibleLaps([]), [])
    }

    func testLapTitleFollowsTheLanguage() {
        XCTAssertEqual(StopwatchFace.lapTitle(3), "Lap 3:")
    }

    /// 板の CSS: 細い目盛り 60本 (108.5〜116) と、太い目盛り 12本 (102.5〜116) (#343)
    func testTicksMatchBoard() {
        let minor = NightClockGeometry.ticks.filter { !$0.major }
        let major = NightClockGeometry.ticks.filter(\.major)
        XCTAssertEqual(minor.map(\.angleDeg), (0..<60).map { CGFloat($0) * 6 })
        XCTAssertEqual(major.map(\.angleDeg), (0..<12).map { CGFloat($0) * 30 })
        XCTAssertTrue(minor.allSatisfy { $0.inner == 108.5 && $0.outer == 116 })
        XCTAssertTrue(major.allSatisfy { $0.inner == 102.5 && $0.outer == 116 })
    }

    /// ストップウォッチの3つのボタンは 1.3:1:1 (#343)
    func testStopwatchButtonWidths() {
        let widths = NightWeightedRow.widths(total: 350, weights: [1.3, 1, 1], spacing: 10)
        XCTAssertEqual(widths.reduce(0, +) + 20, 350, accuracy: 0.001)
        XCTAssertEqual(widths[0] / widths[1], 1.3, accuracy: 0.001)
        XCTAssertEqual(widths[1], widths[2])
    }

    /// 追加リマインダーの範囲と、足せる条件 (#418)。Android の ExtraReminderInputTest と同じ
    func testExtraReminderInput() {
        XCTAssertEqual(ExtraReminderInput.days, 0...30)
        XCTAssertEqual(ExtraReminderInput.hours, 0...23)
        XCTAssertEqual(ExtraReminderInput.minutes, 0...59)
        XCTAssertEqual(ExtraReminderInput.total(days: 30, hours: 23, minutes: 59), 44_639)
        XCTAssertFalse(ExtraReminderInput.canAdd(0, existing: []))
        XCTAssertFalse(ExtraReminderInput.canAdd(20, existing: [20, 60]))
        XCTAssertTrue(ExtraReminderInput.canAdd(30, existing: [20]))
        XCTAssertTrue(ExtraReminderInput.isDuplicate(20, existing: [20, 60]))
        XCTAssertFalse(ExtraReminderInput.isDuplicate(0, existing: [0]))
    }

    /// 終日の見本は、時刻の所だけに色が付く (#410)
    func testAllDayPreviewHighlightsOnlyTheTime() {
        let text = AllDayPreview.result(time: "9:00", color: .red)
        let colored = text.runs.filter { $0.foregroundColor != nil }.map { String(text[$0.range].characters) }
        XCTAssertEqual(colored, ["9:00"])
    }

    func testPreviewMinuteWrapsToThePreviousDay() {
        XCTAssertEqual(SettingsPreviewBridge.ringMinute(540, minutesBefore: 30), 510)
        XCTAssertEqual(SettingsPreviewBridge.ringMinute(0, minutesBefore: 30), 1410)
    }

    /// 終日の時刻からも「何分前」を引いて鳴る。「カレンダーの通知どおり」で何分前を選んでいない時だけ引かない
    func testAllDayPreviewSubtractsTheLead() {
        let rule = AlarmRuleDTO(minutesBefore: 10)
        var s = Store.Persisted()
        s.followCalendarReminders = false
        XCTAssertEqual(AllDayPreview.lead("1", rule, s), 10)
        s.followCalendarReminders = true
        XCTAssertEqual(AllDayPreview.lead("1", rule, s), 0)
        s.calendarMinutesChosen = ["1"]
        XCTAssertEqual(AllDayPreview.lead("1", rule, s), 10)
    }
}
