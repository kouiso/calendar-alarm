package com.calendaralarm.ui

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.calendaralarm.R
import com.calendaralarm.shared.logic.RingSource
import com.calendaralarm.shared.logic.RingTime
import com.calendaralarm.shared.logic.SettingsPreview

/** 設定の「鳴る時刻」のカードの例。「8:30（アプリ）・8:55（Google）」 */
internal fun ringTimesText(res: Resources, times: List<RingTime>): String =
    times.joinToString(res.getString(R.string.settings_preview_time_separator)) { time ->
        val sources = time.sources.joinToString(res.getString(R.string.settings_preview_source_separator)) {
            res.getString(
                when (it) {
                    RingSource.APP -> R.string.settings_preview_source_app
                    RingSource.GOOGLE -> R.string.settings_preview_source_google
                },
            )
        }
        res.getString(R.string.settings_preview_time_with_sources, SettingsPreview.clock(time.minuteOfDay), sources)
    }

@Composable
internal fun ringTimesText(times: List<RingTime>): String = ringTimesText(LocalContext.current.resources, times)
