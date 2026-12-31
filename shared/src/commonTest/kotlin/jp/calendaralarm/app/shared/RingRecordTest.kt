package jp.calendaralarm.app.shared

import jp.calendaralarm.app.shared.logic.ResyncRoute
import jp.calendaralarm.app.shared.logic.RingRecord
import jp.calendaralarm.app.shared.logic.RingRecord.How
import jp.calendaralarm.app.shared.logic.RingRecord.Noticed
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** #481 鳴動の終わりの記録: 気づいたかの判定と、記録の書式・読み戻し */
class RingRecordTest {

    private val start = RingRecord.Start(
        lockedStart = true,
        screenOnStart = false,
        alarmVolume = 5,
        alarmVolumeMax = 7,
        appVolumePercent = 80,
        ringer = "normal",
        dnd = "all",
        vibrate = true,
        fullScreen = "ok",
    )

    @Test
    fun `操作なしに上限で終わった鳴動は気づかれていない`() {
        assertEquals(Noticed.NO, RingRecord.noticed(How.TIMEOUT, 600, lockedEnd = true))
        assertEquals(Noticed.NO, RingRecord.noticed(How.AUTO_SNOOZE, 60, lockedEnd = false))
    }

    @Test
    fun `通知を払って消したのは秒数に関係なく気づいていないかも`() {
        assertEquals(Noticed.LIKELY_NO, RingRecord.noticed(How.NOTIF_SWIPE, 40, lockedEnd = false))
    }

    @Test
    fun `ロック中のまま3秒以内に止めたのは気づいていないかも、4秒からは気づいた`() {
        assertEquals(Noticed.LIKELY_NO, RingRecord.noticed(How.SCREEN, 0, lockedEnd = true))
        assertEquals(Noticed.LIKELY_NO, RingRecord.noticed(How.NOTIF_BUTTON, RingRecord.QUICK_STOP_SEC, lockedEnd = true))
        assertEquals(Noticed.LIKELY_NO, RingRecord.noticed(How.SNOOZE_SCREEN, 2, lockedEnd = true))
        assertEquals(Noticed.YES, RingRecord.noticed(How.SCREEN, RingRecord.QUICK_STOP_SEC + 1, lockedEnd = true))
    }

    @Test
    fun `ロックを解いて止めたのはすぐでも気づいた`() {
        assertEquals(Noticed.YES, RingRecord.noticed(How.SCREEN, 1, lockedEnd = false))
        assertEquals(Noticed.YES, RingRecord.noticed(How.OTHER, 1, lockedEnd = false))
    }

    @Test
    fun `記録の書式は決まった順の key と value の並び`() {
        assertEquals(
            "id=ev:1:2:3:b10 how=notif_swipe sec=2 locked_start=1 locked_end=1 screen_on_start=0 " +
                "vol=5/7 app_vol=80 ringer=normal dnd=all vibrate=1 fullscreen=ok noticed=likely_no",
            RingRecord.detail("ev:1:2:3:b10", How.NOTIF_SWIPE, 2, start, lockedEnd = true),
        )
    }

    @Test
    fun `音量が読めない時は unknown、負の秒数は0`() {
        val d = RingRecord.detail("x", How.OTHER, -5, start.copy(alarmVolume = null), lockedEnd = false)
        assertEquals("unknown", RingRecord.fields(d)["vol"])
        assertEquals("0", RingRecord.fields(d)["sec"])
    }

    @Test
    fun `書いた記録を読み戻せる`() {
        val d = RingRecord.detail("sa:1:2026-12-20:0700:snz1", How.TIMEOUT, 600, start, lockedEnd = true)
        val p = RingRecord.parse(d)!!
        assertEquals("sa:1:2026-12-20:0700:snz1", p.id)
        assertEquals(How.TIMEOUT, p.how)
        assertEquals(600L, p.sec)
        assertEquals(true, p.lockedStart)
        assertEquals(true, p.lockedEnd)
        assertEquals(Noticed.NO, p.noticed)
    }

    @Test
    fun `知らない止め方は other、noticed が無ければ規則で決め直す、id か秒数が無ければ読まない`() {
        val p = RingRecord.parse("id=a how=new_way sec=9 locked_end=0")!!
        assertEquals(How.OTHER, p.how)
        assertEquals(Noticed.YES, p.noticed)
        assertNull(RingRecord.parse("how=screen sec=1"))
        assertNull(RingRecord.parse("id=a how=screen"))
        assertNull(RingRecord.parse("止めた"))
    }

    @Test
    fun `止め方の値は Intent の値から戻せて、無い値は other`() {
        for (h in How.entries) assertEquals(h, How.of(h.key))
        assertEquals(How.OTHER, How.of(null))
        assertEquals(How.OTHER, How.of("??"))
    }

    @Test
    fun `再同期の理由から入口を決める`() {
        assertEquals(ResyncRoute.START, ResyncRoute.of("app start"))
        assertEquals(ResyncRoute.OBSERVER, ResyncRoute.of("calendar change"))
        assertEquals(ResyncRoute.WORKER, ResyncRoute.of("workManager"))
        assertEquals(ResyncRoute.MANUAL, ResyncRoute.of("manual"))
        assertEquals(ResyncRoute.BOOT, ResyncRoute.of("boot:android.intent.action.BOOT_COMPLETED"))
        assertEquals(ResyncRoute.TIME, ResyncRoute.of("time:android.intent.action.TIME_SET"))
        assertEquals(ResyncRoute.EDIT, ResyncRoute.of("event override cleared"))
        assertEquals(ResyncRoute.EDIT, ResyncRoute.of("alarm:3 updated"))
        assertEquals(ResyncRoute.OTHER, ResyncRoute.of("something new"))
    }

    @Test
    fun `再同期の記録から入口を読む、古い記録は null`() {
        assertEquals("observer", ResyncRoute.viaOf("via=observer reason=calendar change +1 -0 fire=0"))
        assertNull(ResyncRoute.viaOf("reason=app start +0 -0 fire=0"))
    }
}
