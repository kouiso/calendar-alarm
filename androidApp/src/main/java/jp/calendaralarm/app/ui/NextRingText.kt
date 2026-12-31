package jp.calendaralarm.app.ui

import android.content.Context
import androidx.annotation.StringRes
import jp.calendaralarm.app.R
import jp.calendaralarm.app.shared.logic.NextRingDay
import kotlinx.datetime.TimeZone

/** アラームを保存した直後に知らせる中身 (#280) */
internal sealed interface AlarmSavedNotice {
    data class Rings(val label: NextRingDay.Label) : AlarmSavedNotice
    data object Off : AlarmSavedNotice
    data object AllMuted : AlarmSavedNotice
    data object NotBooked : AlarmSavedNotice
    data object NoUpcoming : AlarmSavedNotice

    companion object {
        /** 鳴らない理由が重なる時は、利用者がこの画面で決めたスイッチを先に知らせる */
        fun of(
            enabled: Boolean,
            muteAll: Boolean,
            nextTriggerAtMillis: Long?,
            hasOccurrence: Boolean,
            nowMillis: Long,
            zone: TimeZone = TimeZone.currentSystemDefault(),
        ): AlarmSavedNotice = when {
            !enabled -> Off
            muteAll -> AllMuted
            nextTriggerAtMillis == null -> if (hasOccurrence) NotBooked else NoUpcoming
            else -> Rings(NextRingDay.of(nextTriggerAtMillis, nowMillis, zone))
        }
    }
}

/** 一覧の行の「次」 */
internal fun nextRingRowText(context: Context, label: NextRingDay.Label): String =
    ringDayText(context, label, R.string.alarms_next_today, R.string.alarms_next_tomorrow, R.string.alarms_next_date)

internal fun alarmSavedNoticeText(context: Context, notice: AlarmSavedNotice): String = when (notice) {
    is AlarmSavedNotice.Rings ->
        ringDayText(context, notice.label, R.string.alarm_saved_today, R.string.alarm_saved_tomorrow, R.string.alarm_saved_date)
    AlarmSavedNotice.Off -> context.getString(R.string.alarm_saved_off)
    AlarmSavedNotice.AllMuted -> context.getString(R.string.alarm_saved_all_muted)
    AlarmSavedNotice.NotBooked -> context.getString(R.string.alarm_saved_not_booked)
    AlarmSavedNotice.NoUpcoming -> context.getString(R.string.alarm_saved_no_upcoming)
}

private fun ringDayText(
    context: Context,
    label: NextRingDay.Label,
    @StringRes today: Int,
    @StringRes tomorrow: Int,
    @StringRes later: Int,
): String {
    val clock = DateTimeText.clock(context, label.hour, label.minute)
    return when (label.kind) {
        NextRingDay.Kind.TODAY -> context.getString(today, clock)
        NextRingDay.Kind.TOMORROW -> context.getString(tomorrow, clock)
        NextRingDay.Kind.LATER -> context.getString(
            later, DateTimeText.format(context, DatePattern.SHORT_DATE_WEEKDAY, label.date), clock,
        )
    }
}
