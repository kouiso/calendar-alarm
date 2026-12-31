package jp.calendaralarm.app.ui

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import jp.calendaralarm.app.R

/** タイマーのプリセットの長さ。「5分」「1分30秒」「45秒」 */
internal fun timerDurationLabel(res: Resources, seconds: Int): String {
    val minutes = seconds / 60
    val rest = seconds % 60
    return when {
        rest == 0 -> res.getQuantityString(R.plurals.timer_duration_minutes, minutes, minutes)
        minutes > 0 -> res.getString(R.string.timer_duration_min_sec, minutes, rest)
        else -> res.getQuantityString(R.plurals.timer_duration_seconds, rest, rest)
    }
}

@Composable
internal fun timerDurationLabel(seconds: Int): String = timerDurationLabel(LocalResources.current, seconds)
