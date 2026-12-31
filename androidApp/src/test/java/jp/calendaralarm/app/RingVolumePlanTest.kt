package jp.calendaralarm.app

import jp.calendaralarm.app.engine.RingVolume
import jp.calendaralarm.app.engine.RingVolumePlan
import org.junit.Assert.assertEquals
import org.junit.Test

/** 鳴り始めの音量と、徐々に上げる先の決め方 (#148) */
class RingVolumePlanTest {

    @Test
    fun `端末の音量に従う時も徐々に上げるがONなら小さい音から端末の音量まで上げる`() {
        assertEquals(RingVolumePlan(0.05f, 1f), RingVolume.plan(0, crescendo = true))
    }

    @Test
    fun `端末の音量に従う時に徐々に上げるがOFFなら音量に触らない`() {
        assertEquals(RingVolumePlan(null, null), RingVolume.plan(0, crescendo = false))
    }

    @Test
    fun `アプリの音量70でOFFなら最初から70`() {
        assertEquals(RingVolumePlan(70 / 100f, null), RingVolume.plan(70, crescendo = false))
    }

    @Test
    fun `アプリの音量70でONなら小さい音から70まで上げる`() {
        assertEquals(RingVolumePlan(0.05f, 70 / 100f), RingVolume.plan(70, crescendo = true))
    }

    @Test
    fun `アプリの音量が5以下ならONでも上げずにその音量で鳴らす`() {
        assertEquals(RingVolumePlan(3 / 100f, null), RingVolume.plan(3, crescendo = true))
        assertEquals(RingVolumePlan(5 / 100f, null), RingVolume.plan(5, crescendo = true))
        assertEquals(RingVolumePlan(0.05f, 6 / 100f), RingVolume.plan(6, crescendo = true))
    }

    @Test
    fun `範囲の外は丸める`() {
        assertEquals(RingVolume.plan(0, crescendo = true), RingVolume.plan(-10, crescendo = true))
        assertEquals(RingVolumePlan(1f, null), RingVolume.plan(150, crescendo = false))
        assertEquals(RingVolumePlan(0.05f, 1f), RingVolume.plan(150, crescendo = true))
    }
}
