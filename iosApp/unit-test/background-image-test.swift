import XCTest
@testable import iosApp

/// 背景画像を読めない・書けない時の知らせと、保存した印 (#222)
@MainActor
final class BackgroundImageTests: XCTestCase {
    private struct Unreadable: Error {}
    private var folder: URL!
    private var savedSoundDefault: String?

    override func setUp() async throws {
        folder = FileManager.default.temporaryDirectory.appendingPathComponent("background-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        // Store の読み込みは既定のアラーム音を書き換えるので、他のテストへ漏らさない
        savedSoundDefault = AlarmSoundLibrary.currentDefault
    }

    override func tearDown() async throws {
        AlarmSoundLibrary.currentDefault = savedSoundDefault
        try? FileManager.default.removeItem(at: folder)
    }

    private func makeStore() -> Store { Store(fileURL: folder.appendingPathComponent("store.json")) }

    func testFailedWriteKeepsTheMark() {
        let store = makeStore()
        let unwritable = folder.appendingPathComponent("missing/background.jpg")
        XCTAssertFalse(store.setCustomBackground(data: Data([1]), to: unwritable))
        XCTAssertFalse(store.state.hasCustomBackground)

        let image = folder.appendingPathComponent("background.jpg")
        XCTAssertTrue(store.setCustomBackground(data: Data([1]), to: image))
        XCTAssertTrue(store.state.hasCustomBackground)
        XCTAssertFalse(store.setCustomBackground(data: Data([2]), to: unwritable))
        XCTAssertTrue(store.state.hasCustomBackground)

        XCTAssertTrue(store.setCustomBackground(data: nil, to: image))
        XCTAssertFalse(store.state.hasCustomBackground)
        XCTAssertFalse(FileManager.default.fileExists(atPath: image.path))
    }

    func testMessageIsShownOnlyWhenLoadOrSaveFails() async {
        var saved: [Data] = []
        let save: (Data) -> Bool = { saved.append($0); return true }
        let ok = await BackgroundPick.failure(load: { Data([1]) }, isCurrent: { true }, save: save)
        XCTAssertNil(ok)
        XCTAssertEqual(saved, [Data([1])])

        let empty = await BackgroundPick.failure(load: { nil }, isCurrent: { true }, save: save)
        XCTAssertEqual(empty, BackgroundPick.failedMessage)
        let thrown = await BackgroundPick.failure(load: { throw Unreadable() }, isCurrent: { true }, save: save)
        XCTAssertEqual(thrown, BackgroundPick.failedMessage)
        XCTAssertEqual(saved.count, 1)

        let unsaved = await BackgroundPick.failure(load: { Data([1]) }, isCurrent: { true }, save: { _ in false })
        XCTAssertEqual(unsaved, BackgroundPick.failedMessage)
    }

    func testReplacedPickIsNeitherSavedNorReported() async {
        var saved = 0
        let late = await BackgroundPick.failure(load: { Data([1]) }, isCurrent: { false }, save: { _ in saved += 1; return true })
        XCTAssertNil(late)
        let lateFailure = await BackgroundPick.failure(load: { throw Unreadable() }, isCurrent: { false }, save: { _ in saved += 1; return true })
        XCTAssertNil(lateFailure)
        XCTAssertEqual(saved, 0)
    }
}
