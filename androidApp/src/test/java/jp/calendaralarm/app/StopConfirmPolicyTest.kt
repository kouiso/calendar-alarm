package jp.calendaralarm.app

import jp.calendaralarm.app.data.StopConfirmStore
import jp.calendaralarm.app.engine.StopConfirmPolicy
import jp.calendaralarm.app.shared.model.AlarmKind
import jp.calendaralarm.app.shared.model.EventAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 止めた後の確認と鳴り直し (#483) の判断を、端末の型を使わずに確かめる */
class StopConfirmPolicyTest {

    private val minute = 60_000L
    private val start = 1_800_000_000_000L

    private fun arm(
        now: Long,
        kind: AlarmKind = AlarmKind.EVENT,
        delivery: EventAction = EventAction.ALARM,
        eventStart: Long? = start,
        enabled: Boolean = true,
        muteAll: Boolean = false,
        rerings: Int = 0,
    ) = StopConfirmPolicy.shouldArm(enabled, muteAll, kind, delivery, eventStart, now, rerings)

    @Test
    fun `開始5分前と開始時の予定のアラームは確認を付ける`() {
        assertTrue(arm(now = start - 5 * minute))
        assertTrue(arm(now = start))
        assertTrue(arm(now = start + 9 * minute))
    }

    @Test
    fun `30分前などの早い知らせと、とうに始まった予定には付けない`() {
        assertFalse(arm(now = start - 30 * minute))
        assertFalse(arm(now = start - 16 * minute))
        assertFalse(arm(now = start + 10 * minute))
    }

    @Test
    fun `元が15分前より早い知らせは、窓の中で止めても付けない`() {
        assertFalse(
            StopConfirmPolicy.shouldArm(true, false, AlarmKind.EVENT, EventAction.ALARM, start, start - 14 * minute, 0, minutesBefore = 20),
        )
        assertTrue(
            StopConfirmPolicy.shouldArm(true, false, AlarmKind.EVENT, EventAction.ALARM, start, start - 5 * minute, 0, minutesBefore = 15),
        )
    }

    @Test
    fun `目覚まし・タイマー・通知だけの予定・開始時刻の無い鳴動には付けない`() {
        assertFalse(arm(now = start, kind = AlarmKind.STANDALONE))
        assertFalse(arm(now = start, kind = AlarmKind.TIMER))
        assertFalse(arm(now = start, delivery = EventAction.NOTIFY))
        assertFalse(arm(now = start, eventStart = null))
    }

    @Test
    fun `設定がオフ・すべてミュート中・上限に達した時は付けない`() {
        assertFalse(arm(now = start, enabled = false))
        assertFalse(arm(now = start, muteAll = true))
        assertTrue(arm(now = start, rerings = StopConfirmPolicy.MAX_RERINGS - 1))
        assertFalse(arm(now = start, rerings = StopConfirmPolicy.MAX_RERINGS))
    }

    @Test
    fun `開始までの残りは分で切り上げ、始まっていれば0`() {
        assertEquals(5, StopConfirmPolicy.minutesUntilStart(start, start - 4 * minute - 40_000))
        assertEquals(1, StopConfirmPolicy.minutesUntilStart(start, start - 1))
        assertEquals(0, StopConfirmPolicy.minutesUntilStart(start, start))
        assertEquals(0, StopConfirmPolicy.minutesUntilStart(start, start + minute))
    }

    @Test
    fun `鳴り直しは止めた2分後`() {
        assertEquals(start + 2 * minute, StopConfirmPolicy.reringAt(start))
    }

    @Test
    fun `鎖の元の id はスヌーズの子を外した形`() {
        assertEquals("ev:k:b5", StopConfirmPolicy.rootOf("ev:k:b5"))
        assertEquals("ev:k:b5", StopConfirmPolicy.rootOf("ev:k:b5:snz1:snz2"))
    }

    @Test
    fun `覚えた行は書いて読み戻せて、題に区切りが入っても壊れない`() {
        val e = StopConfirmStore.Entry(2, "ev:k:b5:snz2", start, start + 2 * minute, "朝会\u001Fデイリー")
        assertEquals(e, StopConfirmStore.decode(StopConfirmStore.encode(e)))
        assertNull(StopConfirmStore.decode("壊れた"))
    }
}
