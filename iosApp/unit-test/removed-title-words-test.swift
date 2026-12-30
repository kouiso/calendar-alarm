import XCTest
@testable import iosApp

/// 消したタイトルコードの設定に言葉を登録していた人にだけ、1回だけ知らせる (#203)
@MainActor
final class RemovedTitleWordsTests: XCTestCase {
    private var storeURL: URL!

    override func setUp() async throws {
        storeURL = FileManager.default.temporaryDirectory.appendingPathComponent("title-words-\(UUID().uuidString).json")
    }

    override func tearDown() async throws {
        try? FileManager.default.removeItem(at: storeURL)
    }

    private func store(saved json: String) throws -> Store {
        try Data(json.utf8).write(to: storeURL)
        return Store(fileURL: storeURL)
    }

    private let old = #"""
        {"defaultSnoozeMinutes":5,"titleCodes":{"alwaysCodes":["面接","-w"],"neverCodes":["ランチ"],"applyToStart":true,"applyToReminders":false}}
        """#

    func testWordsInAnOldStoreAreReadAndOtherSettingsSurvive() throws {
        let loaded = try store(saved: old)
        XCTAssertEqual(loaded.state.removedTitleWords, RemovedTitleWords(alwaysCodes: ["面接", "-w"], neverCodes: ["ランチ"]))
        XCTAssertEqual(loaded.state.defaultSnoozeMinutes, 5)
    }

    func testWordsStayUntilTheNoticeIsClosed() throws {
        let loaded = try store(saved: old)
        loaded.setThemeId("ocean")
        XCTAssertTrue(loaded.flush())
        XCTAssertEqual(Store(fileURL: storeURL).state.removedTitleWords, loaded.state.removedTitleWords)
        XCTAssertNotNil(loaded.state.removedTitleWords)
    }

    func testClosingTheNoticeRemovesTheWordsForGood() throws {
        let loaded = try store(saved: old)
        loaded.clearRemovedTitleWords()
        XCTAssertTrue(loaded.flush())
        XCTAssertNil(loaded.state.removedTitleWords)
        let reopened = Store(fileURL: storeURL)
        XCTAssertNil(reopened.state.removedTitleWords)
        XCTAssertEqual(reopened.state.defaultSnoozeMinutes, 5)
        let text = try String(contentsOf: storeURL, encoding: .utf8)
        XCTAssertFalse(text.contains("ランチ"))
    }

    func testNothingToTellWithoutWords() throws {
        for json in [
            "{}",
            #"{"titleCodes":{"alwaysCodes":[],"neverCodes":[],"applyToStart":true,"applyToReminders":false}}"#,
        ] {
            XCTAssertNil(try store(saved: json).state.removedTitleWords, json)
        }
    }

    func testUnreadableWordsDoNotLoseTheRestOfTheStore() throws {
        let loaded = try store(saved: #"{"defaultSnoozeMinutes":5,"titleCodes":"broken"}"#)
        XCTAssertNil(loaded.state.removedTitleWords)
        XCTAssertEqual(loaded.state.defaultSnoozeMinutes, 5)
    }

    func testMessageListsOnlyTheKindsThatHadWords() {
        XCTAssertEqual(RemovedTitleWords(alwaysCodes: ["面接", "-w"], neverCodes: ["ランチ"]).message, """
            Words that rang: 面接 / -w
            Events with these words won't ring if their calendar is set to "Don't ring", and only send a notification if it's set to "Notify only".

            Words that didn't ring: ランチ
            Events with these words may now ring.

            These words no longer change how events ring. From now on, events ring as set for each calendar.
            """)
        XCTAssertFalse(RemovedTitleWords(neverCodes: ["ランチ"]).message.contains("Words that rang"))
    }
}
