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
import jp.calendaralarm.app.data.calendar.GoogleLinkCheck
import jp.calendaralarm.app.data.db.AppDatabase
import jp.calendaralarm.app.data.settingsDataStore
import jp.calendaralarm.app.engine.AlarmScheduler
import jp.calendaralarm.app.shared.model.AccountSetting
import jp.calendaralarm.app.shared.model.AlarmState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.time.Clock

/** アカウントごと止める・戻すを、設定の保存から予約まで通して確かめる (#206)。連携切れの記録も同じ再同期で見る (#205) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccountRingToggleResyncTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var settings: SettingsRepository
    private lateinit var repository: AlarmRepository
    private val start = Clock.System.now().toEpochMilliseconds() + 3 * 3_600_000L

    /** 2アカウントのカレンダー1つずつ (行番号 1 = work・2 = me) と、その予定1件ずつを返す端末カレンダー */
    private class TwoAccountProvider : ContentProvider() {
        companion object {
            var eventStart = 0L
        }
        private fun event(id: Long) = mapOf(
            CalendarContract.Instances.EVENT_ID to id,
            CalendarContract.Instances.CALENDAR_ID to id,
            CalendarContract.Instances.TITLE to "会議$id",
            CalendarContract.Instances.DESCRIPTION to "",
            CalendarContract.Instances.EVENT_LOCATION to "",
            CalendarContract.Instances.BEGIN to eventStart,
            CalendarContract.Instances.END to eventStart + 3_600_000L,
            CalendarContract.Instances.ALL_DAY to 0,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS to CalendarContract.Attendees.ATTENDEE_STATUS_NONE,
            CalendarContract.Instances.ORGANIZER to null,
            CalendarContract.Instances.AVAILABILITY to CalendarContract.Events.AVAILABILITY_BUSY,
        )
        private fun calendar(id: Long, name: String, account: String) = mapOf(
            CalendarContract.Calendars._ID to id,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME to name,
            CalendarContract.Calendars.ACCOUNT_NAME to account,
            CalendarContract.Calendars.CALENDAR_COLOR to 0,
            CalendarContract.Calendars.IS_PRIMARY to 1,
            CalendarContract.Calendars.VISIBLE to 1,
        )
        override fun onCreate() = true
        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?,
        ): Cursor {
            val path = uri.path.orEmpty()
            val rows: List<Map<String, Any?>> = when {
                path.contains("instances") -> listOf(event(1L), event(2L))
                path.contains("calendars") ->
                    listOf(calendar(1L, "仕事", "work@example.com"), calendar(2L, "プライベート", "me@example.com"))
                else -> emptyList()
            }
            val cols = (projection ?: emptyArray()).map { it }.toTypedArray()
            return MatrixCursor(cols).apply { rows.forEach { r -> addRow(cols.map { r[it] }.toTypedArray()) } }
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
        TwoAccountProvider.eventStart = start
        Robolectric.buildContentProvider(TwoAccountProvider::class.java).create(CalendarContract.AUTHORITY)
        repository = AlarmRepository(
            db = db,
            scheduler = AlarmScheduler(context),
            calendarReader = CalendarContractReader(context),
            settings = settings,
            hasCalendarPermission = { true },
            appScope = CoroutineScope(Dispatchers.IO),
        )
    }

    // DataStore は同じ JVM の他の試験クラスと共有されるので、アカウント設定を残さない
    @After
    fun tearDown() {
        db.close()
        runBlocking { context.settingsDataStore.edit { it.clear() } }
    }

    private suspend fun pendingIds(): Set<String> =
        db.scheduledInstances().all().filter { it.state == AlarmState.PENDING.name }.map { it.id }.toSet()

    @Test
    fun `Aだけ止めるとAの予約だけ取り消され、Bは残る`() = runBlocking {
        repository.resync("start")
        assertEquals(setOf("ev:1:1:$start:b0", "ev:2:2:$start:b0"), pendingIds())

        settings.setAccountSetting("work@example.com", AccountSetting(ring = false))
        repository.resync("account stopped")
        assertEquals(setOf("ev:2:2:$start:b0"), pendingIds())
    }

    @Test
    fun `止めて戻すと、カレンダーで選んだ何分前のまま予約が戻る`() = runBlocking {
        repository.setCalendarPref("1", enabled = true, minutesBefore = 15)
        repository.resync("start")
        assertTrue(pendingIds().contains("ev:1:1:$start:b15"))

        settings.setAccountSetting("work@example.com", AccountSetting(ring = false))
        repository.resync("account stopped")
        assertEquals(setOf("ev:2:2:$start:b0"), pendingIds())
        val saved = db.calendarPrefs().all().single { it.calendarId == "1" }
        assertEquals(true to 15, saved.enabled to saved.minutesBefore)

        settings.setAccountSetting("work@example.com", AccountSetting(ring = true))
        repository.resync("account resumed")
        assertEquals(setOf("ev:1:1:$start:b15", "ev:2:2:$start:b0"), pendingIds())
    }

    @Test
    fun `再同期で切れた連携だけが記録され、通信の失敗では変わらない`() = runBlocking {
        val checks = mutableMapOf<String, GoogleLinkCheck>(
            "work@example.com" to GoogleLinkCheck.AuthExpired,
            "gone@example.com" to GoogleLinkCheck.AccountMissing,
            "me@example.com" to GoogleLinkCheck.Fetched(emptyMap()),
        )
        checks.keys.forEach { settings.addGoogleAccount(it) }
        repository.fetchEventTypes = { email, _, _ -> checks.getValue(email) }
        suspend fun broken() = settings.flow.first().googleLinkBrokenEmails

        repository.resync("expired")
        assertEquals(setOf("work@example.com", "gone@example.com"), broken())

        checks.keys.forEach { checks[it] = GoogleLinkCheck.Failed }
        repository.resync("offline")
        assertEquals(setOf("work@example.com", "gone@example.com"), broken())

        checks["work@example.com"] = GoogleLinkCheck.Fetched(emptyMap())
        repository.resync("readable")
        assertEquals(setOf("gone@example.com"), broken())
    }
}
