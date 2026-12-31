package jp.calendaralarm.app.shared.logic

/**
 * 鳴動1回ごとの終わりの記録 (#481)。鳴った後に「鳴らなかった」のか「鳴ったのに気づかれず止められた」のかを、
 * 人や AI が記録だけで分けられるようにする。鳴動が終わった時に `RING_END` の1行を `key=value` の並びで書く。
 * 書式と「気づいたか」の判定をここ (OS に依らない純粋な関数) に置き、Android の鳴動サービスと画面がこれを使う。
 * detail に予定の題は書かない (診断の共有で題を伏せる表 DiagnosticReport.TITLE_IN_DETAIL に足さなくてよい形にする)。
 */
object RingRecord {
    const val ACTION = "RING_END"

    /** これ以下の秒数で、ロック中のまま止めた鳴動は「気づいていないかも」とみなす */
    const val QUICK_STOP_SEC = 3L

    /** 鳴動の止まり方。key は記録に書く値 */
    enum class How(val key: String) {
        /** 鳴動画面の停止 (スライド、または大きいボタンの停止) */
        SCREEN("screen"),
        /** 鳴動画面の「通知元を開く」 (開いてから止める) */
        OPEN_SOURCE("open_source"),
        /** 鳴動画面の代わりに重ねて出した停止画面 (オーバーレイ) */
        OVERLAY("overlay"),
        /** 鳴動通知の「停止」ボタン */
        NOTIF_BUTTON("notif_button"),
        /** 鳴動通知を払って消した (削除の Intent) */
        NOTIF_SWIPE("notif_swipe"),
        /** 鳴動画面のスヌーズ */
        SNOOZE_SCREEN("snooze_screen"),
        /** オーバーレイのスヌーズ */
        SNOOZE_OVERLAY("snooze_overlay"),
        /** 放置して鳴動の上限に達し、自動でスヌーズした */
        AUTO_SNOOZE("auto_snooze"),
        /** 放置して鳴動の上限に達し、自動で止まった (見逃し) */
        TIMEOUT("timeout"),
        /** 経路が分からない停止 */
        OTHER("other"),
        ;

        /** 利用者の操作なしに終わった */
        val byItself: Boolean get() = this == AUTO_SNOOZE || this == TIMEOUT

        companion object {
            /** 記録や Intent の値から戻す。知らない値・無い値は [OTHER] */
            fun of(key: String?): How = entries.firstOrNull { it.key == key } ?: OTHER
        }
    }

    /** 鳴動に気づいたらしいか。key は記録に書く値 */
    enum class Noticed(val key: String) {
        YES("yes"),
        LIKELY_NO("likely_no"),
        NO("no"),
        ;

        companion object {
            fun of(key: String?): Noticed? = entries.firstOrNull { it.key == key }
        }
    }

    /**
     * 気づいたかの判定。
     * - [Noticed.NO]: 利用者の操作が無く、上限で自動スヌーズ・自動停止した
     * - [Noticed.LIKELY_NO]: 通知を払って消した、またはロック中のまま [QUICK_STOP_SEC] 秒以内に止めた
     *   (寝ている間などに反射で止めて覚えていない時の形)
     * - [Noticed.YES]: それ以外
     */
    fun noticed(how: How, sec: Long, lockedEnd: Boolean): Noticed = when {
        how.byItself -> Noticed.NO
        how == How.NOTIF_SWIPE -> Noticed.LIKELY_NO
        lockedEnd && sec <= QUICK_STOP_SEC -> Noticed.LIKELY_NO
        else -> Noticed.YES
    }

    /**
     * 鳴り始めの端末の状態。Android の値をそのまま名前にしたもの (読めなかった値は null か "unknown")。
     * @property alarmVolume STREAM_ALARM の音量の段 (null=読めない)
     * @property alarmVolumeMax STREAM_ALARM の最大の段
     * @property appVolumePercent アプリの設定の音量 % (0=端末の音量に従う)
     * @property ringer normal / vibrate / silent / unknown
     * @property dnd おやすみモードの割り込みフィルタの名前 (all / priority / none / alarms / unknown)
     * @property fullScreen ok / denied (全画面の通知を OS が許していない) / off (設定で切っている)
     */
    data class Start(
        val lockedStart: Boolean,
        val screenOnStart: Boolean,
        val alarmVolume: Int?,
        val alarmVolumeMax: Int?,
        val appVolumePercent: Int,
        val ringer: String,
        val dnd: String,
        val vibrate: Boolean,
        val fullScreen: String,
    )

