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
import jp.calendaralarm.app.data.AlarmRepository
import jp.calendaralarm.app.data.SettingsRepository
import jp.calendaralarm.app.data.calendar.CalendarContractReader
import jp.calendaralarm.app.data.db.AppDatabase
import jp.calendaralarm.app.data.db.EventOverrideEntity
import jp.calendaralarm.app.data.settingsDataStore
import jp.calendaralarm.app.engine.AlarmScheduler
import jp.calendaralarm.app.shared.model.EventAction
import jp.calendaralarm.app.shared.model.EventOverride
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 予定の行の鳴る・鳴らないを、設定と予定ごとの指定の全部の組で、実際の予約と比べる (#222) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EventRingShownTest {
    /** 予定の種類 (辞退したか・カレンダーの通知があるか) と、付ける指定の組。番号を予定の id に使う */
    private data class Case(val declined: Boolean, val reminder: Boolean, val override: EventOverride)

    private class CasesProvider : ContentProvider() {
        override fun onCreate() = true
        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?,
        ): Cursor {
            val path = uri.path.orEmpty()
            val rows = when {
                path.contains("instances") -> cases.mapIndexed { i, case ->
                    mapOf(
                        CalendarContract.Instances.EVENT_ID to i.toLong(),
                        CalendarContract.Instances.CALENDAR_ID to 1L,
                        CalendarContract.Instances.TITLE to "予定$i",
                        CalendarContract.Instances.BEGIN to start,
                        CalendarContract.Instances.END to start + 3_600_000L,
                        CalendarContract.Instances.ALL_DAY to 0,
                        CalendarContract.Instances.SELF_ATTENDEE_STATUS to if (case.declined) {
                            CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED
                        } else {
                            CalendarContract.Attendees.ATTENDEE_STATUS_NONE
                        },
                    )
                }
                path.contains("reminders") -> cases.indices.filter { cases[it].reminder }.map { i ->
                    mapOf(
                        CalendarContract.Reminders.EVENT_ID to i.toLong(),
                        CalendarContract.Reminders.MINUTES to 5,
                        CalendarContract.Reminders.METHOD to CalendarContract.Reminders.METHOD_ALERT,
                    )
                }
                else -> emptyList()
            }
            val cols = projection.orEmpty().map { it }.toTypedArray()
            return MatrixCursor(cols).apply { rows.forEach { r -> addRow(cols.map { r[it] }) } }
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var settings: SettingsRepository
    private lateinit var repository: AlarmRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        settings = SettingsRepository(context)
        repository = AlarmRepository(
            db = db,
            scheduler = AlarmScheduler(context),
            calendarReader = CalendarContractReader(context),
            settings = settings,
            hasCalendarPermission = { true },
            appScope = CoroutineScope(Dispatchers.IO),
        )
        Robolectric.buildContentProvider(CasesProvider::class.java).create(CalendarContract.AUTHORITY)
        runBlocking {
            cases.forEachIndexed { i, case ->
                val o = case.override
                if (o != EventOverride()) {
                    db.eventOverrides().upsert(
                        EventOverrideEntity("1:$i:$start", o.action?.name, o.minutesBefore, o.extraOffsets?.joinToString(",")),
                    )
                }
            }
        }
    }

    @After
    fun tearDown() {
        db.close()
        runBlocking { context.settingsDataStore.edit { it.clear() } }
    }

    /** 設定の組ごとに、全部の予定を読んで [check] へ渡す。鍵は [cases] の番号 */
    private fun forEachSetting(check: suspend (name: String, items: Map<Int, AlarmRepository.AgendaItem>) -> Unit) = runBlocking {
        val flags = listOf(false, true)
        for (start in EventAction.entries) for (reminder in EventAction.entries) {
            for (follow in flags) for (import in flags) for (muteAll in flags) {
                settings.setDefaultStartAction(start)
                settings.setDefaultReminderAction(reminder)
                settings.setFollowCalendarReminders(follow)
                settings.setImportEventReminders(import)
                settings.setMuteAll(muteAll)
                val items = repository.upcomingEvents().associateBy { it.event.id.toInt() }
                assertEquals(cases.size, items.size)
                check("start=$start reminder=$reminder follow=$follow import=$import muteAll=$muteAll", items)
            }
        }
    }

    @Test
    fun `鳴らないと見せるのは、予約が1つも無い時だけ`() = forEachSetting { name, items ->
        db.openHelper.writableDatabase.execSQL("DELETE FROM scheduled_instances")
        repository.resync("test")
        val booked = db.scheduledInstances().pending().map { it.id.split(":")[2].toInt() }.toSet()
        items.forEach { (i, item) ->
            assertEquals("$name ${cases[i]}", i !in booked, item.muted)
            assertEquals("理由 $name ${cases[i]}", item.muted, item.silenceReason != null)
        }
    }

    @Test
    fun `指定を変えた直後の値は、どの組でも読み直した後と同じ`() = forEachSetting { name, items ->
        // NOTE: 指定だけが違う予定が overrides の順に並ぶ。変えた後の予定が、読み直した後の値になる
        cases.indices.chunked(overrides.size).forEach { same ->
            for (before in same) for (after in same) {
                assertEquals(
                    "$name ${cases[before]} -> ${cases[after].override}",
                    items.getValue(after).muted, items.getValue(before).mutedWith(cases[after].override),
                )
            }
        }
    }

    private companion object {
        val start = System.currentTimeMillis() + 3 * 3_600_000L
        val overrides = (listOf(null) + EventAction.entries).flatMap { action ->
            listOf(null, 30).flatMap { minutes ->
                listOf(null, emptyList(), listOf(10)).map { EventOverride(action, minutes, it) }
            }
        }
        val cases = listOf(false, true).flatMap { declined ->
            listOf(false, true).flatMap { reminder -> overrides.map { Case(declined, reminder, it) } }
        }
    }
}
