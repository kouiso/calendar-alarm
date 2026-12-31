package jp.calendaralarm.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.CalendarContract
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.data.AlarmRepository
import jp.calendaralarm.app.data.EventSwitchTrouble
import jp.calendaralarm.app.data.SettingsRepository
import jp.calendaralarm.app.data.calendar.CalendarContractReader
import jp.calendaralarm.app.data.db.AppDatabase
import jp.calendaralarm.app.data.db.EventOverrideEntity
import jp.calendaralarm.app.data.db.Migration5To6
import jp.calendaralarm.app.data.settingsDataStore
import jp.calendaralarm.app.engine.AlarmScheduler
import jp.calendaralarm.app.shared.model.AlarmInstance
import jp.calendaralarm.app.shared.model.AlarmState
import jp.calendaralarm.app.shared.model.EventAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlin.time.Clock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 予定の時刻が動いても、その予定に決めた「何分前」「鳴らさない」が残り、終わった回の指定は消える (#243 #282)。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OverrideCarryResyncTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var settings: SettingsRepository
    private lateinit var repository: AlarmRepository
    private lateinit var scope: CoroutineScope
    private val start = Clock.System.now().toEpochMilliseconds() + 3 * 3_600_000L
    private val moved = start + 2 * 3_600_000L

    /** カレンダー1件と、その予定1件だけを返す端末カレンダー。[secondStart] があれば、同じ予定の2回目も返す */
    private class OneEventProvider : ContentProvider() {
        companion object {
            var eventStart = 0L
            var secondStart: Long? = null
            var eventId = 1L
            var originalId: Long? = null
            var originalInstanceTime: Long? = null
            var rrule: String? = null
            var allDay = false
            /** 予定を読んでいる最中に起きる事。再同期が指定を読んだ後になる */
            var whileReading: (() -> Unit)? = null
        }
        override fun onCreate() = true
        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?,
        ): Cursor {
            val path = uri.path.orEmpty()
            if (path.contains("instances")) whileReading?.invoke()
            val rows: List<Map<String, Any?>> = when {
                path.contains("instances") -> listOfNotNull(eventStart, secondStart).map { begin -> mapOf(
                    CalendarContract.Instances.EVENT_ID to eventId,
                    CalendarContract.Instances.CALENDAR_ID to 1L,
                    CalendarContract.Instances.TITLE to "会議",
                    CalendarContract.Instances.DESCRIPTION to "",
                    CalendarContract.Instances.EVENT_LOCATION to "",
                    CalendarContract.Instances.BEGIN to begin,
                    CalendarContract.Instances.END to begin + 3_600_000L,
                    CalendarContract.Instances.ALL_DAY to if (allDay) 1 else 0,
                    CalendarContract.Instances.SELF_ATTENDEE_STATUS to CalendarContract.Attendees.ATTENDEE_STATUS_NONE,
                    CalendarContract.Instances.ORGANIZER to null,
                    CalendarContract.Instances.AVAILABILITY to CalendarContract.Events.AVAILABILITY_BUSY,
                    CalendarContract.Instances.RRULE to (rrule ?: secondStart?.let { "FREQ=DAILY" }),
                    CalendarContract.Instances.ORIGINAL_ID to originalId,
                    CalendarContract.Instances.ORIGINAL_INSTANCE_TIME to originalInstanceTime,
                ) }
                path.contains("calendars") -> listOf(mapOf(
                    CalendarContract.Calendars._ID to 1L,
                    CalendarContract.Calendars.CALENDAR_DISPLAY_NAME to "仕事",
                    CalendarContract.Calendars.ACCOUNT_NAME to "work@example.com",
                    CalendarContract.Calendars.CALENDAR_COLOR to 0,
                    CalendarContract.Calendars.IS_PRIMARY to 1,
                    CalendarContract.Calendars.VISIBLE to 1,
                ))
                else -> emptyList()
            }
            val cols = (projection ?: emptyArray()).map { it }.toTypedArray()
            val c = MatrixCursor(cols)
            rows.forEach { r -> c.addRow(cols.map { r[it] }.toTypedArray()) }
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
        OneEventProvider.eventStart = start
        OneEventProvider.secondStart = null
        OneEventProvider.eventId = 1L
        OneEventProvider.originalId = null
        OneEventProvider.originalInstanceTime = null
        OneEventProvider.rrule = null
        OneEventProvider.allDay = false
        OneEventProvider.whileReading = null
        Robolectric.buildContentProvider(OneEventProvider::class.java).create(CalendarContract.AUTHORITY)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        repository = AlarmRepository(
            db = db,
            scheduler = AlarmScheduler(context),
            calendarReader = CalendarContractReader(context),
            settings = settings,
            hasCalendarPermission = { true },
            appScope = scope,
        )
    }

    // DataStore は同じ JVM の他の試験クラスと共有されるので、設定を残さない
    @After
    fun tearDown() {
        scope.cancel()
        db.close()
        runBlocking { context.settingsDataStore.edit { it.clear() } }
    }

    /** 予約中のこの予定のアラームの id */
    private suspend fun pendingIds(): Set<String> =
        db.scheduledInstances().all().filter { it.state == AlarmState.PENDING.name }.map { it.id }.toSet()

    @Test
    fun `時刻が動いた予定も、その予定に決めた何分前で鳴る`() = runBlocking {
        repository.setEventOverride("1:1:$start", null, 30)
        assertEquals(setOf("ev:1:1:$start:b30"), pendingIds())

        // 主催者が予定を 2 時間後へ動かした
        OneEventProvider.eventStart = moved
        repository.resync("event moved")

        assertEquals(setOf("ev:1:1:$moved:b30"), pendingIds())
        assertEquals(listOf("1:1:$moved"), db.eventOverrides().all().map { it.instanceKey })
    }

    @Test
    fun `時刻が動いた予定も、鳴らさないのまま`() = runBlocking {
        repository.setEventOverride("1:1:$start", EventAction.MUTE, null)
        assertEquals(emptySet<String>(), pendingIds())

        OneEventProvider.eventStart = moved
        repository.resync("event moved")

        assertEquals(emptySet<String>(), pendingIds())
        assertEquals(EventAction.MUTE.name, db.eventOverrides().all().single { it.instanceKey == "1:1:$moved" }.action)
    }

    /** [refuse] なら OS が予約を断る */
    private fun repositoryWithScheduler(refuse: Boolean, afterResync: (suspend () -> Unit)? = null) = AlarmRepository(
        db = db,
        scheduler = object : AlarmScheduler(context) {
            override fun schedule(instance: AlarmInstance) = !refuse && super.schedule(instance)
        },
        calendarReader = CalendarContractReader(context), settings = settings,
        hasCalendarPermission = { true }, appScope = scope, onScheduleChanged = afterResync,
    )

    /** 主催者が動かした予定を、動く前の一覧から変えた時に出る知らせ */
    private suspend fun troubleAfterMove(refuse: Boolean): EventSwitchTrouble? {
        val moving = repositoryWithScheduler(refuse)
        OneEventProvider.eventStart = moved
        val trouble = moving.setEventOverride("1:1:$start", null, 30).trouble
        assertEquals(listOf("1:1:$moved"), db.eventOverrides().all().map { it.instanceKey })
        return trouble
    }

    @Test
    fun `動いた後の予定の予約を断られた時も、反映できていないと分かる`() = runBlocking {
        assertEquals(EventSwitchTrouble.NOT_BOOKED, troubleAfterMove(refuse = true))
    }

    @Test
    fun `動いた後の予定を予約できた時は、知らせない`() = runBlocking {
        assertEquals(null, troubleAfterMove(refuse = false))
    }

    @Test
    fun `先に走った再同期が指定を付け替えていても、断られた事が分かる`() = runBlocking {
        val refusing = repositoryWithScheduler(refuse = true)
        refusing.setEventOverride("1:1:$start", null, 30)
        // 動く前の一覧を開いたまま、主催者が2回動かした
        for (at in listOf(moved, moved + 3_600_000L)) {
            OneEventProvider.eventStart = at
            refusing.resync("event moved")
        }
        assertEquals(EventSwitchTrouble.NOT_BOOKED, refusing.setEventOverride("1:1:$start", null, null).trouble)
    }

    @Test
    fun `結果を見る前に次の再同期がまた付け替えても、断られた事が分かる`() = runBlocking {
        lateinit var refusing: AlarmRepository
        var again = false
        refusing = repositoryWithScheduler(refuse = true) {
            if (again) {
                again = false
                OneEventProvider.eventStart = moved + 3_600_000L
                refusing.resync("event moved again")
            }
        }
        refusing.setEventOverride("1:1:$start", null, 30)
        OneEventProvider.eventStart = moved
        again = true
        assertEquals(EventSwitchTrouble.NOT_BOOKED, refusing.setEventOverride("1:1:$start", null, null).trouble)
        assertEquals(listOf("1:1:${moved + 3_600_000L}"), db.eventOverrides().all().map { it.instanceKey })
    }

    @Test
    fun `動いた予定が元の時刻へ戻った後に断られた時も分かる`() = runBlocking {
        val refusing = repositoryWithScheduler(refuse = true)
        refusing.setEventOverride("1:1:$start", null, 30)
        OneEventProvider.eventStart = moved
        refusing.resync("event moved")
        db.eventOverrides().delete("1:1:$moved")
        OneEventProvider.eventStart = start
        assertEquals(EventSwitchTrouble.NOT_BOOKED, refusing.setEventOverride("1:1:$start", null, 30).trouble)
    }

    /** 再同期が予定を読んでいる最中に1回だけ起きる事 */
    private fun whileReading(change: suspend () -> Unit) {
        OneEventProvider.whileReading = {
            OneEventProvider.whileReading = null
            runBlocking { change() }
        }
    }

    /** 主催者が動かした予定を再同期が読んでいる最中に、[key] の指定を「鳴らさない」にする */
    private suspend fun muteWhileReading(key: String) {
        repository.setEventOverride("1:1:$start", null, 30)
        OneEventProvider.eventStart = moved
        whileReading { db.eventOverrides().upsert(EventOverrideEntity(key, EventAction.MUTE.name, null)) }
        repository.resync("event moved")
    }

    @Test
    fun `付け替えの途中で動いた後の回を鳴らさないにしたら、前の指定で上書きしない`() = runBlocking {
        muteWhileReading("1:1:$moved")
        // 触っていない「何分前」は、前の回から引き継ぐ
        assertEquals(listOf(EventOverrideEntity("1:1:$moved", EventAction.MUTE.name, 30)), db.eventOverrides().all())
        repository.resync("event override")
        assertEquals(emptySet<String>(), pendingIds())
    }

    @Test
    fun `動いた後の回で何分前を選んだら、前の回の追加の時刻は引き継ぎ、鳴らさないは引き継がない`() = runBlocking {
        db.eventOverrides().upsert(EventOverrideEntity("1:1:$start", EventAction.MUTE.name, 30, "60"))
        OneEventProvider.eventStart = moved
        whileReading { db.eventOverrides().upsert(EventOverrideEntity("1:1:$moved", null, 10)) }
        repository.resync("event moved")
        assertEquals(listOf(EventOverrideEntity("1:1:$moved", null, 10, "60")), db.eventOverrides().all())
        repository.resync("event override")
        assertEquals(setOf("ev:1:1:$moved:b10", "ev:1:1:$moved:b60"), pendingIds())
    }

    @Test
    fun `繰り返しの付け替えの途中で片方を鳴らさないにしたら、次の再同期で両方が移る`() = runBlocking {
        val hour = 3_600_000L
        val second = start + 24 * hour
        db.eventOverrides().upsert(EventOverrideEntity("1:1:$start", null, 30))
        db.eventOverrides().upsert(EventOverrideEntity("1:1:$second", null, 15))
        OneEventProvider.secondStart = second
        repository.resync("before")
        OneEventProvider.eventStart = start + hour
        OneEventProvider.secondStart = second + hour
        whileReading { db.eventOverrides().upsert(EventOverrideEntity("1:1:$start", EventAction.MUTE.name, 30)) }
        repository.resync("event moved")
        repository.resync("event override")
        assertEquals(
            setOf(
                EventOverrideEntity("1:1:${start + hour}", EventAction.MUTE.name, 30),
                EventOverrideEntity("1:1:${second + hour}", null, 15),
            ),
            db.eventOverrides().all().toSet(),
        )
        assertEquals(setOf("ev:1:1:${second + hour}:b15"), pendingIds())
    }

    @Test
    fun `付け替えの途中で前の回の指定が変わったら、次の再同期で新しい方を付け替える`() = runBlocking {
        muteWhileReading("1:1:$start")
        assertEquals(listOf(EventOverrideEntity("1:1:$start", EventAction.MUTE.name, null)), db.eventOverrides().all())
        repository.resync("event override")
        assertEquals(listOf(EventOverrideEntity("1:1:$moved", EventAction.MUTE.name, null)), db.eventOverrides().all())
        assertEquals(emptySet<String>(), pendingIds())
    }

    /** 毎週の予定 1 の [start] の回だけを、主催者が [at] へ動かした。端末は例外の予定 5 として返す */
    private fun moveOneInstance(at: Long) {
        OneEventProvider.eventId = 5L
        OneEventProvider.originalId = 1L
        OneEventProvider.originalInstanceTime = start
        OneEventProvider.rrule = null
        OneEventProvider.eventStart = at
    }

    private suspend fun lastCarryAudit() =
        db.auditLog().recentList(50).first { it.action == "OVERRIDE_CARRY" }.detail

    @Test
    fun `繰り返しの1回だけが動いても、その回に決めた何分前で鳴る`() = runBlocking {
        OneEventProvider.rrule = "FREQ=WEEKLY"
        repository.setEventOverride("1:1:$start", null, 30)

        moveOneInstance(moved)
        repository.resync("event moved")

        assertEquals(setOf("ev:1:5:$moved:b30"), pendingIds())
        assertEquals(
            listOf(EventOverrideEntity("1:5:$moved", null, 30, originKey = "1:1:$start")),
            db.eventOverrides().all(),
        )
        assertEquals("moved=1 dropped=0 origin=0", lastCarryAudit())
    }

    /** 端末は、終日の予定の開始も動く前の開始も、その日の UTC の0時で返す */
    @Test
    fun `終日の繰り返しの1回だけが別の日へ動いても、鳴らさないのまま`() = runBlocking {
        val day = 24 * 3_600_000L
        val original = (start / day + 2) * day
        OneEventProvider.allDay = true
        OneEventProvider.rrule = "FREQ=WEEKLY"
        OneEventProvider.eventStart = original
        repository.setEventOverride("1:1:$original", EventAction.MUTE, null)

        moveOneInstance(original + day)
        OneEventProvider.originalInstanceTime = original
        repository.resync("event moved")

        assertEquals(
            listOf(EventOverrideEntity("1:5:${original + day}", EventAction.MUTE.name, null, originKey = "1:1:$original")),
            db.eventOverrides().all(),
        )
        assertEquals(emptySet<String>(), pendingIds())
    }

    @Test
    fun `繰り返しの1回が二度動いても、鳴らさないのまま`() = runBlocking {
        OneEventProvider.rrule = "FREQ=WEEKLY"
        repository.setEventOverride("1:1:$start", EventAction.MUTE, null)

        for (at in listOf(moved, moved + 3_600_000L)) {
            moveOneInstance(at)
            repository.resync("event moved")
        }

        assertEquals(emptySet<String>(), pendingIds())
        assertEquals(listOf("1:5:${moved + 3_600_000L}"), db.eventOverrides().all().map { it.instanceKey })
    }

    @Test
    fun `動いた後の回で指定を変えても、次に動いた時に引き継ぐ`() = runBlocking {
        moveOneInstance(moved)
        repository.setEventOverride("1:5:$moved", null, 30)
        assertEquals("moved=0 dropped=0 origin=1", lastCarryAudit())
        repository.setEventOverride("1:5:$moved", null, 15)
        assertEquals(
            listOf(EventOverrideEntity("1:5:$moved", null, 15, originKey = "1:1:$start")),
            db.eventOverrides().all(),
        )

        moveOneInstance(moved + 3_600_000L)
        repository.resync("event moved")

        assertEquals(setOf("ev:1:5:${moved + 3_600_000L}:b15"), pendingIds())
    }

    @Test
    fun `付け替えの途中で動いた後の回を鳴らさないにしても、元の回の印が付く`() = runBlocking {
        OneEventProvider.rrule = "FREQ=WEEKLY"
        repository.setEventOverride("1:1:$start", null, 30)
        moveOneInstance(moved)
        whileReading { db.eventOverrides().upsert(EventOverrideEntity("1:5:$moved", EventAction.MUTE.name, null)) }

        repository.resync("event moved")

        assertEquals(
            listOf(EventOverrideEntity("1:5:$moved", EventAction.MUTE.name, 30, originKey = "1:1:$start")),
            db.eventOverrides().all(),
        )
    }

    @Test
    fun `v8のDBを移行の一覧で開くと指定の表に元の回の印の列ができる`() = runBlocking {
        val name = "migration-8-9-room.db"
        context.deleteDatabase(name)
        Room.databaseBuilder(context, AppDatabase::class.java, name).build().also { it.openHelper.writableDatabase }.close()
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
            raw.dropOriginKeyColumn()
            raw.execSQL("INSERT INTO event_overrides (instanceKey, minutesBefore) VALUES ('1:1:$start', 30)")
            raw.version = 8
        }

        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(*AppDatabase.MIGRATIONS, Migration5To6 { 0 })
            .build()
        val rows = runCatching { migrated.eventOverrides().all() }
        migrated.close()
        context.deleteDatabase(name)

        assertEquals(listOf(EventOverrideEntity("1:1:$start", null, 30)), rows.getOrThrow())
    }

    @Test
    fun `終わった回の指定は再同期で消える`() = runBlocking {
        val past = Clock.System.now().toEpochMilliseconds() - 3 * 24 * 3_600_000L
        db.eventOverrides().upsert(EventOverrideEntity("1:2:$past", EventAction.MUTE.name, null))
        repository.resync("prune")
        assertEquals(emptyList<String>(), db.eventOverrides().all().map { it.instanceKey })
    }
}

/** 今の版で作った DB の指定の表を、元の回の印の列が無い v8 までの形へ戻す */
internal fun SQLiteDatabase.dropOriginKeyColumn() {
    execSQL("DROP TABLE event_overrides")
    execSQL(
        "CREATE TABLE event_overrides (instanceKey TEXT NOT NULL PRIMARY KEY, action TEXT, " +
            "minutesBefore INTEGER, extraOffsetsCsv TEXT)",
    )
}
