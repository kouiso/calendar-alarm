package jp.calendaralarm.app

import android.Manifest
import android.app.Application
import android.app.Instrumentation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.provider.CalendarContract
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.Data
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import androidx.work.impl.WorkManagerImpl
import jp.calendaralarm.app.data.DeviceStorage
import jp.calendaralarm.app.data.RingSettingsSnapshot
import jp.calendaralarm.app.data.sync.SyncWorker
import jp.calendaralarm.app.engine.BootReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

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
    private lateinit var workManager: WorkManagerImpl

    // WHY: WorkManager は JVM の中で使い回され、前の試験の予約が残る。試験ごとに空の物へ差し替える。仕事は走らせない
    @Before
    fun setUp() {
        workManager = WorkManagerImpl(
            base, Configuration.Builder().build(), schedulersCreator = { _, _, _, _, _, _ -> emptyList() },
        )
        WorkManagerImpl.setDelegate(workManager)
    }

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
        WorkManagerImpl.setDelegate(null)
        workManager.workDatabase.close()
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
        assertEquals("前提: 解除の知らせを待っている", 1, unlockReceivers())
        base.sendBroadcast(Intent(Intent.ACTION_USER_UNLOCKED))
        assertStarted()
        assertEquals("始めた後は解除の知らせを待たない", 0, unlockReceivers())
    }

    private fun unlockReceivers() = shadowOf(base as Application).registeredReceivers
        .count { it.intentFilter.hasAction(Intent.ACTION_USER_UNLOCKED) }

    private fun calendarObservers() =
        shadowOf(base.contentResolver).getContentObservers(CalendarContract.Events.CONTENT_URI).size

    @Test
    fun `起動の処理は、12 時間ごとの確認を予約し、カレンダーの変更を見張る`() {
        shadowOf(base as Application).grantPermissions(Manifest.permission.READ_CALENDAR)
        setUnlocked(false)
        start()
        assertEquals("ロック中は見張らない", 0, calendarObservers())
        assertEquals("ロック中は予約しない", 0, healthChecks())

        setUnlocked(true)
        app.startUnlockedWork()
        assertEquals(1, calendarObservers())
        assertEquals(1, healthChecks())
    }

    private fun healthChecks() =
        workManager.getWorkInfosForUniqueWork(SyncWorker.PERIODIC_NAME).get(10, TimeUnit.SECONDS).size

    @Test
    fun `カレンダーの見張りは、2 つのスレッドから同時に始めても 1 つだけ登録する`() {
        shadowOf(base as Application).grantPermissions(Manifest.permission.READ_CALENDAR)
        val both = CountDownLatch(2)
        app = Instrumentation.newApplication(
            CalendarAlarmApp::class.java,
            object : ContextWrapper(base) {
                override fun checkPermission(permission: String, pid: Int, uid: Int): Int {
                    // もう 1 つのスレッドが同じ所まで来るのを待つ。来られない作りなら時間切れで先へ進む
                    both.countDown()
                    both.await(1, TimeUnit.SECONDS)
                    return super.checkPermission(permission, pid, uid)
                }
            },
        ) as CalendarAlarmApp
        List(2) { thread { app.ensureCalendarObserver() } }.forEach { it.join() }
        assertEquals(1, calendarObservers())
    }

    @Test
    fun `解除の知らせより先に定期の同期が走っても、門を開けて最後まで進む`() = runBlocking {
        setUnlocked(false)
        start()
        setUnlocked(true)
        val result = withTimeout(10_000) { syncWorker().doWork() }
        assertEquals(ListenableWorker.Result.success(), result)
        assertStarted()
    }

    @Test
    fun `起動の処理の準備に失敗しても、次の呼び出しでやり直して門を開ける`() {
        var failures = 0
        setUnlocked(false)
        start(
            object : ContextWrapper(base) {
                override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                    if (name == "stop_confirm" && failures++ == 0) error("cannot open $name")
                    return super.getSharedPreferences(name, mode)
                }
            },
        )
        setUnlocked(true)
        assertTrue(runCatching { app.startUnlockedWork() }.isFailure)
        assertFalse(app.container.restoreGate.isCompleted)
        app.startUnlockedWork()
        assertStarted()
    }

    private fun syncWorker() = SyncWorker(
        app,
        WorkerParameters(
            UUID.randomUUID(), Data.EMPTY, emptyList(), WorkerParameters.RuntimeExtras(), 0, 0,
            Dispatchers.IO.asExecutor(), Dispatchers.IO, workManager.workTaskExecutor,
            workManager.configuration.workerFactory, { _, _, _ -> error("unused") }, { _, _, _ -> error("unused") },
        ),
    )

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
        assertEquals("始めた後は解除の知らせを待たない", 0, unlockReceivers())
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
