package jp.calendaralarm.app

import android.app.AlarmManager
import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.data.AlarmRepository
import jp.calendaralarm.app.data.SettingsRepository
import jp.calendaralarm.app.data.calendar.CalendarContractReader
import jp.calendaralarm.app.data.db.AppDatabase
import jp.calendaralarm.app.data.db.ScheduledInstanceEntity
import jp.calendaralarm.app.data.settingsDataStore
import jp.calendaralarm.app.engine.AlarmScheduler
import jp.calendaralarm.app.shared.model.AlarmInstance
import jp.calendaralarm.app.shared.model.AlarmKind
import jp.calendaralarm.app.shared.model.AlarmState
import jp.calendaralarm.app.shared.model.RepeatMode
import jp.calendaralarm.app.shared.model.StandaloneAlarm
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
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
import org.junit.Assume.assumeTrue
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
import kotlin.time.Duration.Companion.minutes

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

    /** [onExpand] は、カレンダーも含めた再同期がアラームを読み終えてから予約を書くまでの間に呼ばれる */
    private fun repository(
        onMissed: suspend (Int) -> Unit = { synchronized(missed) { missed += it } },
        onScheduleChanged: suspend () -> Unit = { changed.incrementAndGet() },
        restoreGate: CompletableDeferred<Unit>? = null,
        calendarPermission: Boolean = false,
        scheduler: AlarmScheduler = AlarmScheduler(context),
        onExpand: suspend () -> Unit = {},
    ) = AlarmRepository(
        db = db,
        scheduler = scheduler,
        calendarReader = CalendarContractReader(context),
        settings = SettingsRepository(context),
        hasCalendarPermission = { runBlocking { onExpand() }; calendarPermission },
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

    /** 保存の後に裏で続く再同期・知らせ・ウィジェットの更新が終わるまで待つ */
    private suspend fun settle() = withTimeout(10_000) {
        while (true) scope.coroutineContext.job.children.toList().ifEmpty { break }.joinAll()
    }

    /** 保存済みのアラームに、[ageMillis] 前に鳴るはずだった鳴動待ちの行だけを残す */
    private suspend fun savedWithOldRow(alarm: StandaloneAlarm, ageMillis: Long = 2 * HOUR): Long {
        val id = repository().upsertStandaloneAlarm(alarm)
        settle()
        db.scheduledInstances().deleteAll()
        db.scheduledInstances().upsert(listOf(oldRow("old-$id", id, ageMillis)))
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

    private suspend fun errors() = db.auditLog().recentList(50).filter { it.action == "ERROR" }.map { it.detail }

    private fun missedCalls(): List<Int> = synchronized(missed) { missed.toList() }

    private suspend fun awaitMissed(): List<Int> {
        withTimeoutOrNull(5_000) { while (missedCalls().isEmpty()) delay(10) }
        return missedCalls()
    }

    /** OS に予約されている鳴動の「時:分」 */
    private fun armedTimes(): Set<String?> =
        shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms
            .map { shadowOf(it.operation).savedIntent.data?.lastPathSegment?.substringAfterLast(':') }.toSet()

    private fun armedCount() = shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms.size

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
    fun `過ぎたかどうかは保存した時の時計で決め、ちょうど 60 分前の回は見逃しにせず取り消す`() = runBlocking {
        val id = savedWithOldRow(once(3), ageMillis = HOUR + 5 * MINUTE)
        val repository = repository()
        repository.nowMillis = { now - 5 * MINUTE }
        repository.upsertStandaloneAlarm(once(5, id))
        settle()
        assertEquals(true, enabled(id))
        assertEquals(emptyList<Int>(), missedCalls())
        assertEquals(null, db.auditLog().latestByAction("MISS"))
    }

    /** 予約の順番を握ったまま止まっている再同期を作る。返した物を完了すると先へ進む */
    private suspend fun holdRebook(repository: AlarmRepository): CompletableDeferred<Unit> {
        val reached = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        repository.afterResyncReadForTest = {
            repository.afterResyncReadForTest = null
            reached.complete(Unit)
            resume.await()
        }
        scope.launch { repository.resync("holding") }
        withTimeout(10_000) { reached.await() }
        return resume
    }

    private fun expectedTimes(alarm: StandaloneAlarm): Set<String?> = if (alarm.enabled) setOf(hhmm(alarm)) else emptySet()

    private suspend fun awaitSaved(alarm: StandaloneAlarm) = withTimeout(10_000) {
        while (db.standaloneAlarms().byId(alarm.id)?.let { it.hour == alarm.hour && it.enabled == alarm.enabled } != true) delay(10)
        // 予約と、前の予約の取り消しは DB の書き込みの後に行う
        withTimeoutOrNull(2_000) { while (armedTimes() != expectedTimes(alarm)) delay(10) }
    }

    @Test
    fun `予約の順番を待つ間に、後の時計の整理が走っても、保存したアラームは OFF にならない`() = runBlocking {
        val id = repository().upsertStandaloneAlarm(once(3, enabled = false))
        settle()
        val repository = repository()
        val resume = holdRebook(repository)
        db.scheduledInstances().upsert(listOf(oldRow("old-$id", id, ageMillis = HOUR + 4 * MINUTE)))
        repository.nowMillis = { now - 5 * MINUTE }
        val alarm = once(5, id)
        val save = scope.launch { repository.upsertStandaloneAlarm(alarm) }
        awaitSaved(alarm)
        assertEquals(0, repository.markMissed())
        resume.complete(Unit)
        withTimeout(10_000) { save.join() }
        settle()
        assertEquals(true, enabled(id))
        assertEquals(setOf(hhmm(alarm)), armedTimes())
        assertEquals(emptyList<Int>(), missedCalls())
    }

    @Test
    fun `保存を書いた後は、予約の順番を待つ間も、変える前の時刻では鳴らない`() = runBlocking {
        val daily = once(3).copy(repeatMode = RepeatMode.INTERVAL_DAYS, repeatInterval = 1)
        val edits = listOf<Pair<StandaloneAlarm, (Long) -> StandaloneAlarm>>(
            once(3) to { id -> once(5, id) },
            daily to { id -> once(5, id).copy(repeatMode = RepeatMode.INTERVAL_DAYS, repeatInterval = 1) },
            once(3) to { id -> once(5, id, enabled = false) },
        )
        for ((before, edit) in edits) {
            val repository = repository()
            val id = repository.upsertStandaloneAlarm(before)
            settle()
            assertEquals(setOf(hhmm(before)), armedTimes())
            val resume = holdRebook(repository)
            val alarm = edit(id)
            val save = scope.launch { repository.upsertStandaloneAlarm(alarm) }
            awaitSaved(alarm)
            assertEquals("新しい時刻だけを予約し、前の時刻は残さない", expectedTimes(alarm), armedTimes())
            assertEquals(expectedTimes(alarm), db.scheduledInstances().pending().map { it.id.substringAfterLast(':') }.toSet())
            resume.complete(Unit)
            withTimeout(10_000) { save.join() }
            settle()
            assertEquals(expectedTimes(alarm), armedTimes())
            repository.deleteStandaloneAlarm(id)
        }
    }

    @Test
    fun `鳴っている回とスヌーズの子は、保存で取り消さない`() = runBlocking {
        val daily = once(3).copy(repeatMode = RepeatMode.INTERVAL_DAYS, repeatInterval = 1)
        val repository = repository()
        val id = repository.upsertStandaloneAlarm(daily)
        settle()
        val child = AlarmInstance(
            id = "sa:$id:2020-01-01:0700:snz1", triggerAtMillis = now + 5 * MINUTE, title = "t",
            kind = AlarmKind.STANDALONE, standaloneAlarmId = id, snoozeSeq = 1,
        )
        db.scheduledInstances().upsert(
            listOf(
                oldRow("ringing", id, ageMillis = MINUTE).copy(state = AlarmState.FIRED.name),
                ScheduledInstanceEntity.of(child),
            ),
        )
        val resume = holdRebook(repository)
        val alarm = daily.copy(id = id, hour = once(5).hour)
        val save = scope.launch { repository.upsertStandaloneAlarm(alarm) }
        withTimeout(10_000) { while (db.standaloneAlarms().byId(id)?.hour != alarm.hour) delay(10) }
        assertEquals(AlarmState.PENDING.name, state(child.id))
        resume.complete(Unit)
        withTimeout(10_000) { save.join() }
        settle()
        assertEquals(AlarmState.FIRED.name, state("ringing"))
        assertEquals(AlarmState.PENDING.name, state(child.id))
    }

    @Test
    fun `予約する時に猶予を過ぎた時刻は予約せず、次の回を予約する`() = runBlocking {
        val at = Clock.System.now() - 63.minutes
        val local = at.toLocalDateTime(TimeZone.currentSystemDefault())
        val repository = repository()
        // 保存した時は 53 分前、予約する時は 63 分前
        repository.nowMillis = { now - 10 * MINUTE }
        val id = repository.upsertStandaloneAlarm(
            StandaloneAlarm(hour = local.hour, minute = local.minute, repeatMode = RepeatMode.ONCE),
        )
        settle()
        assertTrue(db.scheduledInstances().pending().single().triggerAtMillis > now)
        assertEquals(true, enabled(id))
    }

    @Test
    fun `保存の書き込みが失敗したら、前のアラームと予約をそのまま残す`() = runBlocking {
        val before = once(3)
        val repository = repository()
        val id = repository.upsertStandaloneAlarm(before)
        settle()
        changed.set(0)
        db.scheduledInstances().upsert(listOf(oldRow("old", id)))
        val rows = db.scheduledInstances().all().toSet()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_save BEFORE INSERT ON standalone_alarms BEGIN SELECT RAISE(ABORT, 'full'); END",
        )
        assertTrue(runCatching { repository.upsertStandaloneAlarm(once(5, id)) }.isFailure)
        settle()
        assertEquals(before.hour, db.standaloneAlarms().byId(id)?.hour)
        assertEquals(rows, db.scheduledInstances().all().toSet())
        assertEquals(setOf(hhmm(before)), armedTimes())
        assertEquals(emptyList<Int>(), missedCalls())
        assertEquals(0, changed.get())
        assertNotNull(db.auditLog().latestByAction("ERROR"))
    }

    @Test
    fun `ほかの再同期が Google の読み取りで止まっていても、保存と予約は終わる`() = runBlocking {
        val before = once(3)
        val id = repository().upsertStandaloneAlarm(before)
        settle()
        SettingsRepository(context).addGoogleAccount("work@example.com")
        val fetching = CompletableDeferred<Unit>()
        val repository = repository(calendarPermission = true)
        repository.fetchEventTypes = { _, _, _ -> fetching.complete(Unit); awaitCancellation() }
        scope.launch { repository.resync("stuck in fetch") }
        withTimeout(10_000) { fetching.await() }
        val alarm = once(5, id)
        withTimeout(10_000) { repository.upsertStandaloneAlarm(alarm) }
        assertEquals(setOf(hhmm(alarm)), armedTimes())
        assertNotNull(repository.nextStandaloneTriggerAt(id))
    }

    @Test
    fun `保存の直後の予約が失敗しても、続く再同期が予約する`() = runBlocking {
        val repository = repository()
        repository.afterResyncReadForTest = {
            repository.afterResyncReadForTest = null
            error("読めない")
        }
        // 過ぎた回は、保存の書き込みでは予約せず再同期に任せる
        val alarm = justPassed()
        assertTrue(runCatching { repository.upsertStandaloneAlarm(alarm) }.isFailure)
        settle()
        assertEquals(1, db.scheduledInstances().liveForAlarm(db.standaloneAlarms().all().single().id).size)
        assertNotNull(db.auditLog().latestByAction("ERROR"))
    }

    @Test
    fun `保存の後のカレンダーの再同期が失敗しても、保存は成功し、失敗を記録する`() = runBlocking {
        val repository = repository(onExpand = { error("読めない") })
        val alarm = once(5)
        repository.upsertStandaloneAlarm(alarm)
        settle()
        assertEquals(setOf(hhmm(alarm)), armedTimes())
        assertEquals("保存の後の再同期に失敗: IllegalStateException", db.auditLog().latestByAction("ERROR")?.detail)
    }

    private suspend fun assertNewerSaveWins(first: suspend AlarmRepository.(StandaloneAlarm) -> Unit) {
        val old = once(3)
        val id = repository().upsertStandaloneAlarm(old)
        settle()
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
        settle()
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
    fun `保存の後の予約が失敗しても、見逃しの知らせとウィジェットの更新を1回ずつ頼み、失敗を記録する`() = runBlocking {
        val id = savedWithOldRow(once(3))
        val repository = repository()
        repository.afterResyncReadForTest = { error("読めない") }
        assertTrue(runCatching { repository.upsertStandaloneAlarm(once(5, id)) }.exceptionOrNull() is IllegalStateException)
        settle()
        assertEquals(listOf(1), missedCalls())
        assertEquals(1, changed.get())
        assertEquals(true, enabled(id))
        assertTrue(SAVE_FAILED in errors())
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

    /** 10 分前に鳴るはずだった、猶予内の1回のみのアラーム。続く再同期が今すぐ鳴らす */
    private fun justPassed(id: Long = 0): StandaloneAlarm {
        val zone = TimeZone.currentSystemDefault()
        val at = (Clock.System.now() - 10.minutes).toLocalDateTime(zone)
        assumeTrue("日付をまたぐと前の日の回は展開しない", at.date == Clock.System.now().toLocalDateTime(zone).date)
        return StandaloneAlarm(id = id, hour = at.hour, minute = at.minute, repeatMode = RepeatMode.ONCE)
    }

    @Test
    fun `保存を書いた直後にプロセスが終わっても、新しい時刻が DB と OS に残り、再起動で張り直せる`() = runBlocking {
        val daily = once(3).copy(repeatMode = RepeatMode.INTERVAL_DAYS, repeatInterval = 1)
        val edits = listOf<Pair<StandaloneAlarm, (StandaloneAlarm) -> StandaloneAlarm>>(
            once(3) to { it.copy(hour = once(5).hour, minute = once(5).minute) },
            once(3) to { it.copy(label = "名前だけ変えた") },
            daily to { it.copy(label = "名前だけ変えた") },
        )
        for ((before, edit) in edits) {
            val id = repository().upsertStandaloneAlarm(before)
            settle()
            val booked = armedCount()
            val repository = repository()
            holdRebook(repository)
            val alarm = edit(before.copy(id = id))
            scope.launch { repository.upsertStandaloneAlarm(alarm) }
            withTimeout(10_000) {
                while (db.standaloneAlarms().byId(id)?.let { it.hour == alarm.hour && it.label == alarm.label } != true) delay(10)
            }
            withTimeoutOrNull(2_000) { while (armedTimes() != setOf(hhmm(alarm)) || armedCount() != booked) delay(10) }
            // プロセスの終わりの代わりに、裏の仕事をここで全部打ち切る
            scope.coroutineContext.job.children.toList().forEach { it.cancelAndJoin() }
            assertEquals(booked, db.scheduledInstances().pending().size)
            assertEquals(setOf(hhmm(alarm)), armedTimes())
            assertEquals(booked, armedCount())

            db.scheduledInstances().all().forEach { AlarmScheduler(context).cancel(it.id) }
            assertEquals(booked, repository().rearmPending("boot"))
            assertEquals(setOf(hhmm(alarm)), armedTimes())
            repository().deleteStandaloneAlarm(id)
        }
    }

    @Test
    fun `保存の書き込みで予約する回も、止めた回・飛ばす日・すべてミュートを守る`() = runBlocking {
        val daily = once(3).copy(repeatMode = RepeatMode.INTERVAL_DAYS, repeatInterval = 1)
        val id = repository().upsertStandaloneAlarm(daily)
        settle()
        val rows = db.scheduledInstances().pending().sortedBy { it.triggerAtMillis }
        // 前の形の id で止めた回
        db.scheduledInstances().upsert(
            listOf(rows[0].copy(id = rows[0].id.substringBeforeLast(':'), state = AlarmState.DISMISSED.name)),
        )
        db.scheduledInstances().setState(rows[1].id, AlarmState.DISMISSED.name)
        val skipped = Instant.fromEpochMilliseconds(rows[2].triggerAtMillis).toLocalDateTime(TimeZone.currentSystemDefault()).date
        val alarm = daily.copy(id = id, label = "直した", exceptions = setOf(skipped))
        val repository = repository()
        val resume = holdRebook(repository)
        val save = scope.launch { repository.upsertStandaloneAlarm(alarm) }
        withTimeout(10_000) { while (db.standaloneAlarms().byId(id)?.label != "直した") delay(10) }
        val expected = rows.drop(3).map { it.id }.toSet()
        assertEquals(expected, db.scheduledInstances().pending().map { it.id }.toSet().intersect(rows.map { it.id }.toSet()))
        resume.complete(Unit)
        withTimeout(10_000) { save.join() }
        settle()

        SettingsRepository(context).setMuteAll(true)
        val muted = repository()
        val resumeMuted = holdRebook(muted)
        val mutedSave = scope.launch { muted.upsertStandaloneAlarm(alarm.copy(label = "ミュート中")) }
        withTimeout(10_000) { while (db.standaloneAlarms().byId(id)?.label != "ミュート中") delay(10) }
        assertEquals(emptyList<ScheduledInstanceEntity>(), db.scheduledInstances().pending())
        resumeMuted.complete(Unit)
        withTimeout(10_000) { mutedSave.join() }
    }

    /** [refuse] が true を返す間、予約を断る。[throws] なら例外を投げる */
    private fun refusing(throws: Boolean = false, refuse: () -> Boolean) = object : AlarmScheduler(context) {
        override fun schedule(instance: AlarmInstance): Boolean = when {
            !refuse() -> super.schedule(instance)
            throws -> error("予約できない")
            else -> false
        }
    }

    @Test
    fun `保存の書き込みの後の予約が断られるか例外でも、記録して続く再同期が予約する`() = runBlocking {
        for (throws in listOf(false, true)) {
            val first = AtomicBoolean(true)
            val alarm = once(5)
            val repository = repository(scheduler = refusing(throws) { first.getAndSet(false) })
            val id = repository.upsertStandaloneAlarm(alarm)
            settle()
            assertEquals(setOf(hhmm(alarm)), armedTimes())
            assertTrue(db.auditLog().latestByAction("EXACT_DENIED")!!.detail.startsWith("sa:$id:"))
            repository.deleteStandaloneAlarm(id)
        }
    }

    @Test
    fun `今すぐ鳴らす予約が断られた回は、続く再同期の後も鳴動待ちのまま残る`() = runBlocking {
        val repository = repository(scheduler = refusing { true })
        val id = repository.upsertStandaloneAlarm(justPassed())
        settle()
        assertEquals(listOf(AlarmState.PENDING.name), db.scheduledInstances().liveForAlarm(id).map { it.state })
        assertEquals(null, repository.nextStandaloneTriggerAt(id))
    }

    /** 保存を DB に書いた後、再同期が予約を書く前で止め、その間に呼び出し側を打ち切る。予約は [resume] で先へ進む */
    private suspend fun cancelMidSave(
        alarm: StandaloneAlarm,
        booked: Set<String?>,
        afterResume: () -> Unit = {},
    ): CompletableDeferred<Unit> {
        val reached = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        // 続く再同期は失敗させる。保存そのものが予約まで進んだかを見分けるため
        val repository = repository(onExpand = { error("続く再同期") })
        repository.afterResyncReadForTest = { reached.complete(Unit); resume.await(); afterResume() }
        val screen = scope.launch { repository.upsertStandaloneAlarm(alarm) }
        withTimeout(10_000) {
            reached.await()
            assertEquals("DB には保存済み", alarm.hour, db.standaloneAlarms().byId(alarm.id)?.hour)
            assertEquals("これからの時刻は予約済み、過ぎた回はまだ", booked, armedTimes())
            val closing = scope.async { screen.cancelAndJoin() }
            // 打ち切りが予約の途中を通り抜けるまで待てない作りでも、ここで止まり続けない
            withTimeoutOrNull(1_000) { closing.await() }
        }
        return resume
    }

    private suspend fun savedWithoutBooking(): Long {
        val id = repository().upsertStandaloneAlarm(once(3, enabled = false))
        settle()
        assertEquals(emptySet<String?>(), armedTimes())
        return id
    }

    @Test
    fun `保存を書いた後に画面を閉じても、新しい時刻を予約する`() = runBlocking {
        val alarm = once(5, savedWithoutBooking())
        cancelMidSave(alarm, booked = setOf(hhmm(alarm))).complete(Unit)
        settle()
        assertEquals(setOf(hhmm(alarm)), armedTimes())

        // 過ぎた回は続く再同期だけが予約する。保存が最後まで進んだ事をこちらで見る
        val passed = justPassed(alarm.id)
        cancelMidSave(passed, booked = emptySet()).complete(Unit)
        settle()
        assertEquals(1, db.scheduledInstances().liveForAlarm(alarm.id).size)
    }

    @Test
    fun `画面を閉じた後に予約が失敗したら、鳴動ログに残す`() = runBlocking {
        val alarm = once(5, savedWithoutBooking())
        cancelMidSave(alarm, booked = setOf(hhmm(alarm))) { error("読めない") }.complete(Unit)
        withTimeoutOrNull(5_000) { while (SAVE_FAILED !in errors()) delay(10) }
        assertTrue(SAVE_FAILED in errors())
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

        settle()
        missed.clear()
        val off = savedWithOldRow(once(3))
        repository.upsertStandaloneAlarm(once(5, off, enabled = false))
        assertEquals(listOf(1), awaitMissed())
        assertEquals(false, enabled(off))
        assertEquals(AlarmState.MISSED.name, state("old-$off"))

        settle()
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
        const val SAVE_FAILED = "アラームの保存か予約に失敗: IllegalStateException"
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
    }
}
