package com.calendaralarm.shared.logic

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime

/**
 * 次に鳴る時刻が今日・明日・その先のどれかを決める (#280)。
 * 文言は返さず、種類と日付と時刻だけを返す。文言は各 OS で引く ([RingStatus] と同じ分け方)。
 */
object NextRingDay {
    enum class Kind { TODAY, TOMORROW, LATER }

    data class Label(val kind: Kind, val date: LocalDate, val hour: Int, val minute: Int)

    fun of(triggerAtMillis: Long, nowMillis: Long, zone: TimeZone = TimeZone.currentSystemDefault()): Label {
        val trigger = Instant.fromEpochMilliseconds(triggerAtMillis).toLocalDateTime(zone)
        val today = Instant.fromEpochMilliseconds(nowMillis).toLocalDateTime(zone).date
        val kind = when {
            // NOTE: 0時をまたいだ猶予の中の行は昨日の日付だが、これから鳴るので今日に数える
            trigger.date <= today -> Kind.TODAY
            trigger.date == today.plus(1, DateTimeUnit.DAY) -> Kind.TOMORROW
            else -> Kind.LATER
        }
        return Label(kind, trigger.date, trigger.hour, trigger.minute)
    }
}
