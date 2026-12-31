package jp.calendaralarm.app.engine

import jp.calendaralarm.app.shared.logic.StopConfirmRule
import jp.calendaralarm.app.shared.model.AlarmKind
import jp.calendaralarm.app.shared.model.EventAction

/**
 * 予定のアラームを止めた後の確認と鳴り直し (#483) の判断。Android の型を使わない純粋な Kotlin。
 *
 * 毎朝同じ音・同じ画面で鳴ると、慣れて意識しないまま止めてしまうことがある。
 * 予定の開始が近い鳴動を止めたら、予定名と開始までの残りを出し、確認されるまで
 * [RERING_MINUTES] 分後にもう一度鳴らす。鳴り直しは1つの鳴動につき [MAX_RERINGS] 回まで。
 * 数と窓は iOS と同じ shared の [StopConfirmRule] を読む
 */
internal object StopConfirmPolicy {
    /** 確認されない時に鳴り直すまでの分数 */
    const val RERING_MINUTES = StopConfirmRule.RERING_MINUTES

    /** 1つの鳴動 (スヌーズの子を含む鎖) で鳴り直す回数の上限 */
    const val MAX_RERINGS = StopConfirmRule.MAX_RERINGS

    /** 開始の何分前より近い鳴動だけ確認する。30分前などの早い知らせでは鳴り直さない */
    const val WINDOW_BEFORE_START_MIN = StopConfirmRule.WINDOW_BEFORE_START_MIN

    /** 開始から何分たつまで確認する。とうに始まった予定では鳴り直さない */
    const val WINDOW_AFTER_START_MIN = StopConfirmRule.WINDOW_AFTER_START_MIN

    /** スヌーズの子 (`id:snz1` など) を外した、鳴動の鎖の元の id */
    fun rootOf(id: String): String = StopConfirmRule.rootOf(id)

    /**
     * 止めた鳴動に確認と鳴り直しを付けるか。
     * 予定 (EVENT) の鳴動 (ALARM) で、開始時刻が分かり、元の鳴動が開始の [WINDOW_BEFORE_START_MIN] 分前より近く、
     * 止めた時刻も開始の前後の窓に入る時だけ。
     * 元の何分前 ([minutesBefore]) はスヌーズの子にも引き継がれるので、20分前の知らせをスヌーズして
     * 開始の14分前に止めても付けない
     * 単発・繰り返しの目覚ましアラーム、通知だけの予定、タイマー、通知アラームは今のまま
     */
    fun shouldArm(
        enabled: Boolean,
        muteAll: Boolean,
        kind: AlarmKind,
        delivery: EventAction,
        eventStartMillis: Long?,
        nowMillis: Long,
        reringsSoFar: Int,
        minutesBefore: Int = 0,
    ): Boolean {
        val start = eventStartMillis ?: return false
        return StopConfirmRule.shouldArm(
            enabled = enabled,
            muteAll = muteAll,
            isEventAlarm = kind == AlarmKind.EVENT && delivery == EventAction.ALARM,
            minutesBefore = minutesBefore,
            eventStartMillis = start,
            nowMillis = nowMillis,
            reringsSoFar = reringsSoFar,
        )
    }

    /** 鳴り直しの時刻 */
    fun reringAt(nowMillis: Long): Long = StopConfirmRule.reringAt(nowMillis)

    /**
     * 開始までの残りの分数 (切り上げ)。0 以下はもう始まっている。
     * 9:55:20 に 10:00 の予定なら 5 を返す
     */
    fun minutesUntilStart(eventStartMillis: Long, nowMillis: Long): Int =
        StopConfirmRule.minutesUntilStart(eventStartMillis, nowMillis)
}

/** 確認を待っている鳴動の知らせ。通知と確認画面に出す材料 */
data class StopConfirmNotice(
    /** 鳴動の鎖の元の id ([StopConfirmPolicy.rootOf]) */
    val rootId: String,
    val title: String,
    val eventStartMillis: Long,
    /** 確認しない時に鳴り直す時刻 */
    val reringAtMillis: Long,
    /** これまでに予約した鳴り直しの回数 (今回の分を含む) */
    val rerings: Int,
)
