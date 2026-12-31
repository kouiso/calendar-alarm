package jp.calendaralarm.app.shared

import jp.calendaralarm.app.shared.logic.NextRingDay
import jp.calendaralarm.app.shared.logic.NextRingDay.Kind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

class NextRingDayTest {
    private val tokyo = TimeZone.of("Asia/Tokyo")

    private fun jst(text: String): Long = LocalDateTime.parse(text).toInstant(tokyo).toEpochMilliseconds()

    private fun label(trigger: String, now: String) = NextRingDay.of(jst(trigger), jst(now), tokyo)

    @Test
    fun `同じ日なら今日、翌日なら明日、その先は日付`() {
        val now = "2026-11-14T22:00:00"
        assertEquals(NextRingDay.Label(Kind.TODAY, LocalDate(2026, 11, 14), 23, 0), label("2026-11-14T23:00:00", now))
        assertEquals(NextRingDay.Label(Kind.TOMORROW, LocalDate(2026, 11, 15), 7, 0), label("2026-11-15T07:00:00", now))
        assertEquals(NextRingDay.Label(Kind.LATER, LocalDate(2026, 11, 16), 7, 0), label("2026-11-16T07:00:00", now))
    }

    @Test
    fun `月と年をまたぐ翌日も明日`() {
        assertEquals(Kind.TOMORROW, label("2026-12-01T07:00:00", "2026-11-30T08:00:00").kind)
        assertEquals(Kind.TOMORROW, label("2027-01-01T07:00:00", "2026-12-31T08:00:00").kind)
    }

    @Test
    fun `日付は端末のタイムゾーンで数える`() {
        assertEquals(Kind.TOMORROW, label("2026-11-15T00:10:00", "2026-11-14T23:30:00").kind)
    }

    @Test
    fun `猶予の中の過去の行は今日`() {
        assertEquals(Kind.TODAY, label("2026-11-13T23:59:00", "2026-11-14T00:10:00").kind)
    }
}
