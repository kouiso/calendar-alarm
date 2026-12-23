import XCTest
@testable import iosApp

/// 鳴動の状態の1行の優先順 (#273)。Android と同じ 許可不足 → 全ミュート → 見逃し → 予約なし → 準備OK
final class RingStatusSummaryTests: XCTestCase {
    // NOTE: シミュレータの言語に左右されないよう、比べる文もアプリの訳の表から引く
    private let app = Bundle(for: Engine.self)
    private var allMutedLine: String { String(localized: "すべてのアラームをミュート中です。通知とタイマーは届きます", bundle: app) }
    private func missingLine(_ n: Int) -> String { String(localized: "許可が\(n)つ足りません。このままだと鳴らないことがあります", bundle: app) }
    private func missedLine(_ n: Int) -> String { String(localized: "直近24時間に鳴らせなかったアラームが\(n)件あります", bundle: app) }

    private func line(missing: Int = 0, missed: Int = 0, hasNext: Bool = true, allMuted: Bool = false) -> String {
        RingStatusSummary(missingPermissions: missing, recentMissed: missed, hasNextAlarm: hasNext, allMuted: allMuted).line
    }

    func testAllMutedComesAfterMissingPermission() {
        XCTAssertEqual(line(missing: 1, allMuted: true), missingLine(1))
        XCTAssertEqual(line(allMuted: true), allMutedLine)
    }

    func testAllMutedBeatsMissedAndNoAlarm() {
        XCTAssertEqual(line(missed: 2, allMuted: true), allMutedLine)
        XCTAssertEqual(line(hasNext: false, allMuted: true), allMutedLine)
    }

    func testNotMutedKeepsOldLines() {
        XCTAssertEqual(line(missing: 2, missed: 1), missingLine(2))
        XCTAssertEqual(line(missed: 3, hasNext: false), missedLine(3))
        XCTAssertEqual(line(hasNext: false), String(localized: "予約中のアラームはありません", bundle: app))
        XCTAssertEqual(line(), String(localized: "鳴る準備ができています", bundle: app))
    }
}

/// 鳴動の状態の1行と全ミュートの帯の文言が英語でも出ること (#273)
final class RingStatusLocalizationTests: XCTestCase {
    private func english(_ key: String) throws -> String {
        let path = try XCTUnwrap(Bundle(for: Engine.self).path(forResource: "en", ofType: "lproj"), "英語の翻訳がアプリに入っていない")
        let en = try XCTUnwrap(Bundle(path: path))
        return en.localizedString(forKey: key, value: "__missing__", table: nil)
    }

    /// 単数と複数の選び方がシミュレータの言語で変わらないよう、英語の規則で差し込む
    private func english(_ key: String, _ n: Int) throws -> String {
        String(format: try english(key), locale: Locale(identifier: "en_US"), n)
    }

    func testStatusLinesHaveEnglish() throws {
        XCTAssertEqual(try english("すべてのアラームをミュート中です。通知とタイマーは届きます"),
                       "All alarms are muted. Notifications and timers still arrive")
        XCTAssertEqual(try english("予約中のアラームはありません"), "No alarms scheduled")
        XCTAssertEqual(try english("鳴る準備ができています"), "Ready to ring")
        XCTAssertEqual(try english("すべてのアラームをミュート中です"), "All alarms are muted")
        XCTAssertEqual(try english("解除"), "Unmute")
        XCTAssertEqual(try english("ミュート中"), "Muted")
    }

    func testCountLinesHaveEnglishPlural() throws {
        let missing = "許可が%lldつ足りません。このままだと鳴らないことがあります"
        XCTAssertEqual(try english(missing, 1), "1 permission is missing. Alarms may not ring")
        XCTAssertEqual(try english(missing, 2), "2 permissions are missing. Alarms may not ring")
        let missed = "直近24時間に鳴らせなかったアラームが%lld件あります"
        XCTAssertEqual(try english(missed, 1), "1 alarm could not ring in the last 24 hours")
        XCTAssertEqual(try english(missed, 2), "2 alarms could not ring in the last 24 hours")
    }
}
