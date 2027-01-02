package jp.calendaralarm.app.engine

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import jp.calendaralarm.app.R
import jp.calendaralarm.app.shared.model.AlarmInstance
import jp.calendaralarm.app.ui.reminderOffsetAmount

/**
 * NOTIFY 配信: 全画面鳴動ではなく通常のヘッズアップ通知を出す
 * (元アプリの「通知のみ」アクション)。鳴動画面は開かず、
 * タップでアプリを開き、消去で DISMISS を記録する。
 */
object EventNotifier {

    private const val CHANNEL_ID = "event_notify_v1"
    const val ACTION_DISMISS = "jp.calendaralarm.app.action.NOTIFY_DISMISS"

    fun post(context: Context, instance: AlarmInstance) {
        val mgr = context.getSystemService(NotificationManager::class.java)
        mgr.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.event_channel), NotificationManager.IMPORTANCE_HIGH).apply {
                description = context.getString(R.string.event_channel_desc)
            },
        )
        val open = PendingIntent.getActivity(
            context, instance.id.hashCode(),
            Intent(context, jp.calendaralarm.app.MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val dismiss = PendingIntent.getBroadcast(
            context, instance.id.hashCode(),
            Intent(context, AlarmReceiver::class.java).apply {
                action = ACTION_DISMISS
                data = android.net.Uri.parse("alarm://instance/${instance.id}")
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        mgr.notify(
            instance.id.hashCode(),
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_alarm)
                .setContentTitle(alarmTitle(context.resources, instance))
                .setContentText(
                    when {
                        instance.minutesBefore <= 0 -> context.getString(R.string.event_starts_now)
                        instance.minutesBefore < 60 -> context.resources.getQuantityString(
                            R.plurals.event_minutes_before,
                            instance.minutesBefore,
                            instance.minutesBefore,
                        )
                        // 詳細の選択肢は「1時間前」なので、60分以上を分のまま言うと別の設定に見える (#224)
                        else -> context.getString(
                            R.string.event_in_offset,
                            reminderOffsetAmount(context.resources, instance.minutesBefore),
                        )
                    },
                )
                .setCategory(NotificationCompat.CATEGORY_EVENT)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(open)
                .setDeleteIntent(dismiss)
                .build(),
        )
    }

    fun cancel(context: Context, instanceId: String) {
        context.getSystemService(NotificationManager::class.java).cancel(instanceId.hashCode())
    }
}
