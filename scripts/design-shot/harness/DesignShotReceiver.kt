package com.calendaralarm.designshot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.calendaralarm.AppContainer
import com.calendaralarm.CalendarAlarmApp
import com.calendaralarm.data.db.ScheduledInstanceEntity
import com.calendaralarm.engine.AlarmReceiver
import com.calendaralarm.engine.AlarmService
import com.calendaralarm.shared.model.AlarmInstance
import com.calendaralarm.shared.model.AlarmKind
import com.calendaralarm.shared.model.RepeatMode
import com.calendaralarm.shared.model.StandaloneAlarm
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn

/**
 * 画面撮影専用の操作口 (scripts/design-shot/inject.sh が CI 上でだけ debug ソースセットへ差し込む。
 * リポジトリのビルド・配布物には含まれない)。撮る前の状態を、アプリの既存の API で作る。
 */
class DesignShotReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val container = (context.applicationContext as CalendarAlarmApp).container
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                pending.resultData = handle(context, container, intent)
                pending.resultCode = 1
            } catch (e: Exception) {
                pending.resultData = "${e.javaClass.simpleName}: ${e.message}"
                pending.resultCode = 2
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun handle(context: Context, container: AppContainer, intent: Intent): String {
        fun string(key: String) = requireNotNull(intent.getStringExtra(key)) { "extra $key is missing" }
        when (intent.action?.substringAfterLast('.')) {
            "MUTE" -> container.settings.setMuteAll(intent.getBooleanExtra("on", true))
            "CALENDAR_OFF" -> container.repository.setCalendarPref(string("id"), enabled = false, minutesBefore = null)
            "CALENDAR_MINUTES" -> container.repository.setCalendarPref(
                string("id"), enabled = true, minutesBefore = intent.getIntExtra("minutes", 0),
            )
            "SHOW" -> {
                container.settings.setShowWeekNumbers(intent.getBooleanExtra("weeks", false))
                container.settings.setShowNextEvent(intent.getBooleanExtra("next", true))
            }
            // 鳴らさずに「鳴らず」の記録だけを作る (予定の画面の見逃しの帯はこの記録を数える)
            "MISSED" -> container.repository.audit(
                "MISS", "design-shot",
                ring = ScheduledInstanceEntity(
                    id = "design-shot-missed", triggerAtMillis = System.currentTimeMillis() - 3_600_000L,
                    title = string("label"), kind = AlarmKind.STANDALONE.name, eventId = null, standaloneAlarmId = null,
                    snoozeMinutes = 5, soundUri = null, minutesBefore = 0, eventStartMillis = null, snoozeSeq = 0,
                    state = "MISSED",
                ),
            )
            "THEME" -> container.settings.setThemeId(string("id"))
            "WEATHER" -> container.settings.setWeatherLocation(string("location"))
            "SOUND" -> container.settings.setDefaultSoundUri(string("uri"))
            "ALARM" -> container.repository.upsertStandaloneAlarm(
                StandaloneAlarm(
                    hour = intent.getIntExtra("hour", 7),
                    minute = intent.getIntExtra("minute", 0),
                    label = intent.getStringExtra("label") ?: "",
                    enabled = intent.getBooleanExtra("enabled", true),
                    // 月曜 1 から日曜 7 までの数字を続けて書く ("25" は火・金)
                    daysOfWeek = intent.getStringExtra("days").orEmpty().map { DayOfWeek(it.digitToInt()) }.toSet(),
                    exceptions = setOfNotNull(intent.getStringExtra("skip")?.let(LocalDate::parse)),
                    // NOTE: monthlyFrom を渡すと、その日を起点にした「毎月」になる
                    repeatMode = if (intent.hasExtra("monthlyFrom")) RepeatMode.MONTHLY else null,
                    repeatAnchorMillis = intent.getStringExtra("monthlyFrom")
                        ?.let { LocalDate.parse(it).atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds() },
                ),
            )
            "SCHEDULE" -> {
                // タイマーと同じ経路で予約する。startsIn を渡すと開始の時刻を持つ鳴動になる
                val now = System.currentTimeMillis()
                val trigger = now + intent.getIntExtra("seconds", 20) * 1_000L
                val startsIn = intent.getIntExtra("startsIn", 0)
                val instance = AlarmInstance(
                    id = "tm:$now",
                    triggerAtMillis = trigger,
                    title = string("label"),
                    kind = AlarmKind.TIMER,
                    minutesBefore = startsIn,
                    eventStartMillis = if (startsIn > 0) trigger + startsIn * 60_000L else null,
                )
                container.repository.scheduleAdhoc(instance)
                return instance.id
            }
            // 鳴動通知の「停止」と同じ放送
            "DISMISS" -> context.sendBroadcast(
                Intent(context, AlarmReceiver::class.java).apply {
                    action = AlarmService.ACTION_DISMISS
                    intent.getStringExtra("id")?.let { putExtra(AlarmService.EXTRA_INSTANCE_ID, it) }
                },
            )
            else -> error("unknown action ${intent.action}")
        }
        return "ok"
    }
}
