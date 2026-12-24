package com.calendaralarm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.shared.logic.NextRingDay
import com.calendaralarm.ui.AlarmSavedNotice
import com.calendaralarm.ui.alarmSavedNoticeText
import com.calendaralarm.ui.nextRingRowText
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

    private val res get() = ApplicationProvider.getApplicationContext<Context>().resources

    private val today = NextRingDay.Label(NextRingDay.Kind.TODAY, LocalDate(2026, 11, 13), 7, 0)
    private val tomorrow = NextRingDay.Label(NextRingDay.Kind.TOMORROW, LocalDate(2026, 11, 14), 7, 0)
    private val later = NextRingDay.Label(NextRingDay.Kind.LATER, LocalDate(2026, 11, 15), 7, 0)

    private fun notice(label: NextRingDay.Label) = alarmSavedNoticeText(res, AlarmSavedNotice.Rings(label))

    @Test
    @Config(qualifiers = "ja")
    fun japaneseRowAndNotice() {
        assertEquals("次 今日 7:00", nextRingRowText(res, today))
        assertEquals("次 明日 7:00", nextRingRowText(res, tomorrow))
        assertEquals("次 11/15(日) 7:00", nextRingRowText(res, later))
        assertEquals("今日 7:00 に鳴ります", notice(today))
        assertEquals("明日 7:00 に鳴ります", notice(tomorrow))
        assertEquals("11/15(日) 7:00 に鳴ります", notice(later))
        assertEquals("保存しました。このアラームはオフです", alarmSavedNoticeText(res, AlarmSavedNotice.Off))
        assertEquals(
            "保存しました。すべてのアラームをミュート中なので鳴りません",
            alarmSavedNoticeText(res, AlarmSavedNotice.AllMuted),
        )
        assertEquals("保存しました。まだ予約できていません", alarmSavedNoticeText(res, AlarmSavedNotice.NotBooked))
        assertEquals("保存しました。この先に鳴る日がありません", alarmSavedNoticeText(res, AlarmSavedNotice.NoUpcoming))
    }

    @Test
    @Config(qualifiers = "en")
    fun englishRowAndNotice() {
        assertEquals("Next today 7:00", nextRingRowText(res, today))
        assertEquals("Next tomorrow 7:00", nextRingRowText(res, tomorrow))
        assertEquals("Next Sun 11/15 7:00", nextRingRowText(res, later))
        assertEquals("Rings today at 7:00", notice(today))
        assertEquals("Rings tomorrow at 7:00", notice(tomorrow))
        assertEquals("Rings Sun 11/15 at 7:00", notice(later))
        assertEquals("Saved. This alarm is off", alarmSavedNoticeText(res, AlarmSavedNotice.Off))
        assertEquals("Saved. All alarms are muted, so it will not ring", alarmSavedNoticeText(res, AlarmSavedNotice.AllMuted))
        assertEquals("Saved. It is not scheduled yet", alarmSavedNoticeText(res, AlarmSavedNotice.NotBooked))
        assertEquals("Saved. There is no upcoming ring", alarmSavedNoticeText(res, AlarmSavedNotice.NoUpcoming))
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