    /** `RING_END` の detail。順番は固定 (人が読み比べやすいように) */
    fun detail(id: String, how: How, sec: Long, start: Start, lockedEnd: Boolean): String {
        val vol = if (start.alarmVolume != null && start.alarmVolumeMax != null) {
            "${start.alarmVolume}/${start.alarmVolumeMax}"
        } else {
            "unknown"
        }
        return listOf(
            "id" to id,
            "how" to how.key,
            "sec" to sec.coerceAtLeast(0).toString(),
            "locked_start" to bit(start.lockedStart),
            "locked_end" to bit(lockedEnd),
            "screen_on_start" to bit(start.screenOnStart),
            "vol" to vol,
            "app_vol" to start.appVolumePercent.toString(),
            "ringer" to start.ringer,
            "dnd" to start.dnd,
            "vibrate" to bit(start.vibrate),
            "fullscreen" to start.fullScreen,
            "noticed" to noticed(how, sec, lockedEnd).key,
        ).joinToString(" ") { (k, v) -> "$k=${v.replace(' ', '_')}" }
    }

    /** 画面に出すのに要る分だけ読み戻した記録 */
    data class Parsed(
        val id: String,
        val how: How,
        val sec: Long,
        val lockedStart: Boolean,
        val lockedEnd: Boolean,
        val noticed: Noticed,
    )

    /** `key=value` の並びを読む。同じ key は後ろが勝つ */
    fun fields(detail: String): Map<String, String> =
        detail.split(' ').mapNotNull { part ->
            val eq = part.indexOf('=')
            if (eq <= 0) null else part.substring(0, eq) to part.substring(eq + 1)
        }.toMap()

    /** `RING_END` の detail を読み戻す。id か秒数が無い (形が違う) なら null */
    fun parse(detail: String): Parsed? {
        val f = fields(detail)
        val id = f["id"] ?: return null
        val sec = f["sec"]?.toLongOrNull() ?: return null
        val how = How.of(f["how"])
        val lockedEnd = f["locked_end"] == "1"
        return Parsed(
            id = id,
            how = how,
            sec = sec,
            lockedStart = f["locked_start"] == "1",
            lockedEnd = lockedEnd,
            // 記録に無ければ書いた時と同じ規則で決め直す
            noticed = Noticed.of(f["noticed"]) ?: noticed(how, sec, lockedEnd),
        )
    }

    private fun bit(b: Boolean) = if (b) "1" else "0"
}

/**
 * 予約の再同期の入口 (#481)。resync に渡る理由の文字から、どの経路で予定の変更を拾ったかを決める。
 * 記録 `RESYNC` の先頭に `via=` として書き、診断の共有の「最後の同期」にも使う
 */
object ResyncRoute {
    /** アプリの起動 (メイン画面に入った時) */
    const val START = "start"
    /** カレンダーの変更の検知 (ContentObserver) */
    const val OBSERVER = "observer"
    /** 12時間ごとの点検 (WorkManager の定期実行) */
    const val WORKER = "worker"
    /** 利用者の手動の同期 */
    const val MANUAL = "manual"
    /** 端末の起動・アプリの更新 */
    const val BOOT = "boot"
    /** 時刻・タイムゾーンの変更 */
    const val TIME = "time"
    /** アプリの中の設定・予定ごとの指定・アラームの変更 */
    const val EDIT = "edit"
    const val OTHER = "other"

    fun of(reason: String): String = when {
        reason == "app start" -> START
        reason == "calendar change" -> OBSERVER
        reason == "workManager" -> WORKER
        reason == "manual" -> MANUAL
        reason.startsWith("boot:") -> BOOT
        reason.startsWith("time:") -> TIME
        reason == "settings" || reason == "calendar pref" || reason.startsWith("event override") ||
            reason.startsWith("alarm:") || reason == "google-link" || reason == "calendar granted" ||
            reason == "event inserted" || reason == "restored from backup" -> EDIT
        else -> OTHER
    }

    /** `RESYNC` の detail から `via=` を読む。無い (古い記録) なら null */
    fun viaOf(detail: String): String? = RingRecord.fields(detail)["via"]
}
