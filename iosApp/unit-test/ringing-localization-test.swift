import XCTest
@testable import iosApp

/// 英語の翻訳の表から [key] の訳を引く。Text に日本語のリテラルを置いても、表に無ければ英語の端末で日本語のまま出る。
/// 引けなかった時は "__missing__" を返す
private func english(_ key: String) throws -> String { try translated(key, language: "en") }

private func japanese(_ key: String) throws -> String { try translated(key, language: "ja") }

private func translated(_ key: String, language: String) throws -> String {
    let appBundle = Bundle(for: Engine.self)
    let path = try XCTUnwrap(appBundle.path(forResource: language, ofType: "lproj"), "\(language) の翻訳がアプリに入っていない")
    let bundle = try XCTUnwrap(Bundle(path: path))
    return bundle.localizedString(forKey: key, value: "__missing__", table: nil)
}

/// 鳴動画面の文言が英語でも出ること
final class RingingLocalizationTests: XCTestCase {
    /// アラームの一覧の繰り返しの言葉 (#405)
    @MainActor
    func testRepeatLabelSaysWeekly() {
        func label(_ days: Set<String>, _ mode: String = "WEEKLY") -> String {
            AlarmsView.repeatLabel(StandaloneAlarmDTO(hour: 7, minute: 0, daysOfWeek: days, repeatMode: mode))
        }
        XCTAssertEqual(label(["MONDAY", "WEDNESDAY"]), "Weekly Mon Wed")
        XCTAssertEqual(label([]), "Once")
        XCTAssertEqual(label(["SUNDAY", "MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY"]), "Every day")
    }

    func testDisplayTitleKeepsUserTitle() {
        XCTAssertEqual(SharedDomain.displayTitle("会議", kind: "EVENT"), "会議")
        XCTAssertEqual(SharedDomain.displayTitle(" ", kind: "EVENT"), "(No title)")
    }

    func testSnoozePickerLabelsHaveEnglish() throws {
        XCTAssertEqual(try english("スヌーズ時間を選ぶ"), "Choose snooze time")
    }

    func testSlideToStopLabelHasEnglish() throws {
        XCTAssertEqual(try english("スライドして停止"), "Slide to stop")
        XCTAssertEqual(try english("まもなく開始"), "Starting soon")
        XCTAssertEqual(String(localized: "\(1)分後に開始"), "Starts in 1 minute")
        XCTAssertEqual(String(localized: "\(5)分後に開始"), "Starts in 5 minutes")
    }

    /// 数を入れる文言は、訳の表では %lld のまま持つ。差し込んだ後の形で確かめる
    func testSnoozeAndChipLabelsWithMinutesHaveEnglish() throws {
        XCTAssertEqual(String(format: try english("スヌーズ %lld分"), 10), "Snooze 10 min")
        XCTAssertEqual(String(format: try english("+%lld分"), 5), "+5 min")
    }

    func testEveryWeatherKindHasJapaneseAndEnglish() throws {
        let words: [(code: Int, kind: String, ja: String, en: String)] = [
            (0, "CLEAR", "快晴", "Clear"),
            (1, "MAINLY_CLEAR", "晴れ", "Mostly clear"),
            (2, "PARTLY_CLOUDY", "一部曇り", "Partly cloudy"),
            (3, "OVERCAST", "曇り", "Overcast"),
            (45, "FOG", "霧", "Fog"),
            (51, "DRIZZLE", "霧雨", "Drizzle"),
            (56, "FREEZING_DRIZZLE", "着氷霧雨", "Freezing drizzle"),
            (61, "RAIN", "雨", "Rain"),
            (66, "FREEZING_RAIN", "着氷雨", "Freezing rain"),
            (71, "SNOW", "雪", "Snow"),
            (77, "SNOW_GRAINS", "雪粒", "Snow grains"),
            (80, "RAIN_SHOWERS", "にわか雨", "Rain showers"),
            (85, "SNOW_SHOWERS", "にわか雪", "Snow showers"),
            (95, "THUNDERSTORM", "雷雨", "Thunderstorm"),
            (96, "THUNDERSTORM_HAIL", "雹伴う雷雨", "Thunderstorm with hail"),
            (1234, "UNKNOWN", "不明", "Unknown"),
        ]
        for word in words {
            let key = "weather-\(word.kind)"
            XCTAssertEqual(try japanese(key), word.ja, key)
            XCTAssertEqual(try english(key), word.en, key)
            XCTAssertEqual(SharedDomain.weatherDescription(word.code), word.en, key)
        }
    }

