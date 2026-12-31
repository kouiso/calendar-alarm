package jp.calendaralarm.app

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.CrashReporter.retryAfterRecording
import jp.calendaralarm.app.data.db.ScheduledInstanceEntity
import jp.calendaralarm.app.engine.AlarmService
import jp.calendaralarm.app.shared.model.AlarmInstance
import jp.calendaralarm.app.shared.model.AlarmKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import org.robolectric.shadows.ShadowLog
import java.util.concurrent.atomic.AtomicInteger

/**
 * 鳴動の準備や設定の購読が例外で止まっても、後始末と再購読が行われることの回帰テスト。
 * scope に付けた handler は記録するだけなので、後始末を足さないと要求が残って居座る。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlarmServiceFailureTest {

    private lateinit var app: CalendarAlarmApp
    private var controller: ServiceController<AlarmService>? = null

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        ShadowLog.clear()
        AlarmService.ringingInstanceId.value = null
    }

    @After
    fun tearDown() {
        runCatching { controller?.destroy() }
        AlarmService.ringingInstanceId.value = null
    }

    // 型アサーションを使わず、実行時の型の検査で取り出す
    private fun requestedIdsOf(service: AlarmService): Collection<*> {
        val value = AlarmService::class.java.getDeclaredField("requestedIds")
            .apply { isAccessible = true }.get(service)
        check(value is Collection<*>) { "requestedIds が Collection ではない: " + value }
        return value
    }

    private fun recordedAt(where: String): Boolean =
        ShadowLog.getLogsForTag("CrashReporter").any { it.msg.contains(where) }

    private fun waitUntil(timeoutMs: Long = 5_000, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            if (cond()) return true
            Thread.sleep(20)
        }
        return cond()
    }

    @Test
    fun `鳴動の準備で行の読み出しが投げても要求が残らず見逃しになりサービスが終わる`() {
        val id = "prep-fail"
        // kind が読めない行にして repo.instanceById (toInstance) を投げさせる。prepareToRing の最初の読み出しで落ちる
        runBlocking {
            app.container.db.scheduledInstances().upsert(
                listOf(
                    ScheduledInstanceEntity(
                        id = id, triggerAtMillis = System.currentTimeMillis(), title = "会議", kind = "BOGUS",
                        eventId = null, standaloneAlarmId = null, snoozeMinutes = 10, soundUri = null,
                        minutesBefore = 0, eventStartMillis = null, snoozeSeq = 0, state = "PENDING",
                    ),
                ),
            )
        }

        val intent = Intent(app, AlarmService::class.java).apply {
            action = AlarmService.ACTION_START
            putExtra(AlarmService.EXTRA_INSTANCE_ID, id)
        }
        val c = Robolectric.buildService(AlarmService::class.java, intent).create()
        controller = c
        c.startCommand(0, 1)

        val seen = waitUntil {
            runBlocking { app.container.repository.auditFlow(200).first() }.any { it.action == "MISS" }
        }
        assertTrue("見逃しとして記録されること audits=" + runBlocking { app.container.repository.auditFlow(200).first() }.map { it.action + ":" + it.detail } + " logs=" + ShadowLog.getLogs().map { it.tag + ":" + it.msg }.takeLast(15), seen)
        assertTrue("例外が記録されること", recordedAt("AlarmService.prepareToRing"))
        assertTrue("サービスが自身を止めること", waitUntil { shadowOf(c.get()).isStoppedBySelf })
        val requested = requestedIdsOf(c.get())
        assertTrue("鳴動要求が残らないこと", requested.isEmpty())
    }

    @Test
    fun `鳴動中の同じ id への重複 START が準備で失敗しても見逃しとして記録しない`() {
        val id = "dup-live"
        runBlocking {
            app.container.db.scheduledInstances().upsert(
                listOf(
                    ScheduledInstanceEntity(
                        id = id, triggerAtMillis = System.currentTimeMillis(), title = "会議", kind = "BOGUS",
                        eventId = null, standaloneAlarmId = null, snoozeMinutes = 10, soundUri = null,
                        minutesBefore = 0, eventStartMillis = null, snoozeSeq = 0, state = "FIRED",
                    ),
                ),
            )
        }
        // 同じ id がすでに鳴動中として公開されている状態で、重複した START が準備に失敗する
        AlarmService.ringingInstanceId.value = id

        val intent = Intent(app, AlarmService::class.java).apply {
            action = AlarmService.ACTION_START
            putExtra(AlarmService.EXTRA_INSTANCE_ID, id)
        }
        val c = Robolectric.buildService(AlarmService::class.java, intent).create()
        controller = c
        c.startCommand(0, 1)

        assertTrue("例外が記録されること", waitUntil { recordedAt("AlarmService.prepareToRing") })
        val requested = requestedIdsOf(c.get())
        assertTrue("鳴動要求が残らないこと", waitUntil { requested.isEmpty() })
        // 見逃しの記録は要求を外した後に走るので、走り終わる猶予を置いてから無いことを確かめる
        waitUntil(timeoutMs = 500) { false }
        val audits = runBlocking { app.container.repository.auditFlow(200).first() }
        assertTrue("見逃しとして記録しないこと audits=" + audits.map { it.action + ":" + it.detail }, audits.none { it.action == "MISS" })
    }

    @Test
    fun `購読が例外で止まっても記録して購読し直し、後の値が届く`() {
        val attempts = AtomicInteger(0)
        val source = flow {
            if (attempts.incrementAndGet() < 3) throw java.io.IOException("read failed")
            emit("ok")
        }
        val value = runBlocking {
            withTimeout(5_000) { source.retryAfterRecording("test.resubscribe", baseDelayMs = 1).first() }
        }
        assertEquals("ok", value)
        assertEquals(3, attempts.get())
        assertTrue(recordedAt("test.resubscribe"))
    }
}
