package jp.calendaralarm.app

import android.content.ComponentName
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.data.SettingsRepository
import jp.calendaralarm.app.ui.theme.AppPalette
import jp.calendaralarm.app.widget.NextAlarmWidgetReceiver
import kotlinx.datetime.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #367: タブ・予定表示・テーマ名・既定タイマー・カレンダー名・テスト鳴動の文言が ja/en で引ける。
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
