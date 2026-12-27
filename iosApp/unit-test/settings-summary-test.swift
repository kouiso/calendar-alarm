import XCTest
@testable import iosApp

/// 設定の入口に出す題と今の値 (#211)。Android の SettingsSummaryTest と同じ決まり
@MainActor
final class SettingsSummaryTests: XCTestCase {
    private func bundle(_ language: String) throws -> Bundle {
        let path = try XCTUnwrap(Bundle(for: Engine.self).path(forResource: language, ofType: "lproj"), "\(language) の翻訳が無い")
        return try XCTUnwrap(Bundle(path: path))
    }

    private func summary(
        _ section: SettingsSection, _ language: String = "ja", accountCount: Int = 0, change: (inout Store.Persisted) -> Void = { _ in }
    ) throws -> String {
        var state = Store.Persisted()
        change(&state)
        return settingsSectionSummary(section, state: state, accountCount: accountCount, bundle: try bundle(language))
    }

    func testInviteSummary() {
        XCTAssertEqual(inviteSummary(InviteFilter()), .acceptedOnly)
        XCTAssertEqual(inviteSummary(InviteFilter(accepted: true, tentative: true, needsAction: true, declined: true)), .all)
        XCTAssertEqual(inviteSummary(InviteFilter(accepted: false)), InviteSummary.none)
        XCTAssertEqual(inviteSummary(InviteFilter(accepted: true, tentative: true)), .some)
        XCTAssertEqual(inviteSummary(InviteFilter(accepted: false, declined: true)), .some)
    }

    func testTitlesInBothLanguages() throws {
        let ja = try bundle("ja"), en = try bundle("en")
        XCTAssertEqual(SettingsSection.allCases.map { $0.title(bundle: ja) },
                       ["鳴らす時刻", "鳴らし方", "鳴らす予定", "カレンダー", "スヌーズ", "音", "見た目"])
        XCTAssertEqual(SettingsSection.allCases.map { $0.title(bundle: en) },
                       ["Ring times", "How it rings", "Which events ring", "Calendars", "Snooze", "Sound", "Appearance"])
    }

    func testSummariesOfTheDefaultSettings() throws {
        XCTAssertEqual(try SettingsSection.allCases.map { try summary($0, accountCount: 2) },
                       ["カレンダーの通知どおり", "アラーム", "招待は出席だけ", "2アカウント", "10分", "標準の音", "琥珀"])
        XCTAssertEqual(try SettingsSection.allCases.map { try summary($0, "en", accountCount: 2) },
                       ["Calendar times only", "Alarm", "Accepted invitations only", "2 accounts", "10 min", "Default sound", "Amber"])
    }

    func testRingTimeSummaryFollowsTheSavedMinutes() throws {
        XCTAssertEqual(try summary(.ringTimes) { $0.followCalendarReminders = false }, "開始時")
        XCTAssertEqual(try summary(.ringTimes) { $0.followCalendarReminders = false; $0.defaultMinutesBefore = 15 }, "15分前")
    }

    func testAccountCount() throws {
        XCTAssertEqual(try summary(.calendars, "en", accountCount: 0), "—")
        XCTAssertEqual(try summary(.calendars, "en", accountCount: 1), "1 account")
    }

    func testSoundSummaryIgnoresAMissingFile() throws {
        XCTAssertEqual(try summary(.sound) { $0.alarmSoundFile = "missing-\(UUID().uuidString).caf" }, "標準の音")
        // NOTE: 音を置くのは Store。この試験は Store を作らないので、ここで置く
        XCTAssertEqual(AlarmSoundLibrary.installBundledPresets(), [])
        let preset = try XCTUnwrap(AlarmSoundLibrary.installedPresets.first)
        XCTAssertEqual(try summary(.sound) { $0.alarmSoundFile = preset }, "選んだ音")
    }
}
