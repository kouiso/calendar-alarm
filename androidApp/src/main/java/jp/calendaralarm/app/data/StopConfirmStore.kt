package jp.calendaralarm.app.data

import android.content.Context

/**
 * 止めた後の確認を待っている鳴動 (#483)。鳴動の鎖の元の id ごとに、鳴り直しの回数と
 * 予約した鳴り直しの子の id を覚える。プロセスが死んでも確認で子を取り消せるよう端末に保存する。
 * 予定の題も持つが、端末の中だけで使う (確認画面と通知に出すため)
 */
class StopConfirmStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val lock = Any()

    data class Entry(
        val rerings: Int,
        val childId: String,
        val eventStartMillis: Long,
        val reringAtMillis: Long,
        val title: String,
    )

    fun get(rootId: String): Entry? = synchronized(lock) {
        prefs.getString(KEY_PREFIX + rootId, null)?.let(::decode)
    }

    fun put(rootId: String, entry: Entry) = synchronized(lock) {
        prefs.edit().putString(KEY_PREFIX + rootId, encode(entry)).commit()
    }

    /** 覚えている全部 (鎖の元の id → 行)。設定を切った時にまとめて取り消すため */
    fun all(): Map<String, Entry> = synchronized(lock) {
        prefs.all.mapNotNull { (k, v) ->
            if (!k.startsWith(KEY_PREFIX) || v !is String) return@mapNotNull null
            decode(v)?.let { k.removePrefix(KEY_PREFIX) to it }
        }.toMap()
    }

    fun remove(rootId: String) = synchronized(lock) {
        prefs.edit().remove(KEY_PREFIX + rootId).commit()
    }

    internal companion object {
        const val PREFS = "stop_confirm"
        const val KEY_PREFIX = "c:"
        // 題に入らない区切り (U+001F)。題は最後に置くので、題に区切りが入っても壊れない
        private const val SEP = "\u001F"

        fun encode(e: Entry): String =
            listOf(e.rerings, e.childId, e.eventStartMillis, e.reringAtMillis, e.title).joinToString(SEP)

        fun decode(s: String): Entry? {
            val parts = s.split(SEP, limit = 5)
            if (parts.size < 5) return null
            return Entry(
                rerings = parts[0].toIntOrNull() ?: return null,
                childId = parts[1],
                eventStartMillis = parts[2].toLongOrNull() ?: return null,
                reringAtMillis = parts[3].toLongOrNull() ?: return null,
                title = parts[4],
            )
        }
    }
}
