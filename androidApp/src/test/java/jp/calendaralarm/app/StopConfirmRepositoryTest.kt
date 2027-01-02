package jp.calendaralarm.app

import android.app.AlarmManager
import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.data.AlarmRepository
import jp.calendaralarm.app.data.SettingsRepository
import jp.calendaralarm.app.data.StopConfirmStore
import jp.calendaralarm.app.data.calendar.CalendarContractReader
import jp.calendaralarm.app.data.db.AppDatabase
import jp.calendaralarm.app.data.db.ScheduledInstanceEntity
import jp.calendaralarm.app.data.settingsDataStore
import jp.calendaralarm.app.engine.AlarmScheduler
import jp.calendaralarm.app.engine.StopConfirmNotice
import jp.calendaralarm.app.engine.StopConfirmPolicy
import jp.calendaralarm.app.shared.model.AlarmInstance
import jp.calendaralarm.app.shared.model.AlarmKind
import jp.calendaralarm.app.shared.model.AlarmState
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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

/**
 * 予定のアラームを止めた後の確認と鳴り直し (#483)。止めた時に鳴り直しの子を予約し、
 * 「確認した」で取り消し、上限・設定・鳴動の種類で付けないことを確かめる。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StopConfirmRepositoryTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repository: AlarmRepository
    private lateinit var settings: SettingsRepository
    private val armed = mutableListOf<StopConfirmNotice>()
    private val cleared = mutableListOf<String>()
    private val minute = 60_000L
    private var calendarPermission = false

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        runBlocking { context.settingsDataStore.edit { it.clear() } }
        context.getSharedPreferences(StopConfirmStore.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        settings = SettingsRepository(context)
        repository = AlarmRepository(
            db = db,
            scheduler = AlarmScheduler(context),
            calendarReader = CalendarContractReader(context),
            settings = settings,
            hasCalendarPermission = { calendarPermission },
            appScope = CoroutineScope(Dispatchers.IO),
            onStopConfirmArmed = { armed += it },
            onStopConfirmCleared = { cleared += it },
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private val now get() = System.currentTimeMillis()

    /** 鳴っている (FIRED) 鳴動の行を 1 つ作る */
    private suspend fun ringing(
        id: String,
        kind: AlarmKind = AlarmKind.EVENT,
        eventStart: Long? = now + 5 * minute,
        minutesBefore: Int = 5,
        eventId: String? = null,
    ): AlarmInstance {
        val inst = AlarmInstance(
            id = id, triggerAtMillis = now - 1000, title = "朝会",
            kind = kind, eventStartMillis = eventStart, minutesBefore = minutesBefore,
            eventId = eventId,
        )
        db.scheduledInstances().upsert(listOf(ScheduledInstanceEntity.of(inst)))
        repository.setState(id, AlarmState.FIRED)
        return inst
    }

    private suspend fun children(id: String) =
        db.scheduledInstances().all().filter { it.id.startsWith("$id:snz") }

    @Test
    fun `開始5分前の予定のアラームを止めると、2分後の鳴り直しを予約して知らせる`() = runBlocking {
        val inst = ringing("ev:k:b5")
        val before = now
        repository.onDismissed(inst.id)

        assertEquals(AlarmState.DISMISSED.name, db.scheduledInstances().byId(inst.id)?.state)
        val kids = children(inst.id)
        assertEquals(listOf(AlarmState.PENDING.name), kids.map { it.state })
        val at = kids.single().triggerAtMillis
        assertTrue("鳴り直しは約2分後: $at", at - before in (2 * minute - 5_000)..(2 * minute + 5_000))
        assertEquals("ev:k:b5", armed.single().rootId)
        assertEquals("朝会", armed.single().title)
        assertEquals(1, armed.single().rerings)
    }

    @Test
    fun `確認したら鳴り直しを取り消し、通知を消す`() = runBlocking {
        val inst = ringing("ev:k:b5")
        repository.onDismissed(inst.id)
        repository.onStopConfirmed("ev:k:b5")

        assertEquals(listOf(AlarmState.CANCELLED.name), children(inst.id).map { it.state })
        assertEquals(listOf("ev:k:b5"), cleared)
        assertNull(repository.pendingStopConfirmNotice("ev:k:b5"))
    }

    @Test
    fun `鳴り直しが鳴っている間に確認したら、その鳴動を止めてももう鳴り直さない`() = runBlocking {
        val inst = ringing("ev:k:b5")
        repository.onDismissed(inst.id)
        val child = children(inst.id).single().id
        repository.onFired(child)
        assertNull("鳴り始めた後は確認を待っていない", repository.pendingStopConfirmNotice("ev:k:b5"))
        repository.onStopConfirmed("ev:k:b5")
        repository.onDismissed(child)
        assertTrue(children(child).isEmpty())
        assertEquals(1, armed.size)
    }

    @Test
    fun `設定を切ると、予約したままの鳴り直しを取り消す`() = runBlocking {
        val inst = ringing("ev:k:b5")
        repository.onDismissed(inst.id)
        settings.setConfirmAfterStop(false)
        repository.cancelStopConfirms()
        assertEquals(listOf(AlarmState.CANCELLED.name), children(inst.id).map { it.state })
        assertEquals(listOf("ev:k:b5"), cleared)
    }

    @Test
    fun `20分前の知らせを開始の14分前に止めても付けない`() = runBlocking {
        val inst = ringing("ev:k:b20", eventStart = now + 14 * minute, minutesBefore = 20)
        repository.onDismissed(inst.id)
        assertTrue(children(inst.id).isEmpty())
        assertTrue(armed.isEmpty())
    }

    @Test
    fun `鳴り直しを止め続けても上限の回数で終わる`() = runBlocking {
        ringing("ev:k:b5")
        var current = "ev:k:b5"
        repeat(StopConfirmPolicy.MAX_RERINGS) {
            repository.onDismissed(current)
            current = children(current).single().id
            repository.setState(current, AlarmState.FIRED)
        }
        // 上限の回数だけ鳴り直した後の停止では、もう鳴り直さない
        repository.onDismissed(current)
        assertTrue(children(current).isEmpty())
        assertEquals(StopConfirmPolicy.MAX_RERINGS, armed.size)
        assertEquals(listOf("ev:k:b5"), cleared)
    }

    @Test
    fun `設定がオフなら鳴り直さない`() = runBlocking {
        settings.setConfirmAfterStop(false)
        val inst = ringing("ev:k:b5")
        repository.onDismissed(inst.id)
        assertTrue(children(inst.id).isEmpty())
        assertTrue(armed.isEmpty())
    }

    @Test
    fun `目覚ましのアラームと、開始が遠い予定の知らせには付けない`() = runBlocking {
        val alarm = ringing("sa:1:2026-12-21:0630", kind = AlarmKind.STANDALONE, eventStart = null)
        repository.onDismissed(alarm.id)
        val early = ringing("ev:k:b30", eventStart = now + 30 * minute)
        repository.onDismissed(early.id)
        assertTrue(children(alarm.id).isEmpty())
        assertTrue(children(early.id).isEmpty())
        assertTrue(armed.isEmpty())
    }

    @Test
    fun `鳴る前に取り消した予約への停止では付けない`() = runBlocking {
        val inst = ringing("ev:k:b5")
        repository.setState(inst.id, AlarmState.PENDING)
        repository.onDismissed(inst.id)
        assertTrue(children(inst.id).isEmpty())
    }

    @Test
    fun `親の予定が削除されていたら、止めても鳴り直しを付けない`() = runBlocking {
        calendarPermission = true
        repository.eventInstanceExists = { false }
        val inst = ringing("ev:k:b5", eventId = "1:2:3")
        repository.onDismissed(inst.id)
        assertTrue("予約のまま残る鳴り直しが無いこと", children(inst.id).none { it.state == AlarmState.PENDING.name })
        assertTrue("OS の予約も残さないこと", shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms.isEmpty())
        assertTrue(armed.isEmpty())
        assertNull(repository.pendingStopConfirmNotice("ev:k:b5"))
    }

    @Test
    fun `カレンダーが応答しない時は、停止を待たせず、上限の時間で鳴り直しを付ける`() = runBlocking {
        calendarPermission = true
        val asked = CountDownLatch(1)
        val release = CountDownLatch(1)
        // WHY: 本物の読み取りは途中で打ち切れない。delay だと打ち切れてしまい、待ち続ける壊れ方を見つけられない
        repository.eventInstanceExists = { asked.countDown(); release.await(20, TimeUnit.SECONDS); false }
        try {
            val inst = ringing("ev:k:b5", eventId = "1:2:3")
            val other = ringing("tm:other", kind = AlarmKind.TIMER, eventStart = null)
            val began = System.nanoTime()
            val stopping = launch(Dispatchers.IO) { repository.onDismissed(inst.id) }
            assertTrue("カレンダーに聞くこと", asked.await(5, TimeUnit.SECONDS))
            assertEquals("答えを待つ間に停止は書き終わっている", AlarmState.DISMISSED.name, db.scheduledInstances().byId(inst.id)?.state)
            repository.onDismissed(other.id)
            assertTrue("別の鳴動の停止を待たせないこと", stopping.isActive)
            stopping.join()
            val tookMs = (System.nanoTime() - began) / 1_000_000
            assertTrue("上限で諦めること: ${tookMs}ms", tookMs < 10_000)
            assertEquals(listOf(AlarmState.PENDING.name), children(inst.id).map { it.state })
            assertEquals(1, armed.size)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `親の予定の存続が読めない時は、今までどおり鳴り直しを付ける`() = runBlocking {
        calendarPermission = true
        repository.eventInstanceExists = { null }
        val inst = ringing("ev:k:b5", eventId = "1:2:3")
        repository.onDismissed(inst.id)
        assertEquals(1, children(inst.id).size)
        assertEquals(1, armed.size)
    }

    @Test
    fun `鳴り直しの予約後に親の予定が削除されたら、鳴る直前の確認で取り消す`() = runBlocking {
        calendarPermission = true
        repository.eventInstanceExists = { true }
        val inst = ringing("ev:k:b5", eventId = "1:2:3")
        repository.onDismissed(inst.id)
        val child = children(inst.id).single()
        repository.eventInstanceExists = { false }
        val childInstance = db.scheduledInstances().byId(child.id)?.toInstance()!!
        assertTrue(repository.cancelChildWhoseEventDeleted(childInstance))
        assertEquals(AlarmState.CANCELLED.name, db.scheduledInstances().byId(child.id)?.state)
        assertNull(repository.pendingStopConfirmNotice("ev:k:b5"))
        assertEquals(listOf("ev:k:b5"), cleared)
    }

    @Test
    fun `鳴り直しが鳴り始めたら確認の通知を消す`() = runBlocking {
        val inst = ringing("ev:k:b5")
        repository.onDismissed(inst.id)
        val child = children(inst.id).single().id
        repository.onFired(child)
        assertEquals(listOf("ev:k:b5"), cleared)
    }
}
