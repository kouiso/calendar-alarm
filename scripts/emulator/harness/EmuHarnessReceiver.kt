package jp.calendaralarm.app.emu

import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import jp.calendaralarm.app.CalendarAlarmApp
import jp.calendaralarm.app.engine.AlarmReceiver
import jp.calendaralarm.app.engine.AlarmService
import jp.calendaralarm.app.shared.logic.AlarmExpander
import jp.calendaralarm.app.shared.model.NotificationRuleSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.time.Duration.Companion.milliseconds

/**
 * エミュレータ E2E 専用の操作口 (scripts/emulator/inject_harness.sh が CI 上でだけ
 * debug ソースセットへ差し込む。リポジトリのビルド・FAD 配布物には含まれない)。
 *
 * - SCHEDULE: タイマーと同じ経路 (scheduleAdhoc → AlarmManager.setAlarmClock) で
 *   N 秒後の鳴動を予約し、インスタンス id を放送の結果データで返す
 * - DISMISS: 鳴動通知/オーバーレイの「停止」と同じ放送 (AlarmReceiver 宛) を送る
 * - SNOOZE: 鳴動画面の「スヌーズ」と同じく AlarmService へ直接送る (AlarmReceiver は SNOOZE を受けない)
 * - RULE: 通知アラームを ON にし、本文に "code" を含む通知で鳴るルールを 1 つ保存する (#384)
 * - EVENT_ADD: 端末だけのカレンダーに、N 秒後に始まる予定を 1 件作り、予定の id を返す (#567)
 * - EVENT_DELETE: その予定を消す。アプリへは何も知らせない (カレンダーの変更を自分で拾うかを見る)
 *
 * 既存のアプリ API だけを使うので、修正前のコミットにも同じものを差し込める。
 */
class EmuHarnessReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_SCHEDULE -> {
                val seconds = intent.getIntExtra(EXTRA_SECONDS, 45)
                val label = intent.getStringExtra(EXTRA_LABEL) ?: "EmuStopTest"
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val repo = (context.applicationContext as CalendarAlarmApp).container.repository
                        val inst = AlarmExpander.timerInstance(
                            durationMillis = seconds * 1_000L,
                            // 陰性対照（kotlinx-datetime 0.6 の古い版）にも同じ harness を入れるので、
                            // 版で置き場所の違う Instant の名前を書かず、1970-01-01 からの足し算で今の時刻を作る
                            now = LocalDateTime(1970, 1, 1, 0, 0).toInstant(TimeZone.UTC) +
                                System.currentTimeMillis().milliseconds,
                            label = label,
                        )
                        repo.scheduleAdhoc(inst)
                        pending.resultCode = 1
                        pending.resultData = inst.id
                    } catch (e: Exception) {
                        pending.resultCode = 2
                        pending.resultData = "${e.javaClass.simpleName}: ${e.message}"
                    } finally {
                        pending.finish()
                    }
                }
            }
            ACTION_DISMISS -> {
                context.sendBroadcast(
                    Intent(context, AlarmReceiver::class.java).apply {
                        action = AlarmService.ACTION_DISMISS
                        intent.getStringExtra(EXTRA_ID)?.let {
                            putExtra(AlarmService.EXTRA_INSTANCE_ID, it)
                        }
                    },
                )
                resultCode = 1
            }
            ACTION_SNOOZE -> {
                try {
                    // NOTE: 裏からの startService は、鳴動サービスが前面で動いている間だけ通る。
                    // 鳴っていない時の例外を握ると「送れた」と読み違えるので、結果コードで返す
                    context.startService(
                        Intent(context, AlarmService::class.java).apply {
                            action = AlarmService.ACTION_SNOOZE
                            putExtra(AlarmService.EXTRA_INSTANCE_ID, intent.getStringExtra(EXTRA_ID))
                            putExtra(AlarmService.EXTRA_SNOOZE_MINUTES, intent.getIntExtra(EXTRA_MINUTES, 1))
                        },
                    )
                    resultCode = 1
                } catch (e: Exception) {
                    resultCode = 2
                    resultData = "${e.javaClass.simpleName}: ${e.message}"
                }
            }
            ACTION_RULE -> {
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val settings = (context.applicationContext as CalendarAlarmApp).container.settings
                        settings.setNotificationRules(
                            listOf(NotificationRuleSpec(name = "emu384", anyKeywords = listOf("code"))),
                        )
                        settings.setNotificationAlarmEnabled(true)
                        pending.resultCode = 1
                    } catch (e: Exception) {
                        pending.resultCode = 2
                        pending.resultData = "${e.javaClass.simpleName}: ${e.message}"
                    } finally {
                        pending.finish()
                    }
                }
            }
            ACTION_EVENT_ADD -> {
                val seconds = intent.getIntExtra(EXTRA_SECONDS, 90)
                val label = intent.getStringExtra(EXTRA_LABEL) ?: "EmuEvent"
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        pending.resultData = addEvent(context, label, seconds).toString()
                        // 見たいのは消した時の動き。作った時の予約は、変更の知らせを待たずに済ませる
                        (context.applicationContext as CalendarAlarmApp).container.repository.resync("emu event")
                        pending.resultCode = 1
                    } catch (e: Exception) {
                        pending.resultCode = 2
                        pending.resultData = "${e.javaClass.simpleName}: ${e.message}"
                    } finally {
                        pending.finish()
                    }
                }
            }
            ACTION_EVENT_DELETE -> {
                val eventId = intent.getStringExtra(EXTRA_ID)?.toLongOrNull()
                val rows = if (eventId == null) 0 else context.contentResolver.delete(
                    ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId), null, null,
                )
                resultCode = if (rows == 1) 1 else 2
                resultData = "deleted=$rows"
            }
        }
    }

    private fun addEvent(context: Context, label: String, seconds: Int): Long {
        val resolver = context.contentResolver
        // 端末だけのカレンダーは、同期の担当を名乗った書き込みでしか作れない
        val calendars = CalendarContract.Calendars.CONTENT_URI.buildUpon()
            .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
            .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, CALENDAR_ACCOUNT)
            .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            .build()
        val calendar: Uri = checkNotNull(
            resolver.insert(
                calendars,
                ContentValues().apply {
                    put(CalendarContract.Calendars.ACCOUNT_NAME, CALENDAR_ACCOUNT)
                    put(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
                    put(CalendarContract.Calendars.NAME, CALENDAR_ACCOUNT)
                    put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, CALENDAR_ACCOUNT)
                    put(CalendarContract.Calendars.CALENDAR_COLOR, 0)
                    put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.CAL_ACCESS_OWNER)
                    put(CalendarContract.Calendars.OWNER_ACCOUNT, CALENDAR_ACCOUNT)
                    put(CalendarContract.Calendars.VISIBLE, 1)
                    put(CalendarContract.Calendars.SYNC_EVENTS, 1)
                },
            ),
        ) { "calendar insert returned null" }
        val start = (System.currentTimeMillis() / 1_000L + seconds) * 1_000L
        val event = checkNotNull(
            resolver.insert(
                CalendarContract.Events.CONTENT_URI,
                ContentValues().apply {
                    put(CalendarContract.Events.CALENDAR_ID, ContentUris.parseId(calendar))
                    put(CalendarContract.Events.TITLE, label)
                    put(CalendarContract.Events.DTSTART, start)
                    put(CalendarContract.Events.DTEND, start + 30 * 60_000L)
                    put(CalendarContract.Events.EVENT_TIMEZONE, "UTC")
                },
            ),
        ) { "event insert returned null" }
        return ContentUris.parseId(event)
    }

    companion object {
        const val ACTION_SCHEDULE = "jp.calendaralarm.app.emu.SCHEDULE"
        const val ACTION_DISMISS = "jp.calendaralarm.app.emu.DISMISS"
        const val ACTION_SNOOZE = "jp.calendaralarm.app.emu.SNOOZE"
        const val ACTION_RULE = "jp.calendaralarm.app.emu.RULE"
        const val ACTION_EVENT_ADD = "jp.calendaralarm.app.emu.EVENT_ADD"
        const val ACTION_EVENT_DELETE = "jp.calendaralarm.app.emu.EVENT_DELETE"
        const val CALENDAR_ACCOUNT = "emu567"
        const val EXTRA_SECONDS = "seconds"
        const val EXTRA_LABEL = "label"
        const val EXTRA_ID = "id"
        const val EXTRA_MINUTES = "minutes"
    }
}
