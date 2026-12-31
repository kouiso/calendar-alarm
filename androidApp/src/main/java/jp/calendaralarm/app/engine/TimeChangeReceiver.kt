package jp.calendaralarm.app.engine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import jp.calendaralarm.app.data.sync.SyncWorker

/**
 * 時刻・タイムゾーン・日付の変更で再展開。
 * 単発アラームのローカル時刻は TZ 変更で絶対時刻が変わるため、
 * 展開し直して差分適用しないと古い時刻で鳴ってしまう。
 * 実処理は WorkManager へ委譲 (Receiver の実行時間制限を回避)。
 */
class TimeChangeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) = handle(context, intent.action)

    companion object {
        /** 時刻に関わる知らせの時だけ再同期を積む。対象外の知らせでは何もしない */
        internal fun handle(
            context: Context,
            action: String?,
            enqueueSync: (Context, String) -> Unit = SyncWorker::enqueueNow,
        ) {
            if (action !in setOf(
                    Intent.ACTION_TIME_CHANGED,
                    Intent.ACTION_TIMEZONE_CHANGED,
                    Intent.ACTION_DATE_CHANGED,
                )
            ) return
            enqueueSync(context, "time:$action")
        }
    }
}
