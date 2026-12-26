package com.calendaralarm

import android.content.ComponentName
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.data.SettingsRepository
import com.calendaralarm.shared.model.DailyForecast
import com.calendaralarm.shared.weather.WeatherApi
import com.calendaralarm.shared.weather.WeatherKind
import com.calendaralarm.ui.labelRes
import com.calendaralarm.ui.theme.AppPalette
import com.calendaralarm.ui.weatherDailySummary
import com.calendaralarm.ui.weatherWord
import com.calendaralarm.widget.NextAlarmWidgetReceiver
import kotlinx.datetime.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #367: タブ・予定表示・テーマ名・既定タイマー・天気・カレンダー名・テスト鳴動の文言が ja/en で引ける。
 * ja は移す前の直書きと一字一句同じであること (見た目を変えない) を固定する。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemainingScreenStringsTest {

    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun s(id: Int, vararg args: Any) = context.getString(id, *args)

    @Test
    @Config(qualifiers = "ja")
    fun japaneseKeepsTheOriginalText() {
        assertEquals(listOf("予定", "アラーム", "タイマー", "設定"),
            listOf(R.string.tab_agenda, R.string.tab_alarms, R.string.tab_timer, R.string.tab_settings).map { s(it) })
        assertEquals("予定なし", s(R.string.agenda_no_events))
        assertEquals("終日", s(R.string.agenda_all_day))
        assertEquals("(タイトルなし)", s(R.string.agenda_untitled))
        assertEquals("今 09:05", s(R.string.agenda_now_label, "09:05"))
        assertEquals("9:00〜10:30", s(R.string.agenda_time_range, "9:00", "10:30"))
        assertEquals("カレンダー", s(R.string.calendar_default_name))
        assertEquals("テスト鳴動", s(R.string.ask_test_ring_label))
        assertEquals(
            listOf("ゆで卵", "パスタ", "紅茶", "ピザ", "仮眠", "集中", "筋トレ休憩"),
            SettingsRepository.defaultTimerPresets(context).map { it.label },
        )
    }

    @Test
    @Config(qualifiers = "en")
    fun englishResolvesTheSameKeys() {
        assertEquals(listOf("Agenda", "Alarms", "Timer", "Settings"),
            listOf(R.string.tab_agenda, R.string.tab_alarms, R.string.tab_timer, R.string.tab_settings).map { s(it) })
        assertEquals("No events", s(R.string.agenda_no_events))
        assertEquals("All day", s(R.string.agenda_all_day))
        assertEquals("(No title)", s(R.string.agenda_untitled))
        assertEquals("Now 09:05", s(R.string.agenda_now_label, "09:05"))
        assertEquals("9:00–10:30", s(R.string.agenda_time_range, "9:00", "10:30"))
        assertEquals("Calendar", s(R.string.calendar_default_name))
        assertEquals("Test alarm", s(R.string.ask_test_ring_label))
        assertEquals(
            listOf("Boiled egg", "Pasta", "Tea", "Pizza", "Nap", "Focus", "Workout break"),
            SettingsRepository.defaultTimerPresets(context).map { it.label },
        )
    }

    @Test
    @Config(qualifiers = "ja")
    fun japaneseThemeNamesMatchTheOldLabels() {
        val old = mapOf(
            "indigo" to "インディゴ", "amber" to "琥珀", "forest" to "森", "ocean" to "海", "rose" to "薔薇",
            "violet" to "紫", "mono" to "墨", "sky" to "空", "orange" to "橙", "sakura" to "桜",
        )
        assertEquals(old.keys, AppPalette.entries.map { it.id }.toSet())
        AppPalette.entries.forEach { assertEquals(old[it.id], s(it.labelRes)) }
    }

    @Test
    @Config(qualifiers = "en")
    fun everyThemeHasAnEnglishName() {
        AppPalette.entries.forEach {
            val en = s(it.labelRes)
            assertEquals("${it.id} が日本語のまま", false, en.any { c -> c.code > 0x2FFF })
        }
        assertEquals("Indigo", s(AppPalette.INDIGO.labelRes))
        assertEquals("Ink", s(AppPalette.MONO.labelRes))
    }

    @Test
    @Config(qualifiers = "ja")
    fun japaneseWeatherWordsMatchTheOldDescribe() {
        val words = mapOf(
            0 to "快晴",
            1 to "晴れ",
            2 to "一部曇り",
            3 to "曇り",
            45 to "霧",
            51 to "霧雨",
            56 to "着氷霧雨",
            61 to "雨",
            66 to "着氷雨",
            71 to "雪",
            77 to "雪粒",
            80 to "にわか雨",
            85 to "にわか雪",
            95 to "雷雨",
            96 to "雹伴う雷雨",
            1234 to "不明",
        )
        words.forEach { (code, word) -> assertEquals("code $code", word, s(WeatherApi.kindOf(code).labelRes())) }
    }

    @Test
    @Config(qualifiers = "en")
    fun englishWeatherWordsExistForEveryKind() {
        val words = WeatherKind.entries.map { s(it.labelRes()) }
        assertEquals("同じ英語が2種類に付いている", words.size, words.toSet().size)
        assertEquals("Clear", s(WeatherApi.kindOf(0).labelRes()))
        assertEquals("Thunderstorm with hail", s(WeatherApi.kindOf(99).labelRes()))
        assertEquals("Unknown", s(WeatherApi.kindOf(1234).labelRes()))
        words.forEach { assertEquals("日本語が残っている: $it", false, it.any { c -> c.code > 0x2FFF }) }
    }

    private fun weatherSummaries() = listOf(40, null).map {
        weatherDailySummary(context.resources, DailyForecast(LocalDate(2026, 11, 16), 61, 20.4, 12.0, it))
    }

    @Test
    @Config(qualifiers = "ja")
    fun japaneseWeatherSummaryKeepsTheOldText() {
        assertEquals(listOf("雨 20°/12° 降水40%", "雨 20°/12°"), weatherSummaries())
    }

    @Test
    @Config(qualifiers = "en")
    fun englishWeatherSummaryHasNoJapanese() {
        assertEquals(listOf("Rain 20°/12° Precip. 40%", "Rain 20°/12°"), weatherSummaries())
    }

    private fun weatherWords() = listOf(0, 99, 1234).map { weatherWord(context.resources, it) }

    @Test
    @Config(qualifiers = "ja")
    fun weatherWordFollowsTheLanguage_ja() {
        assertEquals(listOf("快晴", "雹伴う雷雨", "不明"), weatherWords())
    }

    @Test
    @Config(qualifiers = "en")
    fun weatherWordFollowsTheLanguage_en() {
        assertEquals(listOf("Clear", "Thunderstorm with hail", "Unknown"), weatherWords())
    }

    /** ホーム画面でウィジェットを選ぶ時に出る名前 */
    private fun widgetLabel(): String {
        val widget = ComponentName(context, NextAlarmWidgetReceiver::class.java)
        return context.packageManager.getReceiverInfo(widget, 0).loadLabel(context.packageManager).toString()
    }

    @Test
    @Config(qualifiers = "ja")
    fun widgetNameFollowsTheLanguage_ja() {
        assertEquals("次のアラーム", widgetLabel())
    }

    @Test
    @Config(qualifiers = "en")
    fun widgetNameFollowsTheLanguage_en() {
        assertEquals("Next alarm", widgetLabel())
    }
}
