package jp.calendaralarm.app

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.media.MediaPlayer
import android.os.Looper
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.data.db.ScheduledInstanceEntity
import jp.calendaralarm.app.engine.AlarmService
import jp.calendaralarm.app.engine.RingingOverlay
import jp.calendaralarm.app.engine.StopUiPermissions
import jp.calendaralarm.app.shared.model.AlarmInstance
import jp.calendaralarm.app.shared.model.AlarmKind
import jp.calendaralarm.app.shared.model.AlarmState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import org.robolectric.shadows.ShadowPowerManager
import org.robolectric.shadows.ShadowSettings

/**
 * 鳴動サービスが行の状態を確かめた後、鳴動中 (FIRED) にする直前に行が終わった時の動き (#483)。
 * 終わった行は音も画面も出さずに片付け、それ以外 (鳴り直し・スヌーズの後・再起動の後・行が消えた) は必ず鳴らす。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja")
class FiredResultServiceTest {

    private lateinit var app: CalendarAlarmApp
    private val controllers = mutableListOf<ServiceController<AlarmService>>()
    private val repo get() = app.container.repository
    private val dao get() = app.container.db.scheduledInstances()
    private val nm get() = app.getSystemService(NotificationManager::class.java)
    private val minute = 60_000L

    @Before
    fun setup() {
        app = ApplicationProvider.getApplicationContext()
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(600_000, 0) }
        StopUiPermissions.probeOverride = { StopUiPermissions(true, true, true) }
        ShadowSettings.setCanDrawOverlays(true)
        ShadowPowerManager.reset()
        AlarmService.ringingInstanceId.value = null
    }

    @After
    fun tearDown() {
        repo.beforeFiredWriteForTest = null
        controllers.forEach { runCatching { it.destroy() } }
        shadowOf(Looper.getMainLooper()).idle()
        StopUiPermissions.probeOverride = null
        AlarmService.ringingInstanceId.value = null
    }

    private fun seed(id: String) = runBlocking {
        dao.upsert(listOf(ScheduledInstanceEntity.of(AlarmInstance(id, System.currentTimeMillis(), id, AlarmKind.TIMER))))
    }

    /** 予定のアラームを鳴動中にしてから止め、2分後の鳴り直しの子の id を返す。子の鳴動時刻は今にする */
    private fun rering(root: String): String = runBlocking {
        val now = System.currentTimeMillis()
        val inst = AlarmInstance(
            id = root, triggerAtMillis = now - 1_000, title = "朝会", kind = AlarmKind.EVENT,
            eventStartMillis = now + 5 * minute, minutesBefore = 5,
        )
        dao.upsert(listOf(ScheduledInstanceEntity.of(inst)))
        repo.onFired(root)
        repo.onDismissed(root)
        childOf(root)
    }

    private suspend fun childOf(root: String): String {
        val child = dao.all().single { it.id.startsWith("$root:snz") && it.state == AlarmState.PENDING.name }
        dao.upsert(listOf(child.copy(triggerAtMillis = System.currentTimeMillis())))
        return child.id
    }

    private fun startIntent(id: String?) = Intent(app, AlarmService::class.java).apply {
        action = AlarmService.ACTION_START
        if (id != null) putExtra(AlarmService.EXTRA_INSTANCE_ID, id)
    }

    private fun start(id: String?): ServiceController<AlarmService> {
        val c = Robolectric.buildService(AlarmService::class.java, startIntent(id)).create()
        controllers += c
        c.startCommand(0, 1)
        return c
    }

    private var foregroundBeforeFired: Notification? = null

    /** 行の確かめが済んで、鳴動中にする直前に1回だけ [block] を挟む */
    private fun justBeforeFired(id: String, block: suspend () -> Unit) {
        foregroundBeforeFired = null
        repo.beforeFiredWriteForTest = { fired ->
            if (fired == id) {
                repo.beforeFiredWriteForTest = null
                foregroundBeforeFired = shadowOf(controllers.last().get()).lastForegroundNotification
                block()
            }
        }
    }

    private fun AlarmService.player(): MediaPlayer? {
        val value = AlarmService::class.java.getDeclaredField("mediaPlayer").apply { isAccessible = true }.get(this)
        return if (value is MediaPlayer) value else null
    }

    private fun AlarmService.isPlaying() = runCatching { player()?.isPlaying == true }.getOrDefault(false)

    private fun waitUntil(timeoutMs: Long = 5_000, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            if (cond()) return true
            Thread.sleep(20)
        }
        return cond()
    }

    private fun state(id: String) = runBlocking { dao.byId(id)?.state }

    private fun audits() = runBlocking { repo.auditFlow(200).first().map { it.action to it.detail } }

    private fun suppressed(id: String) = audits().any { it.first == "STALE_FIRE" && it.second.startsWith(id) }

    private fun stopTarget(n: Notification): String? = n.actions.firstOrNull { it.title?.toString() == "停止" }
        ?.let { shadowOf(it.actionIntent).savedIntent.getStringExtra(AlarmService.EXTRA_INSTANCE_ID) }

    /** 音・停止の画面・通知・wake lock・見逃しの知らせのどれも残さず、サービスが終わっている */
    private fun assertEndedSilently(c: ServiceController<AlarmService>, id: String) {
        assertTrue("鳴らさなかった記録が残ること ${audits()}", waitUntil { suppressed(id) })
        assertTrue("サービスが終わること", waitUntil { shadowOf(c.get()).isStoppedBySelf })
        waitUntil(500) { false }
        assertNull("音を出さないこと", c.get().player())
        assertFalse("停止の画面を重ねないこと", RingingOverlay.isShowing())
        assertTrue("前面サービスを抜けること", shadowOf(c.get()).isForegroundStopped)
        assertEquals("通知を残さないこと", emptyList<Notification>(), shadowOf(nm).allNotifications)
        assertNull("wake lock を取らないこと", ShadowPowerManager.getLatestWakeLock())
        assertNull(AlarmService.ringingInstanceId.value)
        assertTrue("見逃しにしないこと", audits().none { it.first == "MISS" && it.second.startsWith(id) })
        // WHY: OS は startForegroundService の後に startForeground が呼ばれないとアプリを落とす。片付けた後は読めないので鳴る直前に見る
        assertNotNull("鳴らさない時も前面化は済ませること", foregroundBeforeFired)
    }

    private fun assertRings(c: ServiceController<AlarmService>, id: String) {
        assertTrue(
            "$id が鳴ること ${audits()}",
            waitUntil { c.get().isPlaying() && AlarmService.ringingInstanceId.value == id },
        )
        assertFalse(shadowOf(c.get()).isForegroundStopped)
    }

    // ---- 終わった行は鳴らさない ----

    @Test
    fun `鳴り直しの直前に確認したら、音も画面も出さずに終わる`() {
        val child = rering("ev:conf:b5")
        justBeforeFired(child) { repo.onStopConfirmed("ev:conf:b5") }
        val c = start(child)
        assertEndedSilently(c, child)
        assertEquals(AlarmState.CANCELLED.name, state(child))
    }

    @Test
    fun `鳴り直しの直前に止めた後の確認を切ったら、鳴らさずに終わる`() {
        val child = rering("ev:off:b5")
        justBeforeFired(child) { repo.cancelStopConfirms() }
        assertEndedSilently(start(child), child)
    }

    @Test
    fun `鳴る直前に停止・スヌーズ・見逃し・飛ばしで終わった行は鳴らさない`() {
        for (end in listOf(AlarmState.DISMISSED, AlarmState.SNOOZED, AlarmState.MISSED, AlarmState.SKIPPED)) {
            val id = "end-$end"
            seed(id)
            justBeforeFired(id) { repo.setState(id, end) }
            assertEndedSilently(start(id), id)
            assertEquals("終わった状態を書き換えないこと", end.name, state(id))
        }
    }

    @Test
    fun `別のアラームが鳴っている間に終わった行の要求が来ても、鳴っている方はそのまま`() {
        seed("live-a")
        val c = start("live-a")
        assertRings(c, "live-a")
        assertTrue(waitUntil { ShadowPowerManager.getLatestWakeLock()?.isHeld == true })
        val player = c.get().player()
        val lock = ShadowPowerManager.getLatestWakeLock()
        val child = rering("ev:busy:b5")
        justBeforeFired(child) { repo.onStopConfirmed("ev:busy:b5") }
        c.withIntent(startIntent(child)).startCommand(0, 2)
        assertTrue(waitUntil { suppressed(child) })
        waitUntil(500) { false }
        assertTrue("鳴っている音を止めないこと", c.get().isPlaying() && c.get().player() === player)
        assertEquals("live-a", AlarmService.ringingInstanceId.value)
        assertFalse(shadowOf(c.get()).isStoppedBySelf)
        assertFalse(shadowOf(c.get()).isForegroundStopped)
        assertTrue("wake lock を放さないこと", lock.isHeld && ShadowPowerManager.getLatestWakeLock() === lock)
        assertEquals("通知の停止が鳴っている方を指すこと", "live-a", stopTarget(shadowOf(nm).allNotifications.single()))
        assertTrue(audits().none { it.first == "DISPLACED" })
    }

    // ---- 鳴るべき時は必ず鳴る ----

    @Test
    fun `普通の鳴動は鳴る`() {
        seed("plain")
        assertRings(start("plain"), "plain")
        assertEquals(AlarmState.FIRED.name, state("plain"))
    }

    @Test
    fun `確認していない鳴り直しは鳴る`() {
        val child = rering("ev:ring:b5")
        assertRings(start(child), child)
    }

    @Test
    fun `スヌーズの後の鳴動は鳴る`() {
        seed("snz")
        val child = runBlocking {
            repo.onFired("snz")
            repo.onSnoozed("snz", 5)
            childOf("snz")
        }
        assertRings(start(child), child)
    }

    @Test
    fun `鳴動中にプロセスが落ちた後の拾い直しは鳴る`() {
        seed("revive")
        runBlocking { repo.onFired("revive") }
        assertRings(start(null), "revive")
    }

    @Test
    fun `鳴る直前に行が消えて状態が分からない時は鳴らす`() {
        seed("gone")
        justBeforeFired("gone") { dao.deleteAll() }
        assertRings(start("gone"), "gone")
    }

    @Test
    fun `鳴る直前に行の状態が読めない値になった時は鳴らす`() {
        seed("odd")
        justBeforeFired("odd") { dao.setState("odd", "BOGUS") }
        assertRings(start("odd"), "odd")
    }

    @Test
    fun `終わった行の要求を片付けた後も、次のアラームは鳴る`() {
        seed("next-a")
        justBeforeFired("next-a") { repo.setState("next-a", AlarmState.CANCELLED) }
        assertEndedSilently(start("next-a"), "next-a")
        seed("next-b")
        assertRings(start("next-b"), "next-b")
    }
}
