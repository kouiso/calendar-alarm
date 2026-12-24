package com.calendaralarm

import android.app.AlarmManager
import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.data.AlarmRepository
import com.calendaralarm.data.SettingsRepository
import com.calendaralarm.data.calendar.CalendarContractReader
import com.calendaralarm.data.db.AppDatabase
import com.calendaralarm.data.db.ScheduledInstanceEntity
import com.calendaralarm.data.settingsDataStore
import com.calendaralarm.engine.AlarmScheduler
import com.calendaralarm.shared.model.AlarmInstance
import com.calendaralarm.shared.model.AlarmKind
import com.calendaralarm.shared.model.AlarmState
import com.calendaralarm.shared.model.RepeatMode
import com.calendaralarm.shared.model.StandaloneAlarm
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours

/** 時刻のアラームの保存と、過ぎた回の整理・再同期・画面を閉じる操作との重なり (#356) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StandaloneSaveTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope
    private val now = System.currentTimeMillis()
    private val missed = mutableListOf<Int>()
    private val changed = AtomicInteger()

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        runBlocking { context.settingsDataStore.edit { it.clear() } }
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    // DataStore は同じ JVM の他の試験クラスと共有されるので、設定を残さない
    @After
    fun tearDown() {
        scope.cancel()
        db.close()
        runBlocking { context.settingsDataStore.edit { it.clear() } }
    }

    /** [onExpand] は、再同期がアラームを読み終えてから予約を書くまでの間に呼ばれる */
    private fun repository(
        onMissed: suspend (Int) -> Unit = { synchronized(missed) { missed += it } },
        onScheduleChanged: suspend () -> Unit = { changed.incrementAndGet() },
        restoreGate: CompletableDeferred<Unit>? = null,
        onExpand: suspend () -> Unit = {},
    ) = AlarmRepository(
        db = db,
        scheduler = AlarmScheduler(context),
        calendarReader = CalendarContractReader(context),
        settings = SettingsRepository(context),
        hasCalendarPermission = { runBlocking { onExpand() }; false },
        appScope = scope,
        onScheduleChanged = onScheduleChanged,
        onMissed = onMissed,
        restoreGate = restoreGate,
    )

    /** 今から [hours] 時間後に鳴る1回のみのアラーム */
    private fun once(hours: Int, id: Long = 0, enabled: Boolean = true): StandaloneAlarm {
        val at = (Clock.System.now() + hours.hours).toLocalDateTime(TimeZone.currentSystemDefault())
        return StandaloneAlarm(
            id = id, enabled = enabled, hour = at.hour, minute = at.minute, repeatMode = RepeatMode.ONCE,
        )
    }

    /** 保存済みのアラームに、[ageMillis] 前に鳴るはずだった鳴動待ちの行だけを残す */
    private suspend fun savedWithOldRow(alarm: StandaloneAlarm, ageMillis: Long = 2 * HOUR): Long {
        val id = repository().upsertStandaloneAlarm(alarm)
        db.scheduledInstances().deleteAll()
        db.scheduledInstances().upsert(listOf(oldRow("old-$id", id, ageMillis)))
        withTimeout(10_000) { while (changed.get() == 0) delay(10) }
        changed.set(0)
        return id
    }

    private fun oldRow(id: String, alarmId: Long?, ageMillis: Long = 2 * HOUR) = ScheduledInstanceEntity.of(
        AlarmInstance(
            id = id, triggerAtMillis = now - ageMillis, title = "t",
            kind = if (alarmId == null) AlarmKind.EVENT else AlarmKind.STANDALONE, standaloneAlarmId = alarmId,
        ),
        AlarmState.PENDING,
    )

    private suspend fun enabled(id: Long) = db.standaloneAlarms().byId(id)?.enabled

    private suspend fun state(id: String) = db.scheduledInstances().byId(id)?.state

    private fun missedCalls(): List<Int> = synchronized(missed) { missed.toList() }

    private suspend fun awaitMissed(): List<Int> {
        withTimeoutOrNull(5_000) { while (missedCalls().isEmpty()) delay(10) }
        return missedCalls()
    }

    /** OS に予約されている鳴動の「時:分」 */
    private fun armedTimes(): Set<String?> =
        shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms
            .map { shadowOf(it.operation).savedIntent.data?.lastPathSegment?.substringAfterLast(':') }.toSet()

    private fun hhmm(alarm: StandaloneAlarm) = "%02d%02d".format(alarm.hour, alarm.minute)

    @Test
    fun `過ぎた回が残る1回のみのアラームを保存し直しても OFF にならず、次の回を予約して見逃しを1回だけ知らせる`() = runBlocking {
        val id = savedWithOldRow(once(3))
        val repository = repository()
        val edited = once(5, id)
        repository.upsertStandaloneAlarm(edited)
        assertEquals(true, enabled(id))
        assertNotNull(repository.nextStandaloneTriggerAt(id))
        assertTrue(hhmm(edited) in armedTimes())
        repository.resync("later")
        assertEquals(true, enabled(id))
        assertEquals(listOf(1), awaitMissed())
        assertEquals("old-$id", db.auditLog().latestByAction("MISS")?.instanceId)
    }

    @Test
    fun `OFF だった1回のみのアラームを ON に戻しても、過ぎた回の整理で OFF にならない`() = runBlocking {
        val id = savedWithOldRow(once(3, enabled = false))
        val repository = repository()
        repository.upsertStandaloneAlarm(once(3, id))
        assertEquals(true, enabled(id))
        assertNotNull(repository.nextStandaloneTriggerAt(id))
    }

    @Test
    fun `過ぎたかどうかは保存した時の時計だけで決め、後の再同期の時計で見逃しにしない`() = runBlocking {
        val id = savedWithOldRow(once(3), ageMillis = HOUR + 5 * MINUTE)
        val repository = repository()
        repository.nowMillis = { now - 5 * MINUTE }
        repository.upsertStandaloneAlarm(once(5, id))
        assertEquals(true, enabled(id))
        assertEquals("ちょうど 60 分前の回はまだ見逃しではない", AlarmState.CANCELLED.name, state("old-$id"))
        assertEquals(emptyList<Int>(), missedCalls())
    }

    private suspend fun assertNewerSaveWins(first: suspend AlarmRepository.(StandaloneAlarm) -> Unit) {
        val old = once(3)
        val id = repository().upsertStandaloneAlarm(old)
        AlarmScheduler(context).let { s -> db.scheduledInstances().all().forEach { s.cancel(it.id) } }
        db.scheduledInstances().deleteAll()
        val reached = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val firstCall = AtomicBoolean(true)
        val repository = repository(onExpand = {
            if (firstCall.getAndSet(false)) {
                reached.complete(Unit)
                resume.await()
            }
        })
        val newer = once(5, id)
        val older = scope.launch { repository.first(old.copy(id = id)) }
        withTimeout(10_000) { reached.await() }
        val save = scope.launch { repository.upsertStandaloneAlarm(newer) }
        withTimeout(10_000) { while (db.standaloneAlarms().byId(id)?.hour != newer.hour) delay(10) }
        // 直列でなければ、この間に新しい保存の予約まで終わり、後から古い予約が上書きする
        withTimeoutOrNull(1_000) { save.join() }
        resume.complete(Unit)
        withTimeout(10_000) { joinAll(older, save) }
        assertEquals(setOf(hhmm(newer)), armedTimes())
        assertEquals(1, db.scheduledInstances().pending().size)
    }

    @Test
    fun `古い時刻を読んだ再同期が後から書いても、新しい保存の時刻だけを予約する`() = runBlocking {
        assertNewerSaveWins { resync("in flight") }
    }

    @Test
    fun `続けて保存した時は、後の保存の時刻だけを予約する`() = runBlocking {
        assertNewerSaveWins { upsertStandaloneAlarm(it) }
    }

    @Test
    fun `保存の後の再同期が失敗しても、見逃しの知らせとウィジェットの更新を1回ずつ頼み、失敗を記録する`() = runBlocking {
        val id = savedWithOldRow(once(3))
        val repository = repository(onExpand = { error("読めない") })
        assertTrue(runCatching { repository.upsertStandaloneAlarm(once(5, id)) }.exceptionOrNull() is IllegalStateException)
        withTimeout(10_000) { while (changed.get() == 0) delay(10) }
        assertEquals(listOf(1), missedCalls())
        assertEquals(1, changed.get())
        assertEquals(true, enabled(id))
        assertTrue(db.auditLog().latestByAction("ERROR")!!.detail.contains("IllegalStateException"))
    }

    @Test
    fun `見逃しの知らせとウィジェットの更新が終わらなくても、保存と予約は終わる`() = runBlocking {
        val id = savedWithOldRow(once(3))
        val notifying = CompletableDeferred<Unit>()
        val repository = repository(
            onMissed = { notifying.complete(Unit); awaitCancellation() },
            onScheduleChanged = { awaitCancellation() },
        )
        withTimeout(10_000) {
            repository.upsertStandaloneAlarm(once(5, id))
            notifying.await()
        }
        assertNotNull(repository.nextStandaloneTriggerAt(id))
    }

    @Test
    fun `復元の後始末が済むまで保存を待ち、別の端末の過ぎた行を見逃しと数えない`() = runBlocking {
        db.scheduledInstances().upsert(listOf(oldRow("other-phone", null)))
        val gate = CompletableDeferred<Unit>()
        val repository = repository(restoreGate = gate)
        val save = scope.async { repository.upsertStandaloneAlarm(once(5)) }
        withTimeoutOrNull(1_000) { save.join() }
        db.scheduledInstances().deleteAll()
        gate.complete(Unit)
        val id = withTimeout(10_000) { save.await() }
        assertNotNull(repository.nextStandaloneTriggerAt(id))
        assertEquals(null, db.auditLog().latestByAction("MISS"))
        assertEquals(emptyList<Int>(), missedCalls())
    }

    /** 保存を DB に書いた後、予約する前で止め、その間に呼び出し側を打ち切る。予約は [resume] で先へ進む */
    private suspend fun cancelMidSave(alarm: StandaloneAlarm, afterResume: () -> Unit = {}): CompletableDeferred<Unit> {
        val reached = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val repository = repository(onExpand = { reached.complete(Unit); resume.await(); afterResume() })
        val screen = scope.launch { repository.upsertStandaloneAlarm(alarm) }
        withTimeout(10_000) {
            reached.await()
            assertEquals("DB には保存済み", alarm.hour, db.standaloneAlarms().byId(alarm.id)?.hour)
            assertEquals("まだ予約していない", emptySet<String?>(), armedTimes())
            val closing = scope.async { screen.cancelAndJoin() }
            // 打ち切りが予約の途中を通り抜けるまで待てない作りでも、ここで止まり続けない
            withTimeoutOrNull(1_000) { closing.await() }
        }
        return resume
    }

    private suspend fun savedWithoutBooking(): Long {
        val id = repository().upsertStandaloneAlarm(once(3, enabled = false))
        assertEquals(emptySet<String?>(), armedTimes())
        return id
    }

    @Test
    fun `保存を書いた後に画面を閉じても、新しい時刻を予約する`() = runBlocking {
        val alarm = once(5, savedWithoutBooking())
        cancelMidSave(alarm).complete(Unit)
        withTimeoutOrNull(5_000) { while (armedTimes().isEmpty()) delay(10) }
        assertEquals(setOf(hhmm(alarm)), armedTimes())
    }

    @Test
    fun `画面を閉じた後に予約が失敗したら、鳴動ログに残す`() = runBlocking {
        val alarm = once(5, savedWithoutBooking())
        cancelMidSave(alarm) { error("読めない") }.complete(Unit)
        withTimeoutOrNull(5_000) { while (db.auditLog().latestByAction("ERROR") == null) delay(10) }
        assertTrue(db.auditLog().latestByAction("ERROR")?.detail.orEmpty().contains("IllegalStateException"))
    }

    @Test
    fun `繰り返しと OFF のアラームと新しいアラームの保存では、過ぎた回の扱いを変えない`() = runBlocking {
        val weekly = savedWithOldRow(once(3).copy(repeatMode = RepeatMode.INTERVAL_DAYS, repeatInterval = 1))
        val repository = repository()
        repository.upsertStandaloneAlarm(once(5, weekly).copy(repeatMode = RepeatMode.INTERVAL_DAYS, repeatInterval = 1))
        assertEquals(listOf(1), awaitMissed())
        assertEquals(true, enabled(weekly))
        assertEquals(AlarmState.MISSED.name, state("old-$weekly"))
        assertNotNull(repository.nextStandaloneTriggerAt(weekly))

        missed.clear()
        val off = savedWithOldRow(once(3))
        repository.upsertStandaloneAlarm(once(5, off, enabled = false))
        assertEquals(listOf(1), awaitMissed())
        assertEquals(false, enabled(off))
        assertEquals(AlarmState.MISSED.name, state("old-$off"))

        missed.clear()
        val consumed = savedWithOldRow(once(3))
        db.scheduledInstances().upsert(listOf(oldRow("ev:old", null)))
        val added = repository.upsertStandaloneAlarm(once(5))
        assertEquals("ほかのアラームと予定の見逃しも、まとめて1回", listOf(2), awaitMissed())
        assertEquals("過ぎた1回のみのアラームは今までどおり OFF", false, enabled(consumed))
        assertEquals(AlarmState.MISSED.name, state("ev:old"))
        assertEquals(true, enabled(added))
        assertNotNull(repository.nextStandaloneTriggerAt(added))
    }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
    }
}
