package jp.calendaralarm.app.data

import android.content.Context

/**
 * 同時刻の後発に押し出され、鳴らし直しを待つ鳴動の id (#84)。
 * DB の状態だけでは「通知だけの予定が通知権限なしで鳴動に回った」場合を見分けられないので、別に覚える。
 * プロセスが死んでも鳴らし直せるよう端末保護領域に保存する (#266)。読み書きは鳴動の経路から呼ぶので同期で確定させる
 */
class WaitingRingStore(context: Context) {
    private val prefs = DeviceStorage.deviceContext(context).getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val lock = Any()

    fun add(id: String) = synchronized(lock) {
        prefs.edit().putStringSet(KEY, all() + id).commit()
    }

    fun remove(id: String) = synchronized(lock) {
        val now = all()
        if (id in now) prefs.edit().putStringSet(KEY, now - id).commit()
    }

    // getStringSet が返す集合は書き換えてはいけないので写しを返す
    fun all(): Set<String> = synchronized(lock) { prefs.getStringSet(KEY, emptySet()).orEmpty().toSet() }

    internal companion object {
        private const val PREFS = "waiting_rings"
        private const val KEY = "ids"

        /** 通常の領域に残った id を、端末保護領域の id に足して移す (#266)。書けなかった時は元を残す */
        fun mergeInto(device: Context, from: Context) {
            val old = from.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY, emptySet()).orEmpty()
            if (old.isEmpty()) return
            val prefs = device.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val merged = prefs.getStringSet(KEY, emptySet()).orEmpty() + old
            if (prefs.edit().putStringSet(KEY, merged).commit()) from.deleteSharedPreferences(PREFS)
        }
    }
}
