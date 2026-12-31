package jp.calendaralarm.app.engine

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import jp.calendaralarm.app.R
import jp.calendaralarm.app.shared.logic.DefaultTitle

/**
 * 止めた後の確認の通知 (#483)。予定名と開始までの残りを出し、「確認した」で鳴り直しを取り消す。
 * ロック中は全画面の確認画面 ([StopConfirmActivity]) を開く。音とバイブは出さない (鳴り直しが鳴らす)
 */
object StopConfirmNotifier {

    private const val CHANNEL_ID = "stop_confirm_v1"

    // 鳴動サービスの 1・見逃しのまとめ 2・見逃しの 100_000〜1_099_999 と重ならない領域。鎖の元の id ごとに 1 つ
    private const val ID_BASE = 2_000_000

    // 通知は (タグ, ID) で区別される。タグを付けて、タグの無い他の通知 (EventNotifier の上限の無い ID など) と重ならないようにする
    private const val TAG = "stop_confirm"

    const val ACTION_CONFIRM = "jp.calendaralarm.app.action.STOP_CONFIRM"
    const val EXTRA_ROOT_ID = "stop_confirm_root_id"

    internal fun notificationIdFor(rootId: String): Int =
        ID_BASE + Math.floorMod(rootId.hashCode(), 1_000_000)

    /** 開始までの残りの一文。始まっていれば「もう始まっています」 */
    fun remainingText(context: Context, notice: StopConfirmNotice, nowMillis: Long): String {
        val left = StopConfirmPolicy.minutesUntilStart(notice.eventStartMillis, nowMillis)
        return if (left <= 0) {
            context.getString(R.string.stop_confirm_started)
        } else {
            context.resources.getQuantityString(R.plurals.stop_confirm_minutes_left, left, left)
        }
    }

    fun reringHint(context: Context): String =
        context.resources.getQuantityString(
            R.plurals.stop_confirm_rering_hint,
            StopConfirmPolicy.RERING_MINUTES,
            StopConfirmPolicy.RERING_MINUTES,
        )

    /** 「確認した」の放送。鳴動の放送と同じ受け口 ([AlarmReceiver]) で受ける */
    fun confirmIntent(context: Context, rootId: String): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            notificationIdFor(rootId),
            Intent(context, AlarmReceiver::class.java).apply {
                action = ACTION_CONFIRM
                putExtra(EXTRA_ROOT_ID, rootId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    fun post(context: Context, notice: StopConfirmNotice, nowMillis: Long = System.currentTimeMillis()) {
        val mgr = context.getSystemService(NotificationManager::class.java) ?: return
        mgr.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.stop_confirm_channel),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                setSound(null, null)
                enableVibration(false)
            },
        )
        val screen = PendingIntent.getActivity(
            context,
            notificationIdFor(notice.rootId),
            StopConfirmActivity.intent(context, notice.rootId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val title = alarmTitle(context.resources, notice.title, DefaultTitle.kindOfInstanceId(notice.rootId))
        val text = remainingText(context, notice, nowMillis) + "\n" + reringHint(context)
        mgr.notify(
            TAG,
            notificationIdFor(notice.rootId),
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_alarm)
                .setContentTitle(title)
                .setContentText(remainingText(context, notice, nowMillis))
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setOnlyAlertOnce(true)
                .setAutoCancel(false)
                // ロック中は確認画面を全画面で開く。解除中は上に出る通知になる。
                // 全画面の許可が無い時は付けない (上に出る通知の「確認した」と、押すと開く画面は残る)
                .apply { if (canUseFullScreen(mgr)) setFullScreenIntent(screen, true) }
                .setContentIntent(screen)
                .addAction(0, context.getString(R.string.stop_confirm_button), confirmIntent(context, notice.rootId))
                // 鳴り直しの時刻を過ぎたら、鳴り直しの鳴動に任せて消える
                .setTimeoutAfter((notice.reringAtMillis - nowMillis).coerceAtLeast(1_000L))
                .build(),
        )
    }

    private fun canUseFullScreen(mgr: NotificationManager): Boolean =
        android.os.Build.VERSION.SDK_INT < 34 || mgr.canUseFullScreenIntent()

    fun cancel(context: Context, rootId: String) {
        context.getSystemService(NotificationManager::class.java)?.cancel(TAG, notificationIdFor(rootId))
        StopConfirmActivity.closeFor(rootId)
    }
}
