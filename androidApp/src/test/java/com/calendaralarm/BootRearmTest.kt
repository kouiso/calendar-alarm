package com.calendaralarm

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.data.AlarmRepository
import com.calendaralarm.data.SettingsRepository
import com.calendaralarm.data.calendar.CalendarContractReader
import com.calendaralarm.data.db.AppDatabase
import com.calendaralarm.data.db.ScheduledInstanceEntity
import com.calendaralarm.data.db.StandaloneAlarmEntity
import com.calendaralarm.data.settingsDataStore
import com.calendaralarm.engine.AlarmScheduler
import com.calendaralarm.engine.BootReceiver
import com.calendaralarm.shared.model.AlarmInstance
import com.calendaralarm.shared.model.AlarmKind
import com.calendaralarm.shared.model.AlarmState
import com.calendaralarm.shared.model.EventAction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 再起動の直後に、WorkManager を待たずに予約を張り直す (#356) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BootRearmTest {

    private lateinit var app: CalendarAlarmApp
    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var repository: AlarmRepository
    private val now = System.currentTimeMillis()
    private var missed = 0
    private val enqueued = mutableListOf<Pair<String, Int>>()

    @Before
    fun setup() {
        app = ApplicationProvider.getApplicationContext()
        runBlocking {
            withTimeout(10_000) { app.container.restoreGate.await() }
            app.settingsDataStore.edit { it.clear() }
        }
        RestoreMarker.consume(app)
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        repository = AlarmRepository(
            db = db,
            scheduler = AlarmScheduler(app),
            calendarReader = CalendarContractReader(app),
            settings = SettingsRepository(app),
            hasCalendarPermission = { false },
            appScope = scope,
            onMissed = { missed += it },
        )
        // 過ぎた行の予約を 1 分後にする。その場で発火すると予約の一覧から外れて見えない
        repository.nowMillis = { now + MINUTE }
    }

    // DataStore は同じ JVM の他の試験クラスと共有されるので、設定を残さない
    @After
    fun tearDown() {
        scope.cancel()
        db.close()
        RestoreMarker.consume(app)
        runBlocking { app.settingsDataStore.edit { it.clear() } }
    }

    private fun row(
        id: String,
        at: Long,
        state: AlarmState = AlarmState.PENDING,
        kind: AlarmKind = AlarmKind.TIMER,
        delivery: EventAction = EventAction.ALARM,
        alarmId: Long? = null,
    ) = ScheduledInstanceEntity.of(
        AlarmInstance(
            id = id, triggerAtMillis = at, title = "t", kind = kind, delivery = delivery, standaloneAlarmId = alarmId,
        ),
        state,
    )

    private fun armed(): Map<String?, Long> =
        shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
            .associate { shadowOf(it.operation).savedIntent.data?.lastPathSegment to it.triggerAtMs }

    private fun armedCount() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.size

    private suspend fun state(id: String) = db.scheduledInstances().byId(id)?.state

    @Test
    fun `鳴動待ちの行だけを張り直し、猶予内は今すぐ、猶予を過ぎた行は見逃しにする`() = runBlocking {
        db.scheduledInstances().upsert(
            listOf(
                row("later", now + 2 * HOUR),
                row("soon", now + HOUR),
                row("grace", now - 10 * MINUTE),
                row("old", now - 2 * HOUR),
                row("stopped", now + HOUR, AlarmState.DISMISSED),
                row("ringing", now - 5 * MINUTE, AlarmState.FIRED),
            ),
        )
        assertEquals(3, repository.rearmPending("boot"))
        assertEquals(mapOf("soon" to now + HOUR, "later" to now + 2 * HOUR, "grace" to now + MINUTE), armed())
        assertEquals(AlarmState.MISSED.name, state("old"))
        assertEquals(1, missed)
        assertEquals("行の鳴動時刻は変えない", now - 10 * MINUTE, db.scheduledInstances().byId("grace")!!.triggerAtMillis)
        assertEquals("鳴らし直しは #266 の範囲", AlarmState.FIRED.name, state("ringing"))
        assertNull("再同期の記録に見せない", repository.lastResync())
    }

    @Test
    fun `すべてミュートと OFF のアラームの行は張らず、再同期に任せる`() = runBlocking {
        SettingsRepository(app).setMuteAll(true)
        val on = db.standaloneAlarms().upsert(alarm(enabled = true))
        db.scheduledInstances().upsert(
            listOf(
                row("ev", now + HOUR, kind = AlarmKind.EVENT),
                row("sa", now + HOUR, kind = AlarmKind.STANDALONE, alarmId = on),
                row("ev-notify", now + HOUR, kind = AlarmKind.EVENT, delivery = EventAction.NOTIFY),
                row("timer", now + HOUR),
                row("nf", now + HOUR, kind = AlarmKind.NOTIFICATION),
            ),
        )
        repository.rearmPending("boot")
        assertEquals(setOf("ev-notify", "timer", "nf"), armed().keys)
        assertEquals(AlarmState.PENDING.name, state("ev"))
    }

    @Test
    fun `OFF のアラームと消えたアラームの行は張らない`() = runBlocking {
        val on = db.standaloneAlarms().upsert(alarm(enabled = true))
        val off = db.standaloneAlarms().upsert(alarm(enabled = false))
        db.scheduledInstances().upsert(
            listOf(
                row("on", now + HOUR, kind = AlarmKind.STANDALONE, alarmId = on),
                row("off", now + HOUR, kind = AlarmKind.STANDALONE, alarmId = off),
                row("gone", now + HOUR, kind = AlarmKind.STANDALONE, alarmId = 999),
            ),
        )
        repository.rearmPending("boot")
        assertEquals(setOf("on"), armed().keys)
    }

    @Test
    fun `張り直しの後の再同期で予約は二重にならず、見逃しも 1 回だけ数える`() = runBlocking {
        db.scheduledInstances().upsert(
            listOf(row("soon", now + HOUR), row("later", now + 2 * HOUR), row("old", now - 2 * HOUR)),
        )
        repository.rearmPending("boot")
        val before = armed()
        repository.resync("boot")
        assertEquals(before, armed())
        assertEquals(2, armedCount())
        assertEquals(1, missed)
    }

    @Test
    fun `張り直した行が鳴って止まった後の再同期は、もう一度予約しない`() = runBlocking {
        db.scheduledInstances().upsert(listOf(row("grace", now - 10 * MINUTE), row("live", now - 5 * MINUTE)))
        assertEquals(2, repository.rearmPending("boot"))
        val scheduler = AlarmScheduler(app)
        // 発火した予約は AlarmManager から消える
        listOf("grace", "live").forEach { scheduler.cancel(it); repository.onFired(it) }
        repository.onDismissed("grace")
        repository.resync("boot")
        assertEquals(emptyMap<String?, Long>(), armed())
        assertEquals(AlarmState.DISMISSED.name, state("grace"))
        assertEquals(AlarmState.FIRED.name, state("live"))
        assertEquals("もう一度張り直しても戻らない", 0, repository.rearmPending("boot"))
    }

    @Test
    fun `予約を断られた行は鳴動待ちのまま残し、再同期に任せる`() = runBlocking {
        val denied = AlarmRepository(
            db = db,
            scheduler = object : AlarmScheduler(app) {
                override fun schedule(instance: AlarmInstance) = false
            },
            calendarReader = CalendarContractReader(app),
            settings = SettingsRepository(app),
            hasCalendarPermission = { false },
            appScope = scope,
        )
        db.scheduledInstances().upsert(listOf(row("soon", now + HOUR)))
        assertEquals(0, denied.rearmPending("boot"))
        assertEquals(AlarmState.PENDING.name, state("soon"))
        assertTrue(db.auditLog().latestByAction("EXACT_DENIED")!!.detail.contains("soon"))
    }

    private fun handle(action: String) = BootReceiver.handle(app, action) { _, reason ->
        enqueued += reason to armedCount()
    }

    @Test
    fun `再起動と更新の知らせで、先に張り直してから再同期を頼む`() = runBlocking {
        val actions = listOf(
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, "android.intent.action.QUICKBOOT_POWERON",
        )
        app.container.db.scheduledInstances().upsert(listOf(row("boot-row", now + HOUR)))
        try {
            for (action in actions) {
                AlarmScheduler(app).cancel("boot-row")
                enqueued.clear()
                withTimeout(10_000) { handle(action)!!.join() }
                assertEquals(setOf("boot-row"), armed().keys)
                assertEquals(listOf("boot:$action" to 1), enqueued)
            }
        } finally {
            app.container.db.scheduledInstances().deleteAll()
        }
        assertNull(handle(Intent.ACTION_TIME_CHANGED))
    }

    @Test
    fun `放送で届いた知らせでも張り直し、放送を終える`() = runBlocking {
        app.container.db.scheduledInstances().upsert(listOf(row("boot-row", now + HOUR)))
        val finished = CompletableDeferred<Unit>()
        try {
            app.sendOrderedBroadcast(
                Intent(app, BootReceiver::class.java).setAction(Intent.ACTION_BOOT_COMPLETED), null,
                object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) {
                        finished.complete(Unit)
                    }
                },
                null, 0, null, null,
            )
            withTimeout(10_000) {
                while (!finished.isCompleted) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(20)
                }
            }
            assertEquals(setOf("boot-row"), armed().keys)
        } finally {
            app.container.db.scheduledInstances().deleteAll()
        }
    }

    @Test
    fun `復元の印が残っている間は張り直さず、再同期だけ頼む`() = runBlocking {
        app.container.db.scheduledInstances().upsert(listOf(row("other-phone", now + HOUR)))
        RestoreMarker.mark(app)
        try {
            withTimeout(10_000) { handle(Intent.ACTION_BOOT_COMPLETED)!!.join() }
        } finally {
            app.container.db.scheduledInstances().deleteAll()
        }
        assertEquals(listOf("boot:${Intent.ACTION_BOOT_COMPLETED}" to 0), enqueued)
    }

    @Test
    fun `張り直しが終わらなくても、時間切れで再同期を頼んで終わる`() = runBlocking {
        app.container.db.scheduledInstances().upsert(listOf(row("old", now - 2 * HOUR)))
        app.container.repository.beforeMissedWriteForTest = { awaitCancellation() }
        try {
            withTimeout(20_000) { handle(Intent.ACTION_BOOT_COMPLETED)!!.join() }
        } finally {
            app.container.repository.beforeMissedWriteForTest = null
            app.container.db.scheduledInstances().deleteAll()
        }
        assertEquals(1, enqueued.size)
    }

    @Test
    fun `張り直しが失敗しても再同期を頼む`() = runBlocking {
        app.container.db.scheduledInstances().upsert(listOf(row("old", now - 2 * HOUR)))
        app.container.repository.beforeMissedWriteForTest = { error("DB が読めない") }
        try {
            withTimeout(10_000) { handle(Intent.ACTION_BOOT_COMPLETED)!!.join() }
        } finally {
            app.container.repository.beforeMissedWriteForTest = null
            app.container.db.scheduledInstances().deleteAll()
        }
        assertEquals(1, enqueued.size)
    }

    private fun alarm(enabled: Boolean) = StandaloneAlarmEntity(
        enabled = enabled, hour = 7, minute = 0, daysMask = 127, label = "朝", soundUri = null,
        snoozeMinutes = 5, exceptionsCsv = "",
    )

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
    }
}