    func testWeatherCardLabelsHaveEnglish() throws {
        XCTAssertEqual(String(format: try english("降水%lld%%"), 40), "Precip. 40%")
        XCTAssertEqual(String(format: try english("%@・%@ の予報"), "Tokyo", "3:05 PM"), "Tokyo · forecast at 3:05 PM")
    }

    func testDefaultTitlesHaveEnglish() throws {
        XCTAssertEqual(try english("default-title-ALARM"), "Alarm")
        XCTAssertEqual(try english("default-title-TIMER"), "Timer")
        XCTAssertEqual(try english("default-title-UNTITLED_EVENT"), "(No title)")
    }

    func testDisplayTitleFillsEmptyTitle() {
        XCTAssertTrue(["(タイトルなし)", "(No title)"].contains(SharedDomain.displayTitle("", kind: "EVENT")))
        XCTAssertTrue(["アラーム", "Alarm"].contains(SharedDomain.displayTitle(" ", kind: "STANDALONE")))
        XCTAssertTrue(["タイマー", "Timer"].contains(SharedDomain.displayTitle("", kind: "TIMER")))
        XCTAssertEqual(SharedDomain.displayTitle("会議", kind: "EVENT"), "会議")
    }
}

/// 設定画面のアラーム音の行 (#101) とアラーム音の画面 (#147) の文言が英語でも出ること。
/// ここが日本語のままだと、英語の端末だけ音の設定が読めない
final class SettingsSoundLocalizationTests: XCTestCase {
    func testSoundRowHasEnglish() throws {
        XCTAssertEqual(String(format: try english("アラーム音: %@"), "My tone"), "Alarm sound: My tone")
        XCTAssertEqual(try english("iPhone の標準"), "iPhone default")
    }

    func testSoundScreenHasEnglish() throws {
        XCTAssertEqual(try english("アラーム音"), "Alarm sound")
        XCTAssertEqual(try english("聞く"), "Listen")
        XCTAssertEqual(try english("止める"), "Stop")
        XCTAssertEqual(try english("ファイルから選ぶ"), "Choose from Files")
        for name in ["ベル", "ゆっくり", "きっぱり"] {
            XCTAssertNotEqual(try english(name), "__missing__", "\(name) に英語の訳が無い")
        }
    }

    func testAlarmKitLimitNoteHasEnglish() throws {
        let note = "音量・だんだん大きくする・バイブは、iPhone の「サウンドと触覚」の設定に従います。iPhone のアラーム機能では、アプリから変えられるのは音だけです。"
        let en = try english(note)
        XCTAssertNotEqual(en, "__missing__", "AlarmKit で変えられない項目の注記に英語の訳が無い")
        XCTAssertTrue(en.contains("Sounds & Haptics"), en)
    }

    func testSoundImportErrorsHaveEnglish() throws {
        XCTAssertEqual(String(format: try english("この音声は使えませんでした: %@"), "bad"), "This audio file could not be used: bad")
        XCTAssertEqual(String(format: try english("音声を開けませんでした: %@"), "denied"), "Could not open the audio file: denied")
    }

    func testMissedRecordHasEnglish() throws {
        XCTAssertEqual(try english("%@ に鳴る予定でした"), "Was due to ring at %@")
    }
}

/// 設定画面の文言が英語でも出ること (#295)
final class SettingsLocalizationTests: XCTestCase {
    private func bundle(_ language: String) throws -> Bundle {
        let path = try XCTUnwrap(Bundle(for: Engine.self).path(forResource: language, ofType: "lproj"), "\(language) の翻訳が無い")
        return try XCTUnwrap(Bundle(path: path))
    }

