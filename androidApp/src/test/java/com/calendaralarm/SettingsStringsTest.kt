package com.calendaralarm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.ui.leadLabel
import com.calendaralarm.ui.reminderOffsetLabel
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 設定の画面の文言が文字リソースから引ける (#288)。日本語は移す前の直書きと一字一句同じにする */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsStringsTest {

    private class Text(val id: Int, val japanese: String, vararg val args: Any)

    private val res get() = ApplicationProvider.getApplicationContext<Context>().resources

    private val texts = listOf(
        Text(R.string.common_collapse, "畳む"),
        Text(R.string.common_expand, "開く"),
        Text(R.string.minutes_before_at_start, "開始時"),
        Text(R.string.settings_account_device, "端末のカレンダー"),
        Text(R.string.settings_account_collapsed, "畳んでいます"),
        Text(R.string.settings_account_expanded, "開いています"),
        Text(R.string.settings_account_google_link_broken, "Google 連携が切れています。予定の種類はタイトルから推測しています。"),
        Text(R.string.settings_account_ring_count, "2つのうち1つで鳴らす", 2, 1),
        Text(R.string.settings_account_ring_switch, "work@example.com の予定で鳴らす", "work@example.com"),
        Text(R.string.settings_account_stopped, "このアカウントは止めています"),
        Text(R.string.settings_account_stopped_note, "戻すと、カレンダーごとの設定は前のまま戻ります。Google 側の通知やメールは変えません。"),
        Text(R.string.settings_account_toggle, "カレンダーの一覧を開閉する"),
        Text(R.string.settings_account_unused, "このアプリでは使っていません（端末からは消していません）"),
        Text(R.string.settings_account_use_note, "オフにすると、このアカウントの予定を予定画面にも出しません。端末からは消しません。"),
        Text(R.string.settings_account_use_title, "このアカウントを使う"),
        Text(R.string.settings_calendar_switch_stopped, "仕事 で鳴らす（アカウントを止めている）", "仕事"),
        Text(R.string.settings_google_link_broken, "連携が切れています: a@example.com", "a@example.com"),
        Text(R.string.settings_google_relink, "連携し直す"),
        Text(R.string.settings_auto_snooze, "放置したら自動でスヌーズ"),
        Text(R.string.settings_auto_snooze_count, "3回", 3),
        Text(R.string.settings_auto_snooze_limit, "自動スヌーズの回数上限"),
        Text(R.string.settings_background_image, "背景画像"),
        Text(R.string.settings_background_set, "背景: 設定済み"),
        Text(R.string.settings_calendar_about, "取り込みについて"),
        Text(R.string.settings_calendar_about_body, "端末に登録したアカウントのカレンダーを、自動で取り込みます。予定の変更も自動で取り込みます。すぐ反映したい時は「今すぐ取り込み直す」を押してください。\n\nMicrosoft（Outlook・Exchange）は、Outlook アプリの「カレンダーと同期」をオンにするか、端末の設定で Exchange アカウントを追加すると出てきます。"),
        Text(R.string.settings_calendar_add_account, "端末にアカウントを追加"),
        Text(R.string.settings_calendar_add_account_note, "端末の設定が開きます。Google や Outlook のアカウントを足すと、カレンダーがここに並びます。"),
        Text(R.string.settings_calendar_resync, "今すぐ取り込み直す"),
        Text(R.string.settings_calendar_resync_done, "取り込み直しました（8:00）", "8:00"),
        Text(R.string.settings_test_ring_refused, "テストを予約できませんでした。許可を確かめてから、もう一度押してください。"),
        Text(R.string.settings_test_ring_failed, "テストを予約できませんでした。もう一度押してください。"),
        Text(R.string.settings_calendar_resyncing, "取り込み直しています…"),
        Text(R.string.settings_calendar_row_all_day, "終日は8:00", "8:00"),
        Text(R.string.settings_default_minutes_label, "既定（10分前）", "10分前"),
        Text(R.string.settings_event_type_absence, "不在"),
        Text(R.string.settings_event_type_birthday, "誕生日"),
        Text(R.string.settings_event_type_event, "予定"),
        Text(R.string.settings_event_type_focus_time, "サイレントモード"),
        Text(R.string.settings_event_type_free, "「予定なし」にした予定"),
        Text(R.string.settings_event_type_task, "タスク"),
        Text(R.string.settings_event_type_workplace, "勤務場所"),
        Text(R.string.settings_event_types_desc, "種類は予定のタイトルから推定します。Google 連携をすると Google の種類で判定します。"),
        Text(R.string.settings_event_types_title, "鳴らす予定の種類"),
        Text(R.string.settings_extra_reminder_duplicate, "同じ時刻はすでに登録済みです"),
        Text(R.string.settings_extra_reminder_field_days, "日"),
        Text(R.string.settings_extra_reminder_field_hours, "時間"),
        Text(R.string.settings_extra_reminder_field_minutes, "分"),
        Text(R.string.settings_extra_reminder_out_of_range, "0〜30日・0〜23時間・0〜59分で指定してください"),
        Text(R.string.settings_extra_reminder_prompt, "予定の開始の何日前・何時間前・何分前に鳴らすかを入力してください"),
        Text(R.string.settings_extra_reminder_title, "追加リマインダー"),
        Text(R.string.settings_first_weekday, "週の始まり"),
        Text(R.string.settings_google_link, "連携"),
        Text(R.string.settings_google_link_another, "別のアカウントも連携する"),
        Text(R.string.settings_google_linked, "連携中: a@example.com", "a@example.com"),
        Text(R.string.settings_google_not_linked, "未連携 (種別はタイトル推測)"),
        Text(R.string.settings_google_unlink, "解除"),
        Text(R.string.settings_health_alarm_volume, "アラーム音量"),
        Text(R.string.settings_health_battery, "電池最適化"),
        Text(R.string.settings_health_collapse, "項目を畳む"),
        Text(R.string.settings_health_expand, "項目を開く"),
        Text(R.string.settings_health_oem_note, "メーカー独自の節電機能がある端末では、メーカー設定でもこのアプリを「保護」にしてください。"),
        Text(R.string.settings_health_open_permissions, "権限の一覧を開く（全部許可・項目ごとに切替）"),
        Text(R.string.settings_health_test_ring, "テストで鳴らす（10秒後）"),
        Text(R.string.settings_health_title, "鳴動の状態"),
        Text(R.string.settings_invite_accepted, "出席"),
        Text(R.string.settings_invite_declined, "辞退"),
        Text(R.string.settings_invite_needs_action, "未回答"),
        Text(R.string.settings_invite_tentative, "未定"),
        Text(R.string.settings_mute_all, "すべてのアラームをミュート"),
        Text(R.string.settings_next_alarm_sample_event, "チーム朝会 · 7:00 開始", "7:00"),
        Text(R.string.settings_next_alarm_sample_label, "次のアラーム"),
        Text(R.string.settings_preview_again_at, "6:40 にもう一度", "6:40"),
        Text(R.string.settings_preview_sample_snooze, "6:30 に鳴ってスヌーズ", "6:30"),
        Text(R.string.settings_ring_crescendo, "音量を徐々に上げる"),
        Text(R.string.settings_ring_duration, "鳴動持続時間"),
        Text(R.string.settings_ring_duration_seconds, "30秒", 30),
        Text(R.string.settings_ring_duration_unlimited, "制限なし"),
        Text(R.string.settings_ring_history_title, "鳴動の記録"),
        Text(R.string.settings_actions_legend_alarm, "全画面で鳴らす"),
        Text(R.string.settings_actions_legend_notify, "通知だけ出す（全画面にはしない）"),
        Text(R.string.settings_actions_legend_mute, "何もしない"),
        Text(R.string.settings_actions_per_calendar_title, "カレンダーごとに変える"),
        Text(R.string.settings_actions_per_calendar_note, "設定の「カレンダー」で、行を開く"),
        Text(R.string.settings_actions_per_event_title, "予定ごとに変える"),
        Text(R.string.settings_actions_per_event_note, "予定画面で、予定を押す"),
        Text(R.string.settings_invite_filter_hint, "いくつでも選べます"),
        Text(R.string.settings_calendar_all_day_title, "終日の予定を鳴らす時刻"),
        Text(R.string.settings_ring_log_dismissed, "停止"),
        Text(R.string.settings_ring_log_empty, "まだ記録がありません"),
        Text(R.string.settings_ring_log_missed, "鳴らず"),
        Text(R.string.settings_ring_log_recent, "最近の鳴動"),
        Text(R.string.settings_ring_log_see_all, "すべて見る"),
        Text(R.string.settings_ring_log_snoozed, "スヌーズ"),
        Text(R.string.settings_ring_time_all_events, "全部の予定に足す（いくつでも）"),
        Text(R.string.settings_ring_time_app, "このアプリで足す時刻"),
        Text(R.string.settings_ring_time_app_desc, "カレンダーの通知とは別に、この時刻でも鳴ります。"),
        Text(R.string.settings_ring_time_day_before, "前日 9:00", "9:00"),
        Text(R.string.settings_ring_time_follow, "カレンダーの通知に従う"),
        Text(R.string.settings_ring_time_follow_default_note, "分数を読めない通知は、下の「予定ごとに1つ」の時刻で鳴ります。"),
        Text(R.string.settings_ring_time_follow_default_note_saved, "分数を読めない通知は、「10分前」として鳴ります。", "10分前"),
        Text(R.string.settings_ring_time_follow_desc, "予定に付いている「○分前」の通知の時刻で鳴ります。"),
        Text(R.string.settings_ring_time_per_event, "予定ごとに1つ"),
        Text(R.string.settings_ring_time_preview, "鳴る時刻"),
        Text(R.string.settings_ring_time_preview_event, "9:00 の予定なら", "9:00"),
        Text(R.string.settings_ring_time_preview_extra, "（前日 9:00 にも鳴る）", "前日 9:00"),
        Text(R.string.settings_ring_time_preview_once, "同じ時刻なら1回だけ鳴ります。"),
        Text(R.string.settings_ring_time_source_app, "アプリ"),
        Text(R.string.settings_ring_time_source_event, "予定"),
        Text(R.string.settings_ring_time_source_google, "Google"),
        Text(R.string.settings_ring_time_title, "鳴らす時刻"),
        Text(R.string.settings_ring_vibrate, "バイブレーション"),
        Text(R.string.settings_show_next_alarm, "メイン画面に次のアラームを出す"),
        Text(R.string.settings_show_week_numbers, "予定一覧に週番号を出す"),
        Text(R.string.settings_sound_access_lost, "音声への継続アクセスを取得できませんでした。端末に保存したファイルを選び直してください。"),
        Text(R.string.settings_sound_custom, "アラーム音: カスタム"),
        Text(R.string.settings_sound_default, "アラーム音: 標準"),
        Text(R.string.settings_sound_pick, "選ぶ"),
        Text(R.string.settings_sound_volume_percent, "音量: 80%", 80),
        Text(R.string.settings_sound_volume_system, "音量: 端末設定"),
        Text(R.string.settings_theme_selected, "選択中"),
        Text(R.string.settings_weather_header, "ヘッダー"),
        Text(R.string.settings_weather_location_hint, "地点 (例: 東京)"),
        Text(R.string.settings_weather_ringing_screen, "鳴動画面"),
    )

    @Test
    @Config(qualifiers = "ja")
    fun japaneseKeepsTheOldText() {
        assertEquals(texts.map { it.japanese }, texts.map { res.getString(it.id, *it.args) })
    }

    @Test
    @Config(qualifiers = "en")
    fun englishHasNoJapanese() {
        val left = texts
            .map { t -> res.getString(t.id, *t.args.map { if (it is String) "x" else it }.toTypedArray()) }
            .filter { it.isBlank() || Regex("[\\u3000-\\u30ff\\u4e00-\\u9fff\\uff00-\\uffef]").containsMatchIn(it) }
        assertEquals(emptyList<String>(), left)
    }

    @Test
    @Config(qualifiers = "ja")
    fun reminderOffsetLabelFollowsTheLanguage_ja() {
        assertEquals(
            listOf("1日1時間前", "20分前", "2日3時間4分前", "0分前"),
            listOf(1500, 20, 3064, 0).map { reminderOffsetLabel(res, it) },
        )
        assertEquals(listOf("開始時", "5分前", "1時間前"), listOf(0, 5, 60).map { leadLabel(res, it) })
    }

    @Test
    @Config(qualifiers = "en")
    fun reminderOffsetLabelFollowsTheLanguage_en() {
        assertEquals(
            listOf("1 d 1 h before", "20 min before"),
            listOf(1500, 20).map { reminderOffsetLabel(res, it) },
        )
        assertEquals(listOf("At start", "5 min before", "1 h before"), listOf(0, 5, 60).map { leadLabel(res, it) })
    }
}
