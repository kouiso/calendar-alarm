import XCTest
@testable import iosApp

/// アカウントを止める・戻す時の、配下のカレンダーの設定 (#206)
@MainActor
final class AccountStopTests: XCTestCase {
    private var url: URL!
    private var savedSoundDefault: String?

    override func setUp() async throws {
        url = FileManager.default.temporaryDirectory.appendingPathComponent("store-\(UUID().uuidString).json")
        // Store の読み込みは既定のアラーム音を書き換えるので、他のテストへ漏らさない
        savedSoundDefault = AlarmSoundLibrary.currentDefault
    }

    override func tearDown() async throws {
        AlarmSoundLibrary.currentDefault = savedSoundDefault
        try? FileManager.default.removeItem(at: url)
    }

    private func makeStore() -> Store {
        let store = Store(fileURL: url)
        store.setCalendars([
            CalendarSource(id: "c1", name: "仕事", accountName: "work@example.com", color: 0, accountId: "src-work"),
            CalendarSource(id: "c2", name: "プライベート", accountName: "me@example.com", color: 0, accountId: "src-me"),
        ])
        return store
    }

    func testStoppedAccountDisablesItsCalendarsOnly() {
        let store = makeStore()
        store.setAccountSetting("src-work", AccountSettingDTO(ring: false))
        let rules = store.effectiveCalendarRules()
        XCTAssertEqual(rules["c1"]?.enabled, false)
        // NOTE: 何も決めていないカレンダーは行が無く、既定のまま鳴る
        XCTAssertNotEqual(rules["c2"]?.enabled, false)
        XCTAssertTrue(store.accountAllowsRing("c2"))
    }

    func testResumeKeepsCalendarChoices() {
        let store = makeStore()
        store.setCalendarMinutes("c1", 15)
        let before = store.state.calendarRules
        store.setAccountSetting("src-work", AccountSettingDTO(ring: false))
        XCTAssertEqual(store.effectiveCalendarRules()["c1"]?.enabled, false)
        XCTAssertEqual(store.state.calendarRules, before)
        store.setAccountSetting("src-work", AccountSettingDTO(ring: true))
        XCTAssertEqual(store.effectiveCalendarRules()["c1"]?.minutesBefore, 15)
        XCTAssertEqual(store.effectiveCalendarRules()["c1"]?.enabled, true)
        XCTAssertEqual(store.state.calendarRules, before)
    }
}
