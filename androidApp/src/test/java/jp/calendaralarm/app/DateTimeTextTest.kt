package jp.calendaralarm.app

import android.content.Context
import android.provider.Settings
import androidx.compose.runtime.derivedStateOf
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.ui.DatePattern
import jp.calendaralarm.app.ui.DateTimeText
import jp.calendaralarm.app.ui.ringTimePoints
import jp.calendaralarm.app.ui.ringTimesText
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/** 日付と時刻の書式が端末の地域と12/24時間の設定に従う (#293) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DateTimeTextTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun millis(hour: Int, minute: Int, second: Int = 0): Long =
        LocalDateTime(2026, 11, 16, hour, minute, second).toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds()

    private fun at1505(kind: DatePattern) = DateTimeText.format(context, kind, millis(15, 5))
    private fun at0805(kind: DatePattern) = DateTimeText.format(context, kind, millis(8, 5))

    private fun use(hours: String) {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, hours)
    }

    @Test
    @Config(qualifiers = "ja")
    fun japanese24HourKeepsTheOldPatterns() {
        assertEquals(
            mapOf(
                DatePattern.TIME to "H:mm",
                DatePattern.TIME_PADDED to "HH:mm",
                DatePattern.MONTH_DAY_WEEKDAY to "M月d日 (E)",
                DatePattern.SHORT_DATE_WEEKDAY to "M/d(E)",
                DatePattern.DAY_WEEKDAY to "d(E)",
                DatePattern.SHORT_DATE to "M/d",
                DatePattern.HOUR to "H時",
                DatePattern.TIME_SECONDS to "HH:mm:ss",
            ),
            DatePattern.entries.associateWith { DateTimeText.pattern(context.resources, Locale.JAPAN, true, it) },
        )
    }

    @Test
    @Config(qualifiers = "ja")
    fun japaneseFormatsMatchTheOldText() {
        assertEquals("15:05", at1505(DatePattern.TIME))
        assertEquals("8:05", at0805(DatePattern.TIME))
        assertEquals("08:05", at0805(DatePattern.TIME_PADDED))
        assertEquals("11月16日 (月)", at1505(DatePattern.MONTH_DAY_WEEKDAY))
        assertEquals("11/16(月)", at1505(DatePattern.SHORT_DATE_WEEKDAY))
        assertEquals("16(月)", at1505(DatePattern.DAY_WEEKDAY))
        assertEquals("15時", at1505(DatePattern.HOUR))
        assertEquals("11/16(月)", DateTimeText.format(context, DatePattern.SHORT_DATE_WEEKDAY, LocalDate(2026, 11, 16)))
        assertEquals("11/16(月) 15:05", DateTimeText.dateTime(context, DatePattern.SHORT_DATE_WEEKDAY, millis(15, 5)))
    }

    /** 12時間にしても、日付は日本語の並びのまま */
    @Test
    @Config(qualifiers = "ja")
    fun japanese12HourChangesOnlyTheTime() {
        use("12")
        assertEquals("午後3:05", at1505(DatePattern.TIME))
        assertEquals("午後3:05", at1505(DatePattern.TIME_PADDED))
        assertEquals("午後3時", at1505(DatePattern.HOUR))
        assertEquals("11月16日 (月)", at1505(DatePattern.MONTH_DAY_WEEKDAY))
        assertEquals("11/16(月)", at1505(DatePattern.SHORT_DATE_WEEKDAY))
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun usFollowsRegionAnd12Hour() {
        use("12")
        assertEquals("3:05 PM", at1505(DatePattern.TIME))
        assertEquals("8:05 AM", at0805(DatePattern.TIME_PADDED))
        assertEquals("Mon, Nov 16", at1505(DatePattern.MONTH_DAY_WEEKDAY))
        assertEquals("Mon, 11/16", at1505(DatePattern.SHORT_DATE_WEEKDAY))
        assertEquals("16 Mon", at1505(DatePattern.DAY_WEEKDAY))
        assertEquals("11/16", at1505(DatePattern.SHORT_DATE))
        assertEquals("3 PM", at1505(DatePattern.HOUR))
    }

    @Test
    @Config(qualifiers = "en-rGB")
    fun ukFollowsRegion() {
        use("24")
        assertEquals("15:05", at1505(DatePattern.TIME))
        assertEquals("Mon, 16 Nov", at1505(DatePattern.MONTH_DAY_WEEKDAY))
        assertEquals("Mon, 16/11", at1505(DatePattern.SHORT_DATE_WEEKDAY))
        assertEquals("Mon 16", at1505(DatePattern.DAY_WEEKDAY))
        assertEquals("16/11", at1505(DatePattern.SHORT_DATE))
        assertEquals("15", at1505(DatePattern.HOUR))
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun samplesFollow12Hour() {
        use("12")
        assertEquals(
            "Rings at 8:30 AM (App) · Rings at 8:55 AM (Google) · Event at 9:00 AM",
            ringTimesText(context, ringTimePoints(30, followCalendar = true)),
        )
        assertEquals("6:30 AM", DateTimeText.clock(context, 6, 30))
        assertEquals("12:00 AM", DateTimeText.clock(context, 0, 0))
        assertEquals("12:00 PM", DateTimeText.clock(context, 720))
    }

    /** 設定アプリで12/24時間を変えて画面に戻ると、出ている時刻が描き直される */
    @Test
    @Config(qualifiers = "en-rUS")
    fun refreshRedrawsTheTime() {
        use("12")
        DateTimeText.refresh(context)
        val shown = derivedStateOf { DateTimeText.clock(context, 15, 5) }
        assertEquals("3:05 PM", shown.value)
        use("24")
        DateTimeText.refresh(context)
        assertEquals("15:05", shown.value)
    }

    @Test
    @Config(qualifiers = "ja")
    fun auditRowFollowsTheHourSettingInJapanese() {
        assertEquals(
            "11/16 08:05:09",
            DateTimeText.dateTime(context, DatePattern.SHORT_DATE, millis(8, 5, 9), DatePattern.TIME_SECONDS),
        )
        use("12")
        assertEquals(
            "11/16 午前8:05:09",
            DateTimeText.dateTime(context, DatePattern.SHORT_DATE, millis(8, 5, 9), DatePattern.TIME_SECONDS),
        )
    }
}