    func testSettingsLabelsHaveEnglish() throws {
        let keys = [
            "アラームをすべてミュート", "止めた後に予定を確認する", "予定一覧に週番号を出す", "メイン画面に次のアラームを出す", "例: 東京",
            "鳴らす予定の種類", "「予定なし」にした予定", "カレンダーの通知設定を使う", "全イベントへの追加リマインダー", "＋ 追加",
            "カレンダー権限が必要", "鳴動の状態", "鳴動の状態: %@", "足りない", "未許可", "権限画面を開く", "鳴らない時の診断", "テスト鳴動",
            "最近の鳴動", "すべて見る", "まだ記録がありません", "鳴動の記録", "端末のカレンダー", "鳴る時刻",
            "このアカウントは止めています", "戻すと、カレンダーごとの設定は前のまま戻ります。iCloud や Google 側の通知やメールは変えません。",
            "%@ の予定で鳴らす", "%@ で鳴らす（アカウントを止めている）", "このアカウントを使う",
            "オフにすると、このアカウントの予定を予定画面にも出しません。iPhone からは消しません。",
            "開いています", "畳んでいます", "カレンダーの一覧を開閉する", "画像を読み込めませんでした",
            "日", "時間", "分", "追加", "やめる", "同じ時刻はすでに登録済みです", "追加リマインダー", "インディゴ", "琥珀", "森", "海", "薔薇", "紫", "墨",
            "空", "橙", "桜", "テストで鳴らす（10秒後）", "確認した", "鳴らせなかったアラーム", "開始時刻です", "%lld分前です", "予定（種類）", "タスク", "不在", "サイレントモード", "勤務場所", "誕生日",
            "予定を読んで、前もって鳴らす（許可の行）", "マナー中でも時刻ちょうどに鳴らす（許可の行）", "鳴らせなかった時に知らせる（許可の行）",
            "予定", "アラーム", "タイマー", "設定", "次のアラーム", "なし", "第%lld週", "今 %@", "この先2週間の予定はありません", "既定に戻す", "%@で鳴らす",
        ]
        for key in keys {
            XCTAssertNotEqual(try english(key), "__missing__", "\(key) に英語の訳が無い")
        }
    }

    /// 日本語と英語で、数の並びが逆になる
    func testAccountRingCountIsWrittenPerLanguage() throws {
        let key = "%lldつのうち%lldつで鳴らす"
        XCTAssertEqual(String(format: try bundle("ja").localizedString(forKey: key, value: nil, table: nil), 3, 1), "3つのうち1つで鳴らす")
        XCTAssertEqual(String(format: try english(key), 3, 1), "Rings for 1 of 3 calendars")
    }

    /// 鳴動の記録は、操作の「停止」「スヌーズ」と同じ日本語でも、英語では済んだ形で出す
    func testRingLogLabelsSayWhatHappened() throws {
        let ja = try bundle("ja")
        XCTAssertEqual(ja.localizedString(forKey: "停止（記録）", value: nil, table: nil), "停止")
        XCTAssertEqual(ja.localizedString(forKey: "スヌーズ（記録）", value: nil, table: nil), "スヌーズ")
        XCTAssertEqual(try english("停止（記録）"), "Stopped")
        XCTAssertEqual(try english("スヌーズ（記録）"), "Snoozed")
        XCTAssertEqual(try english("鳴らず"), "Missed")
    }

    func testReminderOffsetIsJoinedPerLanguage() throws {
        XCTAssertEqual(reminderOffsetLabel(1530, bundle: try bundle("ja")), "1日1時間30分前")
        XCTAssertEqual(reminderOffsetLabel(1530, bundle: try bundle("en")), "1 d 1 h 30 min before")
        XCTAssertEqual(reminderOffsetLabel(20, bundle: try bundle("ja")), "20分前")
        XCTAssertEqual(reminderOffsetLabel(20, bundle: try bundle("en")), "20 min before")
        XCTAssertEqual(reminderOffsetLabel(0, bundle: try bundle("en")), "0 min before")
    }

    func testRingTimesExampleIsWrittenPerLanguage() throws {
        func label(_ language: String, _ region: String, app: Int) throws -> String {
            PreviewClock.ringTimesLabel(
                eventMinute: 540, appMinutesBefore: app, googleMinutesBefore: 5,
                bundle: try bundle(language), locale: Locale(identifier: region)
            ).replacingOccurrences(of: "\u{00a0}", with: " ")
        }
        XCTAssertEqual(try label("ja", "ja_JP", app: 10), "8:50（アプリ）・8:55（Google）")
        XCTAssertEqual(try label("ja", "ja_JP", app: 5), "8:55（アプリ・Google）")
        XCTAssertEqual(try label("en", "en_US", app: 10), "8:50 AM (App) · 8:55 AM (Google)")
        XCTAssertEqual(try label("en", "en_US", app: 5), "8:55 AM (App, Google)")
    }
}
