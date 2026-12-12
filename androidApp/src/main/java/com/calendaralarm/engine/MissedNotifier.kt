package com.calendaralarm.engine

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.calendaralarm.R

/**
 * 「鳴らせなかった」ことをユーザーへ伝えるフォールバック通知。
 * BOOT_COMPLETED 経路など、OS が鳴動 FGS (mediaPlayback) の起動を
 * 拒否した時に、クラッシュせず静かに MISS へ逃がすための出口。
 */
object MissedNotifier {

    private const val CHANNEL_ID = "missed_v1"
    private const val NOTIFICATION_ID = 2

    // 鳴動ごとの見逃し通知の ID の土台。鳴動サービスの 1・件数まとめの 2 と重ならんよう
    // 高い領域へ寄せる。instanceId のハッシュを足すので、同じ鳴動は同じ ID（上書きで
    // 最新化）になり、別の鳴動は別の ID（並んで残る）になる。#435
    private const val MISSED_ID_BASE = 100_000

    // floorMod で負のハッシュを正の範囲へ写す。衝突した時だけ従来どおり上書きになるが、
    // 同時に残る見逃しはせいぜい数件なので実害はほぼ無い。
    internal fun notificationIdFor(instanceId: String): Int =
        MISSED_ID_BASE + Math.floorMod(instanceId.hashCode(), 1_000_000)

    fun post(context: Context, alarmTitle: String?, instanceId: String) {
        val mgr = context.getSystemService(NotificationManager::class.java) ?: return
        mgr.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.missed_channel), NotificationManager.IMPORTANCE_HIGH),
        )
        val openApp = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.let { PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE) }
        val text = if (alarmTitle.isNullOrBlank()) {
            context.getString(R.string.missed_service_failed)
        } else {
            context.getString(R.string.missed_one, alarmTitle)
        }
        mgr.notify(
            notificationIdFor(instanceId),
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_alarm)
                .setContentTitle(context.getString(R.string.missed_channel))
                .setContentText(text)
                .setAutoCancel(true)
                .apply { openApp?.let(::setContentIntent) }
                .build(),
        )
    }

    /** 端末停止等で時刻を過ぎたまま MISSED 化した件数を伝える通知。こちらは固定 ID のままで
        正しい: 起動時の件数まとめは最新の1件へ書き換わってほしい通知なので。 */
    fun postMissed(context: Context, count: Int) {
        if (count <= 0) return
        val mgr = context.getSystemService(NotificationManager::class.java) ?: return
        mgr.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.missed_channel), NotificationManager.IMPORTANCE_HIGH),
        )
        val openApp = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.let { PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE) }
        mgr.notify(
            NOTIFICATION_ID,
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_alarm)
                .setContentTitle(context.getString(R.string.missed_channel))
                .setContentText(context.resources.getQuantityString(R.plurals.missed_count, count, count))
                .setAutoCancel(true)
                .apply { openApp?.let(::setContentIntent) }
                .build(),
        )
    }
}
