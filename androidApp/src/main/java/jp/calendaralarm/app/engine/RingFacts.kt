package jp.calendaralarm.app.engine

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import jp.calendaralarm.app.data.SettingsRepository
import jp.calendaralarm.app.shared.logic.RingRecord

/**
 * 鳴動の終わりの記録 (#481) のために、鳴り始めと止めた時の端末の状態を読む。
 * どれも記録のためだけの読み取りで、読めなくても鳴動・停止を止めない (例外は外へ出さない)。
 */
internal object RingFacts {

    /** 鳴り始めに覚えておく分。[startedAt] は経過時間 (SystemClock.elapsedRealtime) で、時刻の変更に左右されない */
    data class Started(val startedAt: Long, val start: RingRecord.Start)

    /** 鳴り始めの状態を読む。読み取りが丸ごと失敗したら null (記録を書かないだけ) */
    fun probeStart(context: Context, settings: SettingsRepository.Settings): Started? = runCatching {
        val audio = context.getSystemService(AudioManager::class.java)
        val nm = context.getSystemService(NotificationManager::class.java)
        val fullScreen = when {
            !settings.forceFullScreen -> "off"
            Build.VERSION.SDK_INT >= 34 && runCatching { nm?.canUseFullScreenIntent() }.getOrNull() == false -> "denied"
            else -> "ok"
        }
        Started(
            startedAt = SystemClock.elapsedRealtime(),
            start = RingRecord.Start(
                lockedStart = isLocked(context),
                screenOnStart = runCatching { context.getSystemService(PowerManager::class.java)?.isInteractive }
                    .getOrNull() == true,
                alarmVolume = runCatching { audio?.getStreamVolume(AudioManager.STREAM_ALARM) }.getOrNull(),
                alarmVolumeMax = runCatching { audio?.getStreamMaxVolume(AudioManager.STREAM_ALARM) }.getOrNull(),
                appVolumePercent = settings.alarmVolumePercent,
                ringer = ringerName(runCatching { audio?.ringerMode }.getOrNull()),
                dnd = dndName(readInterruptionFilter(context)),
                vibrate = settings.vibrateWhileRinging,
                fullScreen = fullScreen,
            ),
        )
    }.getOrNull()

    /** 端末がロック中か。読めなければ false */
    fun isLocked(context: Context): Boolean =
        runCatching { context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked }.getOrNull() == true

    /** 鳴り始めから今までの秒数 (切り捨て) */
    fun secondsSince(started: Started): Long =
        ((SystemClock.elapsedRealtime() - started.startedAt) / 1000L).coerceAtLeast(0L)

    /** `RING_END` の detail を組む。組めなければ null */
    fun endDetail(id: String, how: RingRecord.How, started: Started, lockedEnd: Boolean): String? = runCatching {
        RingRecord.detail(id, how, secondsSince(started), started.start, lockedEnd)
    }.getOrNull()

    fun ringerName(mode: Int?): String = when (mode) {
        AudioManager.RINGER_MODE_NORMAL -> "normal"
        AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
        AudioManager.RINGER_MODE_SILENT -> "silent"
        else -> "unknown"
    }

    fun dndName(filter: Int?): String = when (filter) {
        NotificationManager.INTERRUPTION_FILTER_ALL -> "all"
        NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "priority"
        NotificationManager.INTERRUPTION_FILTER_NONE -> "none"
        NotificationManager.INTERRUPTION_FILTER_ALARMS -> "alarms"
        else -> "unknown"
    }
}
