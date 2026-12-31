package jp.calendaralarm.app.engine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import jp.calendaralarm.app.CalendarAlarmApp
import jp.calendaralarm.app.CrashReporter
import jp.calendaralarm.app.RestoreMarker
import jp.calendaralarm.app.data.sync.SyncWorker
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 再起動・パッケージ更新後の復元。
 * AlarmManager の予約は再起動で消えるため、DB に残る PENDING をここで張り直す (#356)。
 * WorkManager だけに任せると、ジョブの実行枠を使い切っていた時に予約が戻るのが遅れて鳴らない。
 * カレンダーとの突き合わせは時間がかかりうるので、WorkManager の単発ジョブに残す。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val job = handle(context, intent.action ?: return) ?: return
        val pending = goAsync()
        job.invokeOnCompletion { pending.finish() }
    }

    companion object {
        private const val TAG = "BootReceiver"

        // WHY: 放送の枠 (約10秒) を超えると ANR になる。残りは再同期が拾う
        private const val REARM_TIMEOUT_MS = 8_000L

        /** 受けた知らせを処理する。裏で続く仕事の Job を返す (試験が待てるように)。対象外の知らせは null */
        internal fun handle(
            context: Context,
            action: String,
            restoreGate: Deferred<Unit> = (context.applicationContext as CalendarAlarmApp).container.restoreGate,
            enqueueSync: (Context, String) -> Unit = SyncWorker::enqueueNow,
        ): Job? {
            if (action !in setOf(
                    Intent.ACTION_BOOT_COMPLETED,
                    Intent.ACTION_MY_PACKAGE_REPLACED,
                    "android.intent.action.QUICKBOOT_POWERON",
                )
            ) return null
            val app = context.applicationContext as CalendarAlarmApp
            // WHY: ロック中に起きたプロセスでは、起動の処理が復元の門を開けるまで下の張り直しが待つ
            app.startUnlockedWork()
            val container = app.container
            val reason = "boot:$action"
            return container.appScope.launch {
                runCatching {
                    withTimeoutOrNull(REARM_TIMEOUT_MS) {
                        restoreGate.await()
                        // WHY: 印が残るのは復元の後始末に失敗した時。残った行は前の端末の予約なので鳴らさない
                        if (!RestoreMarker.isPending(context)) container.repository.rearmPending(reason)
                    } ?: Log.w(TAG, "予約の張り直しか見逃しの後始末が時間内に終わらなかった")
                }.onFailure { CrashReporter.record("BootReceiver.rearm", it) }
                // WHY: 先に頼むと再同期が張り直しを追い越し、emulator の試験が張り直しの働きを見分けられない
                runCatching { enqueueSync(context, reason) }
                    .onFailure { CrashReporter.record("BootReceiver.enqueueSync", it) }
            }
        }
    }
}
