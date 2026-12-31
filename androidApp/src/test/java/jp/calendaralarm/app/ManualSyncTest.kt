package jp.calendaralarm.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import jp.calendaralarm.app.data.AlarmRepository
import jp.calendaralarm.app.data.EventSwitchTrouble
import jp.calendaralarm.app.data.ManualSyncStatus.Phase
import jp.calendaralarm.app.data.ResyncResult.CalendarRead
import jp.calendaralarm.app.data.SettingsRepository
import jp.calendaralarm.app.data.calendar.CalendarContractReader
import jp.calendaralarm.app.data.db.AppDatabase
import jp.calendaralarm.app.data.settingsDataStore
import jp.calendaralarm.app.engine.AlarmScheduler
import jp.calendaralarm.app.shared.model.AccountSetting
import jp.calendaralarm.app.shared.model.AlarmInstance
import jp.calendaralarm.app.shared.model.AlarmState
import jp.calendaralarm.app.shared.model.EventAction
import jp.calendaralarm.app.shared.model.EventOverride
import kotlin.coroutines.CoroutineContext
import kotlin.time.Clock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import org.robolectric.annotation.Config

/** 手動の取り込み直しの状態と、再同期の結果 (#222) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ManualSyncTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var settings: SettingsRepository
    private lateinit var scope: CoroutineScope
    private lateinit var repository: AlarmRepository
    private val start = Clock.System.now().toEpochMilliseconds() + 3 * 3_600_000L

    /** カレンダー1件 (work@example.com) と、その予定1件だけを返す端末カレンダー */
    private class ManualSyncProvider : ContentProvider() {
        companion object {
            var eventStart = 0L
            /** false = カレンダー一覧だけ空で返す (一覧の読み取り失敗) */
            var calendarsReadable = true
        }
        override fun onCreate() = true
        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?,
        ): Cursor {
            val path = uri.path.orEmpty()
            val row: Map<String, Any?>? = when {
                path.contains("instances") -> mapOf(
                    CalendarContract.Instances.EVENT_ID to 1L,
                    CalendarContract.Instances.CALENDAR_ID to 1L,
                    CalendarContract.Instances.TITLE to "会議",
                    CalendarContract.Instances.DESCRIPTION to "",
                    CalendarContract.Instances.EVENT_LOCATION to "",
                    CalendarContract.Instances.BEGIN to eventStart,
                    CalendarContract.Instances.END to eventStart + 3_600_000L,
                    CalendarContract.Instances.ALL_DAY to 0,
                    CalendarContract.Instances.SELF_ATTENDEE_STATUS to CalendarContract.Attendees.ATTENDEE_STATUS_NONE,
                    CalendarContract.Instances.ORGANIZER to null,
                    CalendarContract.Instances.AVAILABILITY to CalendarContract.Events.AVAILABILITY_BUSY,
                )
                path.contains("calendars") && calendarsReadable -> mapOf(
                    CalendarContract.Calendars._ID to 1L,
                    CalendarContract.Calendars.CALENDAR_DISPLAY_NAME to "仕事",
                    CalendarContract.Calendars.ACCOUNT_NAME to "work@example.com",
                    CalendarContract.Calendars.CALENDAR_COLOR to 0,
                    CalendarContract.Calendars.IS_PRIMARY to 1,
                    CalendarContract.Calendars.VISIBLE to 1,
                )
                else -> null
            }
            val cols = (projection ?: emptyArray()).map { it }.toTypedArray()
            val c = MatrixCursor(cols)
            row?.let { r -> c.addRow(cols.map { r[it] }.toTypedArray()) }
            return c
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        runBlocking { context.settingsDataStore.edit { it.clear() } }
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        settings = SettingsRepository(context)
        ManualSyncProvider.eventStart = start
        ManualSyncProvider.calendarsReadable = true
        Robolectric.buildContentProvider(ManualSyncProvider::class.java).create(CalendarContract.AUTHORITY)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        repository = repository()
    }

    // DataStore は同じ JVM の他の試験クラスと共有されるので、設定を残さない
    @After
    fun tearDown() {
        // WHY: 裏の再同期が記録を書いている途中で DB を閉じると、関係の無い試験が失敗する
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        db.close()
        runBlocking { context.settingsDataStore.edit { it.clear() } }
    }

    private fun repository(permission: Boolean = true, scheduler: AlarmScheduler = AlarmScheduler(context), appScope: CoroutineScope = scope) = AlarmRepository(
        db = db,
        scheduler = scheduler,
        calendarReader = CalendarContractReader(context),
        settings = settings,
        hasCalendarPermission = { permission },
        appScope = appScope,
    )

    private suspend fun finished(repo: AlarmRepository = repository) =
        withTimeout(10_000) { repo.manualSync.first { it.phase != Phase.IDLE && it.phase != Phase.RUNNING } }

    private suspend fun pendingEvents() =
        db.scheduledInstances().all().filter { it.state == AlarmState.PENDING.name && it.id.startsWith("ev:") }

    @Test
    fun `取り込み直しは走っている間 RUNNING で、終わると DONE と時刻が入る`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        repository.afterResyncReadForTest = { gate.await() }
        assertEquals(Phase.IDLE, repository.manualSync.value.phase)
        assertTrue(repository.requestManualSync())
        assertEquals(Phase.RUNNING, repository.manualSync.value.phase)
        assertNull(repository.manualSync.value.finishedAtMillis)
        gate.complete(Unit)
        val status = finished()
        assertEquals(Phase.DONE, status.phase)
        assertTrue("予約が増えた回", status.changed)
        assertNotNull(status.finishedAtMillis)
    }

    @Test
    fun `走っている最中の2回目は受け付けず、再同期は1回だけ`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        repository.afterResyncReadForTest = { gate.await() }
        assertTrue(repository.requestManualSync())
        assertFalse(repository.requestManualSync())
        gate.complete(Unit)
        finished()
        val manual = db.auditLog().recentList(100).filter { it.action == "RESYNC" && "reason=manual " in it.detail }
        assertEquals(1, manual.size)
        assertTrue("終わった後は、また押せる", repository.requestManualSync())
    }

    @Test
    fun `すぐ終わっても、走っている印は400ミリ秒より短くならない`() = runBlocking {
        val began = System.nanoTime()
        repository.requestManualSync()
        finished()
        assertTrue((System.nanoTime() - began) / 1_000_000 >= 400)
    }

    @Test
    fun `カレンダーの権限が無い時は NO_CALENDAR_PERMISSION`() = runBlocking {
        val repo = repository(permission = false)
        repo.requestManualSync()
        assertEquals(Phase.NO_CALENDAR_PERMISSION, finished(repo).phase)
    }

    @Test
    fun `カレンダーを読めなかった時は CALENDAR_UNREADABLE で、前の予約は残る`() = runBlocking {
        settings.setAccountSetting("work@example.com", AccountSetting(minutesBefore = 15))
        repository.resync("first")
        val before = pendingEvents().map { it.id }
        assertEquals(1, before.size)
        ManualSyncProvider.calendarsReadable = false
        repository.requestManualSync()
        assertEquals(Phase.CALENDAR_UNREADABLE, finished().phase)
        assertEquals(before, pendingEvents().map { it.id })
    }

    @Test
    fun `再同期が例外で終わった時も FAILED になり、もう一度押せる`() = runBlocking {
        repository.afterResyncReadForTest = { error("database is down") }
        repository.requestManualSync()
        assertEquals(Phase.FAILED, finished().phase)
        assertEquals("理由が記録に残る", "manual resync: IllegalStateException", db.auditLog().latestByAction("ERROR")?.detail)
        repository.afterResyncReadForTest = null
        assertTrue(repository.requestManualSync())
        assertEquals(Phase.DONE, withTimeout(10_000) { repository.manualSync.first { it.phase == Phase.DONE } }.phase)
    }

    @Test
    fun `途中で打ち切られた回は、失敗と知らせず記録にも残さない`() = runBlocking {
        val held = CompletableDeferred<Unit>()
        repository.afterResyncReadForTest = {
            held.complete(Unit)
            awaitCancellation()
        }
        repository.requestManualSync()
        held.await()
        // NOTE: 印を出しておく400ミリ秒を過ぎてから打ち切る。前だと、その待ちが打ち切りを拾って違いが出ない
        delay(500)
        scope.coroutineContext.job.cancelAndJoin()
        assertEquals(Phase.RUNNING, repository.manualSync.value.phase)
        assertNull(db.auditLog().latestByAction("ERROR"))
    }

    @Test
    fun `別の行のスイッチは並んで保存され、同じ行の2回目は前の回が終わるまで受け付けない`() = runBlocking {
        val item = repository.upcomingEvents().first()
        val other = item.copy(event = item.event.copy(id = "2"))
        val hold = CompletableDeferred<Unit>()
        repository.afterResyncReadForTest = { hold.await() }
        repository.requestEventSwitch(item, on = false)
        repository.requestEventSwitch(other, on = false)
        repository.requestEventSwitch(item, on = true)
        assertEquals(listOf(false, false), repository.eventSwitches.value.rows.values.map { it.on })
        hold.complete(Unit)
        val done = withTimeout(10_000) { repository.eventSwitches.first { it.finished == 2 } }
        assertEquals(setOf(item.event.instanceKey, other.event.instanceKey), db.eventOverrides().all().filter { it.action == "MUTE" }.map { it.instanceKey }.toSet())
        assertTrue(done.rows.values.none { it.saving })
        assertEquals("切った予定の予約", 0, pendingEvents().size)
    }

    @Test
    fun `詳細で続けて選んだ時は、後の値が保存され、前の回の終わりで待ちが解けない`() = runBlocking {
        val item = repository.upcomingEvents().first()
        val holds = List(2) { CompletableDeferred<Unit>() }
        val turn = AtomicInteger()
        repository.afterResyncReadForTest = { holds[turn.getAndIncrement()].await() }
        repository.requestEventOverride(item, EventOverride(action = EventAction.MUTE))
        // NOTE: 前の回が先に再同期の順番を取ってから選び直す
        withTimeout(10_000) { while (turn.get() == 0) delay(10) }
        repository.requestEventOverride(item, EventOverride(action = EventAction.NOTIFY))
        holds[0].complete(Unit)
        val half = withTimeout(10_000) { repository.eventSwitches.first { it.finished == 1 } }
        assertEquals("後の回はまだ走っている", true, half.rows.values.single().saving)
        assertEquals(true, half.rows.values.single().on)
        holds[1].complete(Unit)
        withTimeout(10_000) { repository.eventSwitches.first { it.finished == 2 } }
        assertEquals("NOTIFY", db.eventOverrides().all().single().action)
        assertFalse(repository.eventSwitches.value.rows.values.single().saving)
    }

    @Test
    fun `同じ項目を続けて選んだ時は、押した順に保存されて最後の値が残る`() = runBlocking {
        val item = repository.upcomingEvents().first()
        // NOTE: 最初に頼まれた仕事だけ遅れて始める。始まった順に保存する作りだと、前の値が後から上書きする
        val first = AtomicBoolean(true)
        val late = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                val wait = if (first.getAndSet(false)) 300L else 0L
                scope.launch {
                    delay(wait)
                    block.run()
                }
            }
        }
        val repo = repository(appScope = CoroutineScope(scope.coroutineContext + late))
        repo.requestEventOverride(item, EventOverride(minutesBefore = 10))
        repo.requestEventOverride(item, EventOverride(minutesBefore = 30))
        withTimeout(10_000) { repo.eventSwitches.first { it.finished == 2 } }
        assertEquals(30, db.eventOverrides().all().single().minutesBefore)
    }

    @Test
    fun `前の選択を保存できなかった時は、後の選択が済んでいても知らせる`() = runBlocking {
        val item = repository.upcomingEvents().first()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER refuse BEFORE INSERT ON event_overrides WHEN NEW.minutesBefore = 30 AND NEW.`action` IS NULL " +
                "BEGIN SELECT RAISE(ABORT, 'disk is full'); END",
        )
        repository.requestEventOverride(item, EventOverride(minutesBefore = 30))
        repository.requestEventOverride(item, EventOverride(action = EventAction.NOTIFY))
        val done = withTimeout(10_000) { repository.eventSwitches.first { it.finished == 2 } }
        assertEquals(EventSwitchTrouble.NOT_SAVED, repository.eventSwitchNotices.value.single().trouble)
        assertEquals("画面の値は DB と同じ", EventOverride(action = EventAction.NOTIFY), done.rows.values.single().override)
    }

    @Test
    fun `順番を待つ間に自動の再同期が予約を変えた回も changed`() = runBlocking {
        val hold = CompletableDeferred<Unit>()
        val reached = CompletableDeferred<Unit>()
        repository.afterResyncReadForTest = {
            reached.complete(Unit)
            hold.await()
        }
        val automatic = scope.launch { repository.resync("automatic") }
        reached.await()
        repository.requestManualSync()
        hold.complete(Unit)
        automatic.join()
        assertTrue(finished().changed)
        repository.requestManualSync()
        assertFalse("何も変わらない回", finished().changed)
    }

    @Test
    fun `鳴らさないの後に分だけ選んでも、鳴る事にはならない`() = runBlocking {
        val item = repository.upcomingEvents().first()
        repository.requestEventOverride(item, EventOverride(action = EventAction.MUTE))
        repository.requestEventOverride(item, EventOverride(minutesBefore = 10))
        val row = withTimeout(10_000) { repository.eventSwitches.first { it.finished == 2 } }.rows.values.single()
        assertFalse(row.on)
        assertEquals(EventOverride(action = EventAction.MUTE, minutesBefore = 10), row.override)
        assertEquals(0, pendingEvents().size)
    }

    @Test
    fun `一覧を読んでいる間に押し直した行は、読み終わっても忘れない`() = runBlocking {
        val item = repository.upcomingEvents().first()
        repository.requestEventSwitch(item, on = false)
        val old = withTimeout(10_000) { repository.eventSwitches.first { it.finished == 1 } }.rows
        val hold = CompletableDeferred<Unit>()
        repository.afterResyncReadForTest = { hold.await() }
        repository.requestEventSwitch(item, on = true)
        repository.forgetSavedSwitches(old)
        assertEquals(true, repository.eventSwitches.value.rows[item.event.instanceKey]?.on)
        hold.complete(Unit)
        val saved = withTimeout(10_000) { repository.eventSwitches.first { it.finished == 2 } }.rows
        repository.forgetSavedSwitches(saved)
        assertTrue(repository.eventSwitches.value.rows.isEmpty())
    }

    @Test
    fun `resync は予約を足した時に changed を返す`() = runBlocking {
        val first = repository.resync("first")
        assertEquals(CalendarRead.OK, first.calendar)
        assertEquals(1, first.added)
        assertTrue(first.changed)
        assertFalse(repository.resync("second").changed)
    }

    @Test
    fun `予約を断られた分は、足した数に入れない`() = runBlocking {
        val refusing = object : AlarmScheduler(context) {
            override fun schedule(instance: AlarmInstance) = false
        }
        val denied = repository(scheduler = refusing).resync("denied")
        assertEquals(0, denied.added)
        assertEquals(1, denied.refusedIds.size)
        assertFalse(denied.changed)
    }
}
