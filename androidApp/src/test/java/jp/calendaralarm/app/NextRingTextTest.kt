package jp.calendaralarm.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.shared.logic.NextRingDay
import jp.calendaralarm.app.ui.AlarmSavedNotice
import jp.calendaralarm.app.ui.alarmSavedNoticeText
import jp.calendaralarm.app.ui.nextRingRowText
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 一覧の「次」と保存の直後の知らせの文言 (#280) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NextRingTextTest {

    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private val today = NextRingDay.Label(NextRingDay.Kind.TODAY, LocalDate(2026, 11, 13), 7, 0)
    private val tomorrow = NextRingDay.Label(NextRingDay.Kind.TOMORROW, LocalDate(2026, 11, 14), 7, 0)
    private val later = NextRingDay.Label(NextRingDay.Kind.LATER, LocalDate(2026, 11, 15), 7, 0)

    private fun notice(label: NextRingDay.Label) = alarmSavedNoticeText(context, AlarmSavedNotice.Rings(label))

    @Test
    @Config(qualifiers = "ja")
    fun japaneseRowAndNotice() {
        assertEquals("次 今日 7:00", nextRingRowText(context, today))
        assertEquals("次 明日 7:00", nextRingRowText(context, tomorrow))
        assertEquals("次 11/15(日) 7:00", nextRingRowText(context, later))
        assertEquals("今日 7:00 に鳴ります", notice(today))
        assertEquals("明日 7:00 に鳴ります", notice(tomorrow))
        assertEquals("11/15(日) 7:00 に鳴ります", notice(later))
        assertEquals("保存しました。このアラームはオフです", alarmSavedNoticeText(context, AlarmSavedNotice.Off))
        assertEquals(
            "保存しました。すべてのアラームをミュート中なので鳴りません",
            alarmSavedNoticeText(context, AlarmSavedNotice.AllMuted),
        )
        assertEquals("保存しました。まだ予約できていません", alarmSavedNoticeText(context, AlarmSavedNotice.NotBooked))
        assertEquals("保存しました。この先に鳴る日がありません", alarmSavedNoticeText(context, AlarmSavedNotice.NoUpcoming))
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun englishRowAndNotice() {
        assertEquals("Next today 7:00 AM", nextRingRowText(context, today))
        assertEquals("Next tomorrow 7:00 AM", nextRingRowText(context, tomorrow))
        assertEquals("Next Sun, 11/15 7:00 AM", nextRingRowText(context, later))
        assertEquals("Rings today at 7:00 AM", notice(today))
        assertEquals("Rings tomorrow at 7:00 AM", notice(tomorrow))
        assertEquals("Rings Sun, 11/15 at 7:00 AM", notice(later))
        assertEquals("Saved. This alarm is off", alarmSavedNoticeText(context, AlarmSavedNotice.Off))
        assertEquals("Saved. All alarms are muted, so it will not ring", alarmSavedNoticeText(context, AlarmSavedNotice.AllMuted))
        assertEquals("Saved. It is not scheduled yet", alarmSavedNoticeText(context, AlarmSavedNotice.NotBooked))
        assertEquals("Saved. There is no upcoming ring", alarmSavedNoticeText(context, AlarmSavedNotice.NoUpcoming))
    }

    @Test
    fun noticeOrderOffBeatsMuteBeatsNone() {
        val tokyo = TimeZone.of("Asia/Tokyo")
        val now = LocalDateTime(2026, 11, 13, 8, 0).toInstant(tokyo).toEpochMilliseconds()
        val next = LocalDateTime(2026, 11, 14, 7, 0).toInstant(tokyo).toEpochMilliseconds()
        fun of(enabled: Boolean, muteAll: Boolean, nextTriggerAtMillis: Long?, hasOccurrence: Boolean) =
            AlarmSavedNotice.of(enabled, muteAll, nextTriggerAtMillis, hasOccurrence, now, tokyo)
        assertEquals(AlarmSavedNotice.Off, of(false, true, null, true))
        assertEquals(AlarmSavedNotice.AllMuted, of(true, true, next, true))
        assertEquals(AlarmSavedNotice.NoUpcoming, of(true, false, null, false))
        assertEquals(AlarmSavedNotice.NotBooked, of(true, false, null, true))
        assertEquals(AlarmSavedNotice.Rings(tomorrow), of(true, false, next, true))
    }
}
