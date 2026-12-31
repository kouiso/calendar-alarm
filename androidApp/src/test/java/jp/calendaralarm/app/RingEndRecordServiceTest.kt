package jp.calendaralarm.app

import android.app.NotificationManager
import android.content.Intent
import android.media.MediaPlayer
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.data.db.AuditLogEntity
import jp.calendaralarm.app.data.db.ScheduledInstanceEntity
import jp.calendaralarm.app.engine.AlarmService
import jp.calendaralarm.app.engine.StopUiPermissions
import jp.calendaralarm.app.shared.logic.RingRecord
import jp.calendaralarm.app.shared.model.AlarmInstance
import jp.calendaralarm.app.shared.model.AlarmKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer

/**
 * 鳴動の終わりの記録 (#481)。止めた経路・秒数・端末の状態が RING_END の1行で残ること、
 * 通知の「停止」と払った時が別の経路として残ること、1回の鳴動に1行だけであることを確かめる。
 * サービスは実コード (IO コルーチン + Robolectric の MediaPlayer/通知) で動かす。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja")
class RingEndRecordServiceTest {

    private lateinit var app: CalendarAlarmApp
    private val controllers = mutableListOf<ServiceController<AlarmService>>()
    private val nm get() = app.getSystemService(NotificationManager::class.java)

    @Before
    fun setup() {
        app = ApplicationProvider.getApplicationContext()
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(600_000, 0) }
        StopUiPermissions.probeOverride = { StopUiPermissions(true, true, false) }
        AlarmService.ringingInstanceId.value = null
    }

    @After
    fun tearDown() {
        controllers.forEach { runCatching { it.destroy() } }
        shadowOf(Looper.getMainLooper()).idle()
        StopUiPermissions.probeOverride = null
        AlarmService.ringingInstanceId.value = null
        runBlocking { app.container.settings.setRingDurationSec(0) }
    }

    private fun seed(id: String) = runBlocking {
        app.container.db.scheduledInstances().upsert(
            listOf(ScheduledInstanceEntity.of(AlarmInstance(id, System.currentTimeMillis(), "会議", AlarmKind.TIMER))),
        )
    }

    private fun start(id: String): ServiceController<AlarmService> {
        val intent = Intent(app, AlarmService::class.java).apply {
            action = AlarmService.ACTION_START
            putExtra(AlarmService.EXTRA_INSTANCE_ID, id)
        }
        val c = Robolectric.buildService(AlarmService::class.java, intent).create()
        controllers += c
        c.startCommand(0, 1)
        return c
    }

    private fun send(c: ServiceController<AlarmService>, action: String, id: String, source: String?) {
        c.withIntent(
            Intent(app, AlarmService::class.java).apply {
                this.action = action
                putExtra(AlarmService.EXTRA_INSTANCE_ID, id)
                if (source != null) putExtra(AlarmService.EXTRA_STOP_SOURCE, source)
            },
        ).startCommand(0, 2)
    }

    private fun AlarmService.isPlaying(): Boolean = runCatching {
        (AlarmService::class.java.getDeclaredField("mediaPlayer").apply { isAccessible = true }.get(this) as MediaPlayer?)
            ?.isPlaying == true
    }.getOrDefault(false)

    private fun ringEnds(): List<AuditLogEntity> = runBlocking {
        app.container.repository.auditFlow(200).first().filter { it.action == RingRecord.ACTION }
    }

    private fun waitUntil(timeoutMs: Long = 5_000, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            if (cond()) return true
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
        return cond()
    }

    private fun ringThenStop(id: String, action: String, source: String?): RingRecord.Parsed {
        seed(id)
        val c = start(id)
        assertTrue("鳴動が始まること", waitUntil { c.get().isPlaying() })
        send(c, action, id, source)
        assertTrue("RING_END が書かれること", waitUntil { ringEnds().any { it.instanceId == id } })
        val row = ringEnds().single { it.instanceId == id }
        return requireNotNull(RingRecord.parse(row.detail)) { "読み戻せること: ${row.detail}" }
    }

    @Test
    fun `通知を払って止めると経路と秒数と端末の状態が1行で残る`() {
        val p = ringThenStop("re-swipe", AlarmService.ACTION_DISMISS, RingRecord.How.NOTIF_SWIPE.key)
        assertEquals("re-swipe", p.id)
        assertEquals(RingRecord.How.NOTIF_SWIPE, p.how)
        assertEquals(RingRecord.Noticed.LIKELY_NO, p.noticed)
        val fields = RingRecord.fields(ringEnds().single().detail)
        for (k in listOf("sec", "locked_start", "locked_end", "screen_on_start", "vol", "app_vol", "ringer", "dnd", "vibrate", "fullscreen")) {
            assertTrue("欄 $k があること: $fields", k in fields)
        }
        // 予約の行を添えるので、最近の鳴動の行 (DISMISS) と id で結び付けられる
        assertEquals("会議", ringEnds().single().title)
    }

    @Test
    fun `鳴動画面で止めた時と通知の停止で止めた時は別の経路として残る`() {
        assertEquals(RingRecord.How.SCREEN, ringThenStop("re-screen", AlarmService.ACTION_DISMISS, "screen").how)
        assertEquals(RingRecord.How.NOTIF_BUTTON, ringThenStop("re-btn", AlarmService.ACTION_DISMISS, "notif_button").how)
    }

    @Test
    fun `経路の分からない停止は other`() {
        assertEquals(RingRecord.How.OTHER, ringThenStop("re-none", AlarmService.ACTION_DISMISS, null).how)
    }

    @Test
    fun `スヌーズでも鳴動の終わりが残る`() {
        assertEquals(RingRecord.How.SNOOZE_SCREEN, ringThenStop("re-snz", AlarmService.ACTION_SNOOZE, "snooze_screen").how)
    }

    @Test
    fun `鳴り直し (snz の子) にも鳴動の終わりが残る`() {
        val p = ringThenStop("re-root:snz1", AlarmService.ACTION_DISMISS, "screen")
        assertEquals("re-root:snz1", p.id)
    }

    @Test
    fun `同じ鳴動へ停止が二度届いても記録は1行`() {
        seed("re-twice")
        val c = start("re-twice")
        assertTrue(waitUntil { c.get().isPlaying() })
        send(c, AlarmService.ACTION_DISMISS, "re-twice", "notif_button")
        send(c, AlarmService.ACTION_DISMISS, "re-twice", "notif_swipe")
        assertTrue(waitUntil { ringEnds().isNotEmpty() })
        waitUntil(1_000) { false }
        assertEquals(1, ringEnds().size)
        assertEquals(RingRecord.How.NOTIF_BUTTON, RingRecord.parse(ringEnds().single().detail)!!.how)
    }

    @Test
    fun `放置で止まった鳴動は気づかれていないとして残る`() {
        runBlocking { app.container.settings.setRingDurationSec(1) }
        seed("re-timeout")
        val c = start("re-timeout")
        assertTrue(waitUntil { c.get().isPlaying() })
        assertTrue(waitUntil(8_000) { ringEnds().any { it.instanceId == "re-timeout" } })
        val p = RingRecord.parse(ringEnds().single().detail)!!
        assertEquals(RingRecord.How.TIMEOUT, p.how)
        assertEquals(RingRecord.Noticed.NO, p.noticed)
        assertTrue("1秒の上限で止まること sec=${p.sec}", p.sec in 0L..5L)
    }

    @Test
    fun `通知の停止ボタンと払った時は別の経路を運ぶ`() {
        seed("re-notif")
        val c = start("re-notif")
        assertTrue(waitUntil { c.get().isPlaying() })
        val n = requireNotNull(shadowOf(nm).allNotifications.firstOrNull()) { "鳴動通知が出ていること" }
        val stop = n.actions.first { it.title?.toString() == "停止" }
        val button = shadowOf(stop.actionIntent).savedIntent
        val swipe = shadowOf(n.deleteIntent).savedIntent
        assertEquals("notif_button", button.getStringExtra(AlarmService.EXTRA_STOP_SOURCE))
        assertEquals("notif_swipe", swipe.getStringExtra(AlarmService.EXTRA_STOP_SOURCE))
        assertEquals("re-notif", button.getStringExtra(AlarmService.EXTRA_INSTANCE_ID))
        assertEquals("re-notif", swipe.getStringExtra(AlarmService.EXTRA_INSTANCE_ID))
        assertTrue("2つは別の PendingIntent であること", stop.actionIntent != n.deleteIntent)
    }
}
