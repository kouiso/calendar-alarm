package jp.calendaralarm.app.engine

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import jp.calendaralarm.app.R
import jp.calendaralarm.app.data.db.ScheduledInstanceEntity
import jp.calendaralarm.app.shared.logic.DefaultTitle
import jp.calendaralarm.app.shared.model.AlarmInstance
import jp.calendaralarm.app.shared.model.AlarmKind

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
    alarmTitle(LocalResources.current, title, kind)

@Composable
internal fun alarmTitle(instance: AlarmInstance): String =
    alarmTitle(LocalResources.current, instance)

@Composable
internal fun alarmTitle(row: ScheduledInstanceEntity): String =
    alarmTitle(LocalResources.current, row)
