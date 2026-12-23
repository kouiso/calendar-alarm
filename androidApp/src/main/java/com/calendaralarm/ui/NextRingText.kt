package com.calendaralarm.ui

import android.content.res.Resources
import androidx.annotation.StringRes
import com.calendaralarm.R
import com.calendaralarm.shared.logic.NextRingDay
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.TimeZone

/** アラームを保存した直後に知らせる中身 (#280) */
internal sealed interface AlarmSavedNotice {
    data class Rings(val label: NextRingDay.Label) : AlarmSavedNotice
    data object Off : AlarmSavedNotice
    data object AllMuted : AlarmSavedNotice
    data object NoUpcoming : AlarmSavedNotice

    companion object {
        /** 鳴らない理由が重なる時は、利用者がこの画面で決めたスイッチを先に知らせる */
        fun of(
            enabled: Boolean,
            muteAll: Boolean,
            nextTriggerAtMillis: Long?,
            nowMillis: Long,
            zone: TimeZone = TimeZone.currentSystemDefault(),
        ): AlarmSavedNotice = when {
            !enabled -> Off
            muteAll -> AllMuted
            nextTriggerAtMillis == null -> NoUpcoming
            else -> Rings(NextRingDay.of(nextTriggerAtMillis, nowMillis, zone))
        }
    }
}

@StringRes
internal fun weekdayShortRes(day: DayOfWeek): Int = when (day) {
    DayOfWeek.MONDAY -> R.string.weekday_short_monday
    DayOfWeek.TUESDAY -> R.string.weekday_short_tuesday
    DayOfWeek.WEDNESDAY -> R.string.weekday_short_wednesday
    DayOfWeek.THURSDAY -> R.string.weekday_short_thursday
    DayOfWeek.FRIDAY -> R.string.weekday_short_friday
    DayOfWeek.SATURDAY -> R.string.weekday_short_saturday
    else -> R.string.weekday_short_sunday
}

internal fun nextRingClock(label: NextRingDay.Label): String = "%d:%02d".format(label.hour, label.minute)

/** 一覧の行の「次」 */
internal fun nextRingRowText(res: Resources, label: NextRingDay.Label): String =
    ringDayText(res, label, R.string.alarms_next_today, R.string.alarms_next_tomorrow, R.string.alarms_next_date)

internal fun alarmSavedNoticeText(res: Resources, notice: AlarmSavedNotice): String = when (notice) {
    is AlarmSavedNotice.Rings ->
        ringDayText(res, notice.label, R.string.alarm_saved_today, R.string.alarm_saved_tomorrow, R.string.alarm_saved_date)
    AlarmSavedNotice.Off -> res.getString(R.string.alarm_saved_off)
    AlarmSavedNotice.AllMuted -> res.getString(R.string.alarm_saved_all_muted)
    AlarmSavedNotice.NoUpcoming -> res.getString(R.string.alarm_saved_no_upcoming)
}

private fun ringDayText(
    res: Resources,
    label: NextRingDay.Label,
    @StringRes today: Int,
    @StringRes tomorrow: Int,
    @StringRes later: Int,
): String {
    val clock = nextRingClock(label)
    return when (label.kind) {
        NextRingDay.Kind.TODAY -> res.getString(today, clock)
        NextRingDay.Kind.TOMORROW -> res.getString(tomorrow, clock)
        NextRingDay.Kind.LATER -> res.getString(
            later, label.date.monthNumber, label.date.dayOfMonth, res.getString(weekdayShortRes(label.date.dayOfWeek)), clock,
        )
    }
}
