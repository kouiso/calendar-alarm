import XCTest
@testable import iosApp

/// 鳴り始めに通信が通らなくても、鳴っている間に天気を取り直す (#417)
final class RingingWeatherRetryTests: XCTestCase {
    private actor Calls {
        private(set) var count = 0
        func next() -> Int {
            count += 1
            return count
        }
    }

    private let delays: [Duration] = [.milliseconds(1), .milliseconds(1)]

    func testLoadsAgainAfterFailure() async {
        let calls = Calls()
        let got = await WeatherService.retrying(delays: delays) { await calls.next() == 1 ? nil : "clear" }
        let count = await calls.count
        XCTAssertEqual(got, "clear")
        XCTAssertEqual(count, 2)
    }

    func testLoadsAgainWhenTheAnswerNeverComes() async {
        let calls = Calls()
        let got = await WeatherService.retrying(delays: delays, timeout: .milliseconds(50)) { () -> String? in
            if await calls.next() == 1 { try? await Task.sleep(for: .seconds(3600)) }
            return Task.isCancelled ? nil : "clear"
        }
        let count = await calls.count
        XCTAssertEqual(got, "clear")
        XCTAssertEqual(count, 2)
    }

    func testGivesUpAfterTheLastDelay() async {
        let calls = Calls()
        let got = await WeatherService.retrying(delays: delays) { () -> String? in
            _ = await calls.next()
            return nil
        }
        let count = await calls.count
        XCTAssertNil(got)
        XCTAssertEqual(count, delays.count + 1)
    }
}
