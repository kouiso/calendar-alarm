package jp.calendaralarm.app.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import jp.calendaralarm.app.R
import kotlinx.datetime.DayOfWeek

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

/** 曜日の短い名前。日本語は「月」。月表示の「月」と同じ字なので、曜日は専用の文言を引く */
@Composable
internal fun weekdayShort(day: DayOfWeek): String = stringResource(weekdayShortRes(day))
