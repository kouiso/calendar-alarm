package jp.calendaralarm.app

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.data.AlarmRepository
import jp.calendaralarm.app.data.NotificationContentStore
import jp.calendaralarm.app.data.SettingsRepository
import jp.calendaralarm.app.data.calendar.CalendarContractReader
import jp.calendaralarm.app.data.db.AppDatabase
import jp.calendaralarm.app.data.db.AuditLogEntity
import jp.calendaralarm.app.data.db.ScheduledInstanceEntity
import jp.calendaralarm.app.data.settingsDataStore
import jp.calendaralarm.app.engine.AlarmScheduler
import jp.calendaralarm.app.shared.model.AlarmInstance
import jp.calendaralarm.app.shared.model.AlarmKind
import jp.calendaralarm.app.shared.model.AlarmState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 通知アラーム (`nf:`) の出し直し (#371)。同じ通知キーの再投稿が、止めた直後・鳴動中・
 * スヌーズ待ちの行を PENDING に戻して鳴らし直さないことを、鎖 (nf:X と nf:X:snz*) の状態ごとに確かめる。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationRepostTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repository: AlarmRepository
    private var now = 1_800_000_000_000L
    private val minute = 60_000L

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        runBlocking { context.settingsDataStore.edit { it.clear() } }
        // Robolectric は同じプロセスで保存を持ち越すので、内容の印を空にする (#384)
        context.getSharedPreferences("notification_alarm_content", Context.MODE_PRIVATE).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        repository = AlarmRepository(
            db = db,
            scheduler = AlarmScheduler(context),
            calendarReader = CalendarContractReader(context),
            settings = SettingsRepository(context),
            hasCalendarPermission = { false },
            appScope = CoroutineScope(Dispatchers.IO),
        )
        repository.nowMillis = { now }
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun inst(id: String, title: String, triggerAt: Long = now) =
        AlarmInstance(id = id, triggerAtMillis = triggerAt, title = title, kind = AlarmKind.NOTIFICATION)

    /** 指定の状態の行を直接置く (経路を通さず、状態だけを作る) */
    private suspend fun seed(id: String, state: AlarmState, title: String = "old", triggerAt: Long = now - 20 * minute) {
        db.scheduledInstances().upsert(listOf(ScheduledInstanceEntity.of(inst(id, title, triggerAt))))
        db.scheduledInstances().setState(id, state.name)
    }

    /** 利用者が止めた時刻の記録 (DISMISS 行) を直接置く */
    private suspend fun seedDismissAudit(id: String, atMillis: Long) {
        db.auditLog().insert(
            AuditLogEntity(atMillis = atMillis, action = "DISMISS", detail = id, instanceId = id, triggerAtMillis = null, title = "old"),
        )
    }

    private suspend fun row(id: String) = db.scheduledInstances().byId(id)

    private suspend fun skipLogs() = db.auditLog().recentByActionsFlow(listOf("NF_REPOST_SKIP"), 50).first()

    private suspend fun newContentLogs() = db.auditLog().recentByActionsFlow(listOf("NF_NEW_CONTENT"), 50).first()

    private suspend fun post(id: String, title: String = "new", contentKey: String? = null) =
        repository.scheduleNotificationAlarm(inst(id, title), contentKey)

    @Test
    fun `1 PENDING の行は何も書かず予約し直さない`() = runBlocking {
        seed("nf:a", AlarmState.PENDING, triggerAt = now + 5 * minute)
        post("nf:a")
        val r = row("nf:a")!!
        assertEquals("old", r.title)
        assertEquals(now + 5 * minute, r.triggerAtMillis)
        assertEquals(AlarmState.PENDING.name, r.state)
    }

    @Test
    fun `1 鳴動中 FIRED の行を PENDING に戻さない`() = runBlocking {
        seed("nf:b", AlarmState.FIRED)
        post("nf:b")
        val r = row("nf:b")!!
        assertEquals(AlarmState.FIRED.name, r.state)
        assertEquals("old", r.title)
    }

    @Test
    fun `1 スヌーズ待ちの子がある SNOOZED の親は鳴らし直さない`() = runBlocking {
        seed("nf:c", AlarmState.SNOOZED)
        seed("nf:c:snz1", AlarmState.PENDING, triggerAt = now + 5 * minute)
        post("nf:c")
        assertEquals(AlarmState.SNOOZED.name, row("nf:c")!!.state)
        assertEquals(AlarmState.PENDING.name, row("nf:c:snz1")!!.state)
        assertEquals(now + 5 * minute, row("nf:c:snz1")!!.triggerAtMillis)
    }

    @Test
    fun `2 止めて10分未満なら鳴らさず記録を1行書く`() = runBlocking {
        seed("nf:d", AlarmState.DISMISSED)
        seedDismissAudit("nf:d", now - 3 * minute)
        post("nf:d")
        assertEquals(AlarmState.DISMISSED.name, row("nf:d")!!.state)
        assertEquals("old", row("nf:d")!!.title)
        assertEquals(1, skipLogs().size)
    }

    @Test
    fun `2 止めて10分ちょうど以上なら新しいアラームとして鳴らす`() = runBlocking {
        seed("nf:e", AlarmState.DISMISSED)
        seedDismissAudit("nf:e", now - AlarmRepository.NOTIFICATION_REPOST_WINDOW_MS)
        post("nf:e")
        val r = row("nf:e")!!
        assertEquals(AlarmState.PENDING.name, r.state)
        assertEquals("new", r.title)
        assertTrue(skipLogs().isEmpty())
    }

    @Test
    fun `2 落とした出し直しは窓を延ばさない`() = runBlocking {
        seed("nf:f", AlarmState.DISMISSED)
        seedDismissAudit("nf:f", now - 9 * minute)
        post("nf:f") // 9 分: 落とす
        assertEquals(AlarmState.DISMISSED.name, row("nf:f")!!.state)
        now += 2 * minute // 止めてから 11 分
        post("nf:f")
        assertEquals(AlarmState.PENDING.name, row("nf:f")!!.state)
    }

    @Test
    fun `2 スヌーズの子だけが止められていても窓で落とす`() = runBlocking {
        seed("nf:g", AlarmState.SNOOZED)
        seed("nf:g:snz1", AlarmState.DISMISSED)
        seedDismissAudit("nf:g:snz1", now - 2 * minute)
        post("nf:g")
        assertEquals(AlarmState.SNOOZED.name, row("nf:g")!!.state)
        assertEquals(1, skipLogs().size)
    }

    @Test
    fun `2 止めた記録が読めない時は鳴動時刻から数える`() = runBlocking {
        seed("nf:h", AlarmState.DISMISSED, triggerAt = now - 4 * minute)
        seed("nf:i", AlarmState.DISMISSED, triggerAt = now - 12 * minute)
        post("nf:h")
        post("nf:i")
        assertEquals(AlarmState.DISMISSED.name, row("nf:h")!!.state)
        assertEquals(AlarmState.PENDING.name, row("nf:i")!!.state)
    }

    @Test
    fun `2 実際の停止の経路で書いた記録でも直後の出し直しを落とす`() = runBlocking {
        seed("nf:j", AlarmState.FIRED)
        repository.onDismissed("nf:j")
        now = System.currentTimeMillis() // 停止の記録は実時計で書かれるので、停止の後の時刻にそろえる
        post("nf:j")
        assertEquals(AlarmState.DISMISSED.name, row("nf:j")!!.state)
        assertEquals("old", row("nf:j")!!.title)
    }

    @Test
    fun `2 端末の時計が止めた後に戻っていても鳴らす`() = runBlocking {
        seed("nf:p", AlarmState.DISMISSED)
        seedDismissAudit("nf:p", now + 30 * minute) // 止めた記録が今より未来
        post("nf:p")
        assertEquals(AlarmState.PENDING.name, row("nf:p")!!.state)
        assertEquals("new", row("nf:p")!!.title)
    }

    @Test
    fun `3 行が無ければ今までどおり鳴らす`() = runBlocking {
        post("nf:k")
        val r = row("nf:k")!!
        assertEquals(AlarmState.PENDING.name, r.state)
        assertEquals("new", r.title)
    }

    @Test
    fun `3 MISSED や子の無い SNOOZED は今までどおり鳴らす`() = runBlocking {
        seed("nf:l", AlarmState.MISSED)
        seed("nf:m", AlarmState.SNOOZED)
        seed("nf:n", AlarmState.CANCELLED)
        seed("nf:o", AlarmState.SKIPPED)
        val ids = listOf("nf:l", "nf:m", "nf:n", "nf:o")
        ids.forEach { post(it) }
        ids.forEach {
            assertEquals(it, AlarmState.PENDING.name, row(it)!!.state)
            assertEquals(it, "new", row(it)!!.title)
        }
    }

    @Test
    fun `別の鎖の行や前方一致だけの id は鎖に入れない`() = runBlocking {
        seed("nf:ab", AlarmState.PENDING)
        post("nf:a")
        assertEquals(AlarmState.PENDING.name, row("nf:a")!!.state)
        assertEquals("new", row("nf:a")!!.title)
    }

    @Test
    fun `2 止めて10分未満でも内容が変わっていれば鳴らす`() = runBlocking {
        post("nf:q", title = "old", contentKey = "A")
        db.scheduledInstances().setState("nf:q", AlarmState.DISMISSED.name)
        seedDismissAudit("nf:q", now - 3 * minute)
        post("nf:q", title = "new", contentKey = "B")
        val r = row("nf:q")!!
        assertEquals(AlarmState.PENDING.name, r.state)
        assertEquals("new", r.title)
        assertTrue(skipLogs().isEmpty())
        assertEquals(1, newContentLogs().size)
    }

    @Test
    fun `2 同じ id を鳴らし直す予約をしたら、前の停止の墓標を外す`() = runBlocking {
        post("nf:tomb", title = "old", contentKey = "A")
        db.scheduledInstances().setState("nf:tomb", AlarmState.DISMISSED.name)
        seedDismissAudit("nf:tomb", now - 3 * minute)
        jp.calendaralarm.app.engine.AlarmService.markDismissed("nf:tomb")
        assertTrue(jp.calendaralarm.app.engine.AlarmService.isDismissed("nf:tomb"))
        post("nf:tomb", title = "new", contentKey = "B")
        assertFalse(jp.calendaralarm.app.engine.AlarmService.isDismissed("nf:tomb"))
    }

    @Test
    fun `2 鳴らし直さなかった時は前の停止の墓標を残す`() = runBlocking {
        post("nf:tomb2", title = "old", contentKey = "A")
        db.scheduledInstances().setState("nf:tomb2", AlarmState.DISMISSED.name)
        seedDismissAudit("nf:tomb2", now - 3 * minute)
        jp.calendaralarm.app.engine.AlarmService.markDismissed("nf:tomb2")
        post("nf:tomb2", title = "same", contentKey = "A")
        assertTrue(jp.calendaralarm.app.engine.AlarmService.isDismissed("nf:tomb2"))
    }

    @Test
    fun `2 止めて10分未満で内容が同じなら鳴らさない`() = runBlocking {
        post("nf:q", title = "old", contentKey = "A")
        db.scheduledInstances().setState("nf:q", AlarmState.DISMISSED.name)
        seedDismissAudit("nf:q", now - 3 * minute)
        post("nf:q", title = "new", contentKey = "A")
        val r = row("nf:q")!!
        assertEquals(AlarmState.DISMISSED.name, r.state)
        assertEquals("old", r.title)
        assertEquals(1, skipLogs().size)
        assertTrue(newContentLogs().isEmpty())
    }

    @Test
    fun `2 印が保存されていない行は内容が違っても今までどおり落とす`() = runBlocking {
        seed("nf:r", AlarmState.DISMISSED)
        seedDismissAudit("nf:r", now - 3 * minute)
        post("nf:r", contentKey = "B")
        assertEquals(AlarmState.DISMISSED.name, row("nf:r")!!.state)
        assertEquals("old", row("nf:r")!!.title)
    }

    @Test
    fun `2 印を渡さない呼び出しは今までどおり落とす`() = runBlocking {
        post("nf:s", title = "old", contentKey = "A")
        db.scheduledInstances().setState("nf:s", AlarmState.DISMISSED.name)
        seedDismissAudit("nf:s", now - 3 * minute)
        post("nf:s")
        assertEquals(AlarmState.DISMISSED.name, row("nf:s")!!.state)
        assertEquals("old", row("nf:s")!!.title)
    }

    @Test
    fun `1 鳴動中は内容が変わっても何も書かない`() = runBlocking {
        post("nf:t", title = "old", contentKey = "A")
        db.scheduledInstances().setState("nf:t", AlarmState.FIRED.name)
        post("nf:t", title = "new", contentKey = "B")
        val r = row("nf:t")!!
        assertEquals(AlarmState.FIRED.name, r.state)
        assertEquals("old", r.title)
        assertTrue(newContentLogs().isEmpty())
    }

    @Test
    fun `2 落とした出し直しは印を書き換えない`() = runBlocking {
        // 保存した印が無い行。印が無ければ内容が違っても落とす
        seed("nf:u", AlarmState.DISMISSED)
        seedDismissAudit("nf:u", now - 3 * minute)
        post("nf:u", title = "second", contentKey = "B") // 落とす
        assertEquals(AlarmState.DISMISSED.name, row("nf:u")!!.state)
        assertNull(NotificationContentStore(context).get("nf:u"))
        // 落とした B を印として書いていたら、ここで C との違いで鳴ってしまう。書いていなければ印が無いので落とす
        post("nf:u", title = "third", contentKey = "C")
        val r = row("nf:u")!!
        assertEquals(AlarmState.DISMISSED.name, r.state)
        assertEquals("old", r.title)
        assertNull(NotificationContentStore(context).get("nf:u"))
        assertTrue(newContentLogs().isEmpty())
        assertEquals(2, skipLogs().size)
    }

    @Test
    fun `2 予約できなかった時は印も新しい内容の記録も残さない`() = runBlocking {
        post("nf:w", title = "old", contentKey = "A")
        db.scheduledInstances().setState("nf:w", AlarmState.DISMISSED.name)
        seedDismissAudit("nf:w", now - 3 * minute)
        // 予約が通らない (USE_EXACT_ALARM の取り下げ等) 状況
        val denied = AlarmRepository(
            db = db,
            scheduler = object : AlarmScheduler(context) {
                override fun schedule(instance: AlarmInstance) = false
            },
            calendarReader = CalendarContractReader(context),
            settings = SettingsRepository(context),
            hasCalendarPermission = { false },
            appScope = CoroutineScope(Dispatchers.IO),
        )
        denied.nowMillis = { now }
        denied.scheduleNotificationAlarm(inst("nf:w", "new"), "B")
        // 印は前に鳴らした時の A のまま。B に書き換わらず、鳴らした事の記録も無い
        assertEquals("A", NotificationContentStore(context).get("nf:w"))
        assertTrue(newContentLogs().isEmpty())
        assertEquals(1, db.auditLog().recentByActionsFlow(listOf("EXACT_DENIED"), 50).first().size)
    }
}
