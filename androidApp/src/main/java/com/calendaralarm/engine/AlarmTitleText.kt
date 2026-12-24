package com.calendaralarm.engine

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.calendaralarm.R
import com.calendaralarm.data.db.ScheduledInstanceEntity
import com.calendaralarm.shared.logic.DefaultTitle
import com.calendaralarm.shared.model.AlarmInstance
import com.calendaralarm.shared.model.AlarmKind

/** 画面と通知に出す題。題が空なら、種類の既定の題を端末の言語で返す (#292) */
internal fun alarmTitle(res: Resources, title: String?, kind: AlarmKind): String =
    when (DefaultTitle.of(title, kind)) {
        null -> title.orEmpty()
        DefaultTitle.UNTITLED_EVENT -> res.getString(R.string.agenda_untitled)
        DefaultTitle.ALARM -> res.getString(R.string.alarm_title_default)
        DefaultTitle.TIMER -> res.getString(R.string.alarm_title_timer)
    }

internal fun alarmTitle(res: Resources, instance: AlarmInstance): String =
    alarmTitle(res, instance.title, instance.kind)

internal fun alarmTitle(res: Resources, row: ScheduledInstanceEntity): String =
    alarmTitle(res, row.title, runCatching { AlarmKind.valueOf(row.kind) }.getOrDefault(AlarmKind.STANDALONE))

@Composable
internal fun alarmTitle(title: String?, kind: AlarmKind): String =
    alarmTitle(LocalContext.current.resources, title, kind)

@Composable
internal fun alarmTitle(instance: AlarmInstance): String =
    alarmTitle(LocalContext.current.resources, instance)

@Composable
internal fun alarmTitle(row: ScheduledInstanceEntity): String =
    alarmTitle(LocalContext.current.resources, row)
