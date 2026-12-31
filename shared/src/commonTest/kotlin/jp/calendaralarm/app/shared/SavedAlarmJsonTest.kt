package jp.calendaralarm.app.shared

import jp.calendaralarm.app.shared.model.StandaloneAlarm
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * iPhone は曜日と休止日を文字列で保存し、この型で読む。Android は休止日を LocalDate の文字で保存する。
 * 日時の部品を上げた時に文字の形が変わると、保存済みのアラームが鳴らなくなるため形を固定する (#540)
 */
class SavedAlarmJsonTest {
    private val saved =
        """{"id":7,"hour":6,"minute":30,"daysOfWeek":["MONDAY","SUNDAY"],"exceptions":["2026-01-05","2026-12-31"]}"""
    private val alarm = StandaloneAlarm(
        id = 7,
        hour = 6,
        minute = 30,
        daysOfWeek = setOf(DayOfWeek.MONDAY, DayOfWeek.SUNDAY),
        exceptions = setOf(LocalDate(2026, 1, 5), LocalDate(2026, 12, 31)),
    )

    @Test
    fun savedAlarmIsReadBack() {
        assertEquals(alarm, Json.decodeFromString(StandaloneAlarm.serializer(), saved))
    }

    @Test
    fun alarmIsWrittenInTheSameForm() {
        assertEquals(saved, Json.encodeToString(StandaloneAlarm.serializer(), alarm))
    }

    @Test
    fun exceptionDateTextRoundTrips() {
        assertEquals("2026-01-05", LocalDate(2026, 1, 5).toString())
        assertEquals(LocalDate(2026, 1, 5), LocalDate.parse("2026-01-05"))
    }
}
