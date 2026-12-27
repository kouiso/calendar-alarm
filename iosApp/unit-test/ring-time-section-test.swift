import XCTest
@testable import iosApp

/// 設定の「鳴らす時刻」(#207)。線の点と文字は Android の RingTimeSectionTest と同じ表
final class RingTimeSectionTests: XCTestCase {
    private func bundle(_ language: String) throws -> Bundle {
        let path = try XCTUnwrap(Bundle(for: Engine.self).path(forResource: language, ofType: "lproj"), "\(language) の翻訳が無い")
        return try XCTUnwrap(Bundle(path: path))
    }

    private func point(_ minute: Int, _ sources: RingTimeSource...) -> RingTimePoint {
        RingTimePoint(minuteOfDay: minute, sources: sources)
    }

    func testPointsAreInTimeOrder() {
        XCTAssertEqual(RingTimePreview.points(minutesBefore: 10, followCalendar: true),
                       [point(530, .app), point(535, .google), point(540, .event)])
    }

    func testAppAndGoogleAtTheSameTimeAreOnePoint() {
        XCTAssertEqual(RingTimePreview.points(minutesBefore: 5, followCalendar: true),
                       [point(535, .app, .google), point(540, .event)])
    }

    func testAppAtStartJoinsTheEventPoint() {
        XCTAssertEqual(RingTimePreview.points(minutesBefore: 0, followCalendar: true),
                       [point(535, .google), point(540, .app, .event)])
    }

    func testNoGooglePointWhenNotFollowing() {
        XCTAssertEqual(RingTimePreview.points(minutesBefore: 10, followCalendar: false),
                       [point(530, .app), point(540, .event)])
        XCTAssertEqual(RingTimePreview.points(minutesBefore: 0, followCalendar: false), [point(540, .app, .event)])
    }

    /// 「カレンダーの通知どおり」(#482) ではアプリの点が無い
    func testCalendarOnlyHasNoAppPoint() {
        XCTAssertEqual(RingTimePreview.points(minutesBefore: nil, followCalendar: true),
                       [point(535, .google), point(540, .event)])
    }

    func testFractionsKeepTheEventAtTheRight() {
        XCTAssertEqual(RingTimePreview.fractions(count: 3), [0.2, 0.56, 0.92])
        XCTAssertEqual(RingTimePreview.fractions(count: 2), [0.56, 0.92])
        XCTAssertEqual(RingTimePreview.fractions(count: 1), [0.92])
    }

    func testSavedMinutesOutsideTheChoicesGetTheirOwnChip() {
        XCTAssertEqual(RingTimePreview.choices(saved: 10), [0, 5, 10, 15])
        XCTAssertEqual(RingTimePreview.choices(saved: 30), [0, 5, 10, 15, 30])
    }

    private func extra(_ offsets: [Int], _ language: String, _ region: String) throws -> String? {
        RingTimePreview.extraTimesText(offsets, bundle: try bundle(language), locale: Locale(identifier: region))?
            .replacingOccurrences(of: "\u{00a0}", with: " ")
    }

    func testExtraTimesNameTheDay() throws {
        XCTAssertEqual(try extra([1440], "ja", "ja_JP"), "前日 9:00")
        XCTAssertEqual(try extra([20, 2880], "ja", "ja_JP"), "8:40・2日前 9:00")
        XCTAssertNil(try extra([], "ja", "ja_JP"))
        XCTAssertEqual(try extra([20, 1440, 2880], "en", "en_US"), "8:40 AM · 9:00 AM the day before · 9:00 AM, 2 days before")
    }

    /// 0時をまたいだ時刻には、またいだ日数が付く
    func testExtraTimesCrossingMidnight() throws {
        XCTAssertEqual(try extra([540, 541], "ja", "ja_JP"), "0:00・前日 23:59")
        XCTAssertEqual(try extra([1980, 1981], "ja", "ja_JP"), "前日 0:00・2日前 23:59")
    }

    func testSampleText() throws {
        func text(_ offsets: [Int], _ language: String, _ region: String) throws -> String {
            RingTimePreview.sampleText(extraOffsets: offsets, bundle: try bundle(language), locale: Locale(identifier: region))
                .replacingOccurrences(of: "\u{00a0}", with: " ")
        }
        XCTAssertEqual(try text([], "ja", "ja_JP"), "9:00 の予定なら")
        XCTAssertEqual(try text([1440], "ja", "ja_JP"), "9:00 の予定なら（前日 9:00 にも鳴る）")
        XCTAssertEqual(try text([1440], "en", "en_US"), "For an event at 9:00 AM (also rings at 9:00 AM the day before)")
    }

    /// 読み上げは、予定だけの点を「鳴る」と言わない
    func testSpokenText() throws {
        func text(_ minutes: Int?, _ language: String, _ region: String) throws -> String {
            RingTimePreview.spokenText(RingTimePreview.points(minutesBefore: minutes, followCalendar: true),
                                       bundle: try bundle(language), locale: Locale(identifier: region))
                .replacingOccurrences(of: "\u{00a0}", with: " ")
        }
        XCTAssertEqual(try text(10, "ja", "ja_JP"), "8:50 に鳴る（アプリ）・8:55 に鳴る（Google）・9:00 の予定")
        XCTAssertEqual(try text(0, "ja", "ja_JP"), "8:55 に鳴る（Google）・9:00 に鳴る（アプリ・予定）")
        XCTAssertEqual(try text(5, "en", "en_US"), "Rings at 8:55 AM (App, Google) · Event at 9:00 AM")
    }

    /// 「すべてミュート」が止めるのはアラームだけ。通知は鳴る
    func testSilencedTimes() {
        XCTAssertTrue(RingTimePreview.silenced(action: EventAction.mute.rawValue, muteAll: false))
        XCTAssertFalse(RingTimePreview.silenced(action: EventAction.alarm.rawValue, muteAll: false))
        XCTAssertTrue(RingTimePreview.silenced(action: EventAction.alarm.rawValue, muteAll: true))
        XCTAssertFalse(RingTimePreview.silenced(action: EventAction.notify.rawValue, muteAll: true))
    }

    /// スイッチと札は、画面で見えているとおりに保存される
    @MainActor
    func testSwitchAndChipsKeepWhatIsShown() {
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("ring-time-\(UUID().uuidString).json")
        defer { try? FileManager.default.removeItem(at: file) }
        let store = Store(fileURL: file)
        XCTAssertTrue(store.usesCalendarReminders)

        store.setImportEventReminders(false)
        XCTAssertFalse(store.usesCalendarReminders)
        XCTAssertFalse(store.state.followCalendarReminders)

        store.setFollowCalendarReminders(true)
        XCTAssertTrue(store.usesCalendarReminders)
        XCTAssertTrue(store.state.importEventReminders, "「何分前」を選んだカレンダーでも、通知で鳴る")

        store.setImportEventReminders(false)
        store.setImportEventReminders(true)
        XCTAssertFalse(store.state.followCalendarReminders, "入れ直しても、見えている「何分前」の札のまま")
        store.setFollowCalendarReminders(true)
        store.setDefaultMinutes(10)
        XCTAssertTrue(store.usesCalendarReminders)
        XCTAssertFalse(store.state.followCalendarReminders)

        store.setImportEventReminders(false)
        store.setDefaultMinutes(5)
        XCTAssertFalse(store.usesCalendarReminders)
    }
}
