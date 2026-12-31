package jp.calendaralarm.app

import jp.calendaralarm.app.data.AlarmRepository
import jp.calendaralarm.app.shared.model.CalendarEvent
import jp.calendaralarm.app.shared.model.EventAction
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toInstant

/** 板 d68/home.dc.html の見本の予定。形の試験と板の画像の試験で同じ物を使う (#338) */
internal object AgendaBoardItems {
    val DAY = LocalDate(2030, 10, 29)
    val NEXT_DAY = LocalDate(2030, 10, 30)
    private const val BLUE = 0xFF8AB4F8.toInt()
    private const val PINK = 0xFFF4A3B5.toInt()
    private const val TEAL = 0xFF86D2C7.toInt()

    fun at(hour: Int, minute: Int = 0, day: LocalDate = DAY): Long =
        LocalDateTime(day.year, day.month.number, day.day, hour, minute)
            .toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds()

    fun timed(
        title: String,
        start: Long,
        minutes: Int,
        calendar: String = "仕事",
        color: Int = BLUE,
        minutesBefore: Int = 10,
        extra: List<Int> = emptyList(),
        action: EventAction = EventAction.ALARM,
        location: String = "",
        hasOverride: Boolean = false,
    ) = AlarmRepository.AgendaItem(
        event = CalendarEvent(
            id = title, calendarId = calendar, title = title,
            startMillis = start, endMillis = start + minutes * 60_000L, allDay = false, location = location,
        ),
        calendarName = calendar,
        calendarColor = color,
        startAction = action,
        reminderAction = action,
        minutesBefore = minutesBefore,
        extraOffsets = extra,
        hasOverride = hasOverride,
    )

    val meeting = timed("定例ミーティング", at(9), 60, extra = listOf(5), hasOverride = true)
    val dentist = timed("歯医者", at(13, 30), 30, calendar = "プライベート", color = PINK, minutesBefore = 30)
    val gym = timed("ジム", at(18), 60, calendar = "プライベート", color = TEAL, minutesBefore = 0)
    val trip = NEXT_DAY.toEpochDays().toLong().let { it * 86_400_000L }.let { start ->
        timed("出張", start, 24 * 60, minutesBefore = 0).let {
            it.copy(event = it.event.copy(allDay = true, location = "大阪"))
        }
    }
    val all = listOf(meeting, dentist, gym, trip)
}
