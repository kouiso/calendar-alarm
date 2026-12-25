package com.calendaralarm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.ui.ViewMode
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 予定の画面の文言が文字リソースから引ける (#290)。日本語は移す前の直書きと一字一句同じにする */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AgendaStringsTest {

    private class Text(val id: Int, val japanese: String, vararg val args: Any)

    private val res get() = ApplicationProvider.getApplicationContext<Context>().resources

    private val texts = listOf(
        Text(R.string.agenda_banner_fix, "直す"),
        Text(R.string.agenda_banner_see_cause, "原因を見る"),
        Text(R.string.agenda_empty_hint, "カレンダーに予定を入れると、ここに並んで前もって鳴ります"),
        Text(R.string.agenda_empty_two_weeks, "この先2週間の予定はありません"),
        Text(R.string.agenda_forecast_at, "東京・08:05 の予報", "東京", "08:05"),
        Text(R.string.agenda_location, "場所"),
        Text(R.string.agenda_next_alarm, "次のアラーム"),
        Text(R.string.agenda_next_alarm_none, "なし"),
        Text(R.string.agenda_reset_override, "既定に戻す"),
        Text(R.string.agenda_search, "予定を検索"),
        Text(R.string.agenda_search_clear, "クリア"),
        Text(R.string.agenda_search_hint, "タイトルで絞り込み"),
        Text(R.string.agenda_search_no_match, "該当する予定はありません"),
        Text(R.string.agenda_status_description, "鳴動の状態: 鳴る準備ができています", "鳴る準備ができています"),
        Text(R.string.agenda_switch_account_off, "このアカウントは鳴らさない設定です。設定のカレンダー欄のアカウントで変えられます"),
        Text(R.string.agenda_switch_all_day_off, "このカレンダーは終日の予定を鳴らさない設定です。設定のカレンダー欄で変えられます"),
        Text(R.string.agenda_switch_all_muted, "アラームをすべてミュート中です。設定で解除できます"),
        Text(R.string.agenda_switch_calendar_off, "カレンダーが鳴らさない設定です。設定のカレンダー欄で変えられます"),
        Text(R.string.agenda_switch_event_fallback, "予定"),
        Text(R.string.agenda_switch_ring_for, "定例で鳴らす", "定例"),
        Text(R.string.agenda_today, "今日"),
        Text(R.string.agenda_tomorrow, "明日"),
        Text(R.string.agenda_week_number, "第44週", 44),
        Text(R.string.minutes_before, "10分前", 10),
        Text(R.string.agenda_switch_failed, "変更できませんでした。もう一度押してください。"),
        Text(R.string.agenda_switch_not_booked, "変更は保存しましたが、アラームに反映できていません。"),
        Text(R.string.settings_test_ring_pending, "10秒後に鳴ります"),
        Text(R.string.settings_weather_saved, "地点を保存しました"),
        Text(R.string.settings_weather_cleared, "地点を消しました。この地点の天気は出しません。"),
        Text(R.string.settings_background_failed, "画像を読み込めませんでした"),
        Text(R.string.trouble_rechecked, "点検し直しました"),
        Text(R.string.sync_now, "予定を取り込み直す"),
        Text(R.string.sync_in_progress, "取り込み直しています"),
        Text(R.string.sync_done_changed, "取り込み直しました。アラームを更新しました。"),
        Text(R.string.sync_done_same, "取り込み直しました。変更はありません。"),
        Text(R.string.sync_no_permission, "カレンダーの許可が無いので、予定を取り込めません。"),
        Text(R.string.sync_no_permission_action, "直す"),
        Text(R.string.sync_unreadable, "カレンダーを読めませんでした。前の予約はそのままです。"),
        Text(R.string.sync_refused, "予約できなかったアラームがあります。"),
        Text(R.string.sync_refused_permission, "予約できなかったアラームがあります。許可を確かめてください。"),
        Text(R.string.sync_failed, "取り込み直せませんでした。もう一度押してください。"),
        Text(R.string.sync_failed_action, "もう一度"),
        Text(R.string.sync_slow, "取り込みに時間がかかっています。終わったら知らせます。"),
    )

    private fun permissions(count: Int) =
        res.getQuantityString(R.plurals.agenda_banner_missing_permissions, count, count)

    @Test
    @Config(qualifiers = "ja")
    fun japaneseKeepsTheOldText() {
        assertEquals(texts.map { it.japanese }, texts.map { res.getString(it.id, *it.args) })
        assertEquals("許可が2つ足りません。鳴らない・止められないことがあります", permissions(2))
        assertEquals("H時", res.getString(R.string.time_pattern_hour))
    }

    @Test
    @Config(qualifiers = "en")
    fun englishHasNoJapanese() {
        val left = texts
            .map { t -> res.getString(t.id, *t.args.map { if (it is String) "x" else it }.toTypedArray()) }
            .filter { it.isBlank() || Regex("[\\u3000-\\u30ff\\u4e00-\\u9fff\\uff00-\\uffef]").containsMatchIn(it) }
        assertEquals(emptyList<String>(), left)
        assertEquals("1 permission is missing. Alarms may not ring or stop", permissions(1))
        assertEquals("2 permissions are missing. Alarms may not ring or stop", permissions(2))
    }

    private fun viewModes() = ViewMode.entries.map { res.getString(it.labelRes()) }

    @Test
    @Config(qualifiers = "ja")
    fun viewModeLabelsFollowTheLanguage_ja() {
        assertEquals(listOf("一覧", "月", "3日", "時間軸"), viewModes())
    }

    @Test
    @Config(qualifiers = "en")
    fun viewModeLabelsFollowTheLanguage_en() {
        assertEquals(listOf("List", "Month", "3 days", "Timeline"), viewModes())
    }
}
