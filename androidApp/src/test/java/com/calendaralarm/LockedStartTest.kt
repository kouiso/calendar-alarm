package com.calendaralarm

import android.app.Application
import android.app.Instrumentation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.data.DeviceStorage
import com.calendaralarm.data.RingSettingsSnapshot
import com.calendaralarm.engine.BootReceiver
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * ロック中・解除の途中に起きたプロセスは、DB と設定に触る起動の処理を解除まで始めない (#266)。
 * 起動そのものを試すので、素の Application の上でアプリ本体を作って onCreate を呼ぶ
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LockedStartTest {

    private val base: Context = ApplicationProvider.getApplicationContext()
    private val deviceDb get() = DeviceStorage.deviceContext(base).getDatabasePath(DeviceStorage.DB_NAME)
    private lateinit var app: CalendarAlarmApp

    private fun setUnlocked(unlocked: Boolean) =
        shadowOf(base.getSystemService(UserManager::class.java)).setUserUnlocked(unlocked)

    private fun start(context: Context = base): CalendarAlarmApp {
        app = Instrumentation.newApplication(CalendarAlarmApp::class.java, context) as CalendarAlarmApp
        app.onCreate()
        return app
    }

    @After
    fun tearDown() {
        setUnlocked(true)
        app.container.appScope.coroutineContext.job.cancel()
    }

    private fun assertNotStarted() {
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(app.container.restoreGate.isCompleted)
        assertFalse(deviceDb.exists())
        assertEquals(emptyList<Job>(), app.container.appScope.coroutineContext.job.children.toList())
    }

    private fun waitUntil(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!cond()) {
            assertTrue(what, System.currentTimeMillis() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    private fun assertStarted() {
        waitUntil("再同期の門が開く") { app.container.restoreGate.isCompleted }
        waitUntil("DB の版の移行を解除の間に済ませる") { deviceDb.exists() }
        waitUntil("設定の写しができる") {
            DeviceStorage.deviceContext(base).getSharedPreferences(RingSettingsSnapshot.PREFS, Context.MODE_PRIVATE)
                .all.isNotEmpty()
        }
        assertTrue(DeviceStorage.isReady(base))
    }

    @Test
    fun `未移行のままロック中に起きても落ちず、解除の知らせで始める`() {
        setUnlocked(false)
        start()
        assertNotStarted()
        assertFalse(DeviceStorage.isReady(base))

        setUnlocked(true)
        base.sendBroadcast(Intent(Intent.ACTION_USER_UNLOCKED))
        assertStarted()
    }

    @Test
    fun `移行済みでもロック中は始めない`() {
        DeviceStorage.databaseContext(base)
        setUnlocked(false)
        start()
        assertNotStarted()
    }

    @Test
    fun `解除を確かめてから知らせを待つまでの間に解除されても始める`() {
        setUnlocked(false)
        start(
            object : ContextWrapper(base) {
                override fun registerReceiver(
                    receiver: BroadcastReceiver?, filter: IntentFilter?, permission: String?, handler: Handler?, flags: Int,
                ): Intent? {
                    if (filter?.hasAction(Intent.ACTION_USER_UNLOCKED) == true) setUnlocked(true)
                    return super.registerReceiver(receiver, filter, permission, handler, flags)
                }
            },
        )
        assertStarted()
    }

    @Test
    fun `解除の知らせより先に起動の知らせが届いても、門を開けて張り直しまで進む`() = runBlocking {
        setUnlocked(false)
        start()
        setUnlocked(true)
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = app
        }
        var enqueued = 0
        withTimeout(10_000) {
            BootReceiver.handle(context, Intent.ACTION_BOOT_COMPLETED, enqueueSync = { _, _ -> enqueued++ })!!.join()
        }
        assertEquals(1, enqueued)
        assertEquals("時間切れではなく張り直した", "BOOT_REARM", app.container.repository.recentAuditLog(1).single().action)
    }

    @Test
    fun `ロック解除済みの起動はその場で始め、何度呼んでも 1 回だけ走る`() {
        start()
        assertStarted()
        val scope = app.container.appScope.coroutineContext.job
        // NOTE: 残るのは設定の見張り 2 つだけ。これより後に増えた仕事は 2 回目の起動の処理
        waitUntil("1 回だけの仕事が終わる") { scope.children.count() == 2 }
        val running = scope.children.toSet()
        app.startUnlockedWork()
        assertEquals(running, scope.children.toSet())
    }
}
