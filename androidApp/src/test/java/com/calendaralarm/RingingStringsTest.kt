package com.calendaralarm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 鳴動の画面と通知の文言。日本語はコードに直接書いていた時と一字一句同じにする (#292) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RingingStringsTest {

    private val res get() = ApplicationProvider.getApplicationContext<Context>().resources

    private fun texts() = listOf(
        res.getString(R.string.alarm_title_default),
        res.getString(R.string.alarm_title_timer),
        res.getString(R.string.ring_notification_body),
        res.getString(R.string.ring_channel_name),
        res.getString(R.string.ring_channel_name_no_vibration),
        res.getString(R.string.ring_channel_desc),
        res.getQuantityString(R.plurals.ring_starts_in_minutes, 1, 1),
        res.getQuantityString(R.plurals.ring_starts_in_minutes, 5, 5),
        res.getString(R.string.ring_starts_soon),
        res.getString(R.string.ring_snooze_minutes, 10),
        res.getString(R.string.ring_snooze_choose_closed),
        res.getString(R.string.ring_snooze_choose_open),
        res.getString(R.string.ring_snooze_chip, 5),
        res.getString(R.string.ring_footer_separator),
        res.getString(R.string.ring_open_source),
        res.getString(R.string.ring_slide_to_stop),
        res.getString(R.string.ring_slide_to_stop_hint),
        res.getString(R.string.common_stop),
    )

    @Test
    @Config(qualifiers = "ja")
    fun japaneseIsUnchanged() = assertEquals(
        listOf(
            "アラーム", "タイマー", "「停止」でそのまま止められます",
            "アラーム", "アラーム（バイブなし）", "アラーム鳴動時のフルスクリーン通知",
            "1分後に開始", "5分後に開始", "まもなく開始",
            "スヌーズ 10分", "スヌーズ時間を選ぶ ▾", "スヌーズ時間を選ぶ ▴", "+5分",
            "・", "通知元を開く", "スライドして停止", "スライドして停止 ›", "停止",
        ),
        texts(),
    )

    @Test
    @Config(qualifiers = "en")
    fun englishHasNoJapanese() = assertEquals(
        listOf(
            "Alarm", "Timer", "Tap “Stop” to stop it right here",
            "Alarms", "Alarms (no vibration)", "Full-screen notification while an alarm rings",
            "Starts in 1 minute", "Starts in 5 minutes", "Starting soon",
            "Snooze 10 min", "Choose snooze time ▾", "Choose snooze time ▴", "+5 min",
            "·", "Open source app", "Slide to stop", "Slide to stop ›", "Stop",
        ),
        texts(),
    )
}
