package jp.calendaralarm.app.shared.logic

/**
 * 予定のアラームを止めた後の確認と鳴り直し (#483) の数と窓。
 * Android と iOS で鳴り直すまでの分数・回数・窓がずれないよう、両方のエンジンがここを読む。
 * iOS (Swift) からも呼ぶので、引数は Kotlin の基本の型だけにする (種別の判定は呼び出し側で済ませて渡す)
 */
object StopConfirmRule {
    /** 確認されない時に鳴り直すまでの分数 */
    const val RERING_MINUTES: Int = 2

    /** 1つの鳴動 (スヌーズの子を含む鎖) で鳴り直す回数の上限 */
    const val MAX_RERINGS: Int = 3

    /** 開始の何分前より近い鳴動だけ確認する。30分前などの早い知らせでは鳴り直さない */
    const val WINDOW_BEFORE_START_MIN: Int = 15

    /** 開始から何分たつまで確認する。とうに始まった予定では鳴り直さない */
    const val WINDOW_AFTER_START_MIN: Int = 10

    private const val MINUTE_MS = 60_000L

    /** スヌーズの子 (`id:snz1` など) を外した、鳴動の鎖の元の id */
    fun rootOf(id: String): String = id.substringBefore(":snz")

    /**
     * 止めた鳴動に確認と鳴り直しを付けるか。
     * [isEventAlarm] は予定 (EVENT) の鳴動 (ALARM) か。開始時刻が分からない鳴動は呼び出し側で外す。
     * 元の鳴動が開始の [WINDOW_BEFORE_START_MIN] 分前より近く、止めた時刻も開始の前後の窓に入る時だけ。
     * 元の何分前 ([minutesBefore]) はスヌーズの子にも引き継がれるので、20分前の知らせをスヌーズして
     * 開始の14分前に止めても付けない
     */
    fun shouldArm(
        enabled: Boolean,
        muteAll: Boolean,
        isEventAlarm: Boolean,
        minutesBefore: Int,
        eventStartMillis: Long,
        nowMillis: Long,
        reringsSoFar: Int,
    ): Boolean {
        if (!enabled || muteAll || !isEventAlarm) return false
        if (minutesBefore > WINDOW_BEFORE_START_MIN) return false
        if (reringsSoFar >= MAX_RERINGS) return false
        val untilStart = eventStartMillis - nowMillis
        return untilStart <= WINDOW_BEFORE_START_MIN * MINUTE_MS &&
            untilStart > -WINDOW_AFTER_START_MIN * MINUTE_MS
    }

    /** 鳴り直しの時刻 */
    fun reringAt(nowMillis: Long): Long = nowMillis + RERING_MINUTES * MINUTE_MS

    /**
     * 開始までの残りの分数 (切り上げ)。0 以下はもう始まっている。
     * 9:55:20 に 10:00 の予定なら 5 を返す
     */
    fun minutesUntilStart(eventStartMillis: Long, nowMillis: Long): Int {
        val diff = eventStartMillis - nowMillis
        if (diff <= 0) return 0
        return ((diff + MINUTE_MS - 1) / MINUTE_MS).toInt()
    }
}
