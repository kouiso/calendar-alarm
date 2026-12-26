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
}
