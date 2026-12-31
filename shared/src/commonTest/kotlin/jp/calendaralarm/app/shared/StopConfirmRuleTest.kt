package jp.calendaralarm.app.shared

import jp.calendaralarm.app.shared.logic.StopConfirmRule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 止めた後の確認と鳴り直し (#483) の数と窓。Android と iOS が同じものを読む */
class StopConfirmRuleTest {

    private val minute = 60_000L
    private val start = 1_800_000_000_000L

    private fun arm(
        now: Long,
        isEventAlarm: Boolean = true,
        minutesBefore: Int = 0,
        enabled: Boolean = true,
        muteAll: Boolean = false,
        rerings: Int = 0,
    ) = StopConfirmRule.shouldArm(enabled, muteAll, isEventAlarm, minutesBefore, start, now, rerings)

    @Test
    fun `数と窓は2分後・3回・開始15分前から開始10分後まで`() {
        assertEquals(2, StopConfirmRule.RERING_MINUTES)
        assertEquals(3, StopConfirmRule.MAX_RERINGS)
        assertEquals(15, StopConfirmRule.WINDOW_BEFORE_START_MIN)
        assertEquals(10, StopConfirmRule.WINDOW_AFTER_START_MIN)
    }

    @Test
    fun `開始の15分前から開始の10分後になる前までだけ付ける`() {
        assertTrue(arm(now = start - 15 * minute))
        assertTrue(arm(now = start))
        assertTrue(arm(now = start + 10 * minute - 1))
        assertFalse(arm(now = start - 15 * minute - 1))
        assertFalse(arm(now = start + 10 * minute))
    }

    @Test
    fun `元が15分前より早い知らせ・予定の鳴動でない物には付けない`() {
        assertFalse(arm(now = start - 5 * minute, minutesBefore = 20))
        assertTrue(arm(now = start - 5 * minute, minutesBefore = 15))
        assertFalse(arm(now = start, isEventAlarm = false))
    }

    @Test
    fun `設定がオフ・すべてミュート中・上限に達した時は付けない`() {
        assertFalse(arm(now = start, enabled = false))
        assertFalse(arm(now = start, muteAll = true))
        assertTrue(arm(now = start, rerings = StopConfirmRule.MAX_RERINGS - 1))
        assertFalse(arm(now = start, rerings = StopConfirmRule.MAX_RERINGS))
    }

    @Test
    fun `鎖の元の id・鳴り直しの時刻・開始までの残り`() {
        assertEquals("ev:k:b5", StopConfirmRule.rootOf("ev:k:b5:snz2"))
        assertEquals("ev:k:b5", StopConfirmRule.rootOf("ev:k:b5"))
        assertEquals(start + 2 * minute, StopConfirmRule.reringAt(start))
        assertEquals(5, StopConfirmRule.minutesUntilStart(start, start - 4 * minute - 40_000))
        assertEquals(0, StopConfirmRule.minutesUntilStart(start, start))
    }
}
