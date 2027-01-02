package jp.calendaralarm.app

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.provider.CalendarContract
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import jp.calendaralarm.app.data.settingsDataStore
import jp.calendaralarm.app.engine.AlarmReceiver
import jp.calendaralarm.app.engine.AlarmService
import jp.calendaralarm.app.shared.model.AlarmState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 予定を消した後に鳴らない事 (#567) を、カレンダーの読み取り・再同期・AlarmReceiver の本物の経路で確かめる。
 * 差し込んだ答えを使う試験では、キーの形の食い違いや、受け口での確認の抜けを見つけられない
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EventDeletedRingTest {

    private enum class Event { PRESENT, DELETED, MOVED, OCCURRENCE_CANCELED, CALENDAR_GONE }

    /** 予定を 1 件だけ持つカレンダー。[state] で消した・動かした後の見え方に変える */
    private class OneEventCalendar : ContentProvider() {
        companion object {
            @Volatile var state = Event.PRESENT
            @Volatile var start = 0L
            /** null でなければ、開くまで予定の問い合わせに答えない */
            @Volatile var hang: CountDownLatch? = null
        }

        override fun onCreate() = true

        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?,
        ): Cursor {
            val path = uri.path.orEmpty()
            val row: Map<String, Any?>? = when {
                path.contains("instances") -> {
                    hang?.await(20, TimeUnit.SECONDS)
                    instance()
                }
                path.contains("calendars") -> if (state == Event.CALENDAR_GONE) null else mapOf(
                    CalendarContract.Calendars._ID to 1L,
                    CalendarContract.Calendars.CALENDAR_DISPLAY_NAME to "仕事",
                    CalendarContract.Calendars.ACCOUNT_NAME to "work@example.com",
                    CalendarContract.Calendars.CALENDAR_COLOR to 0,
                    CalendarContract.Calendars.IS_PRIMARY to 1,
                    CalendarContract.Calendars.VISIBLE to 1,
                )
                path == "/events" && selection.orEmpty().contains(CalendarContract.Events.ORIGINAL_ID) ->
                    if (state != Event.OCCURRENCE_CANCELED) null else mapOf(
                        CalendarContract.Events.STATUS to CalendarContract.Events.STATUS_CANCELED,
                    )
                path == "/events" -> if (state == Event.DELETED || state == Event.CALENDAR_GONE) null else mapOf(
                    CalendarContract.Events._ID to 1L,
                    CalendarContract.Events.UID_2445 to "uid-1",
                    CalendarContract.Events.DELETED to 0,
                    CalendarContract.Events.STATUS to CalendarContract.Events.STATUS_CONFIRMED,
                )
                else -> null
            }
            val cols = projection?.map { it }?.toTypedArray() ?: emptyArray()
            return MatrixCursor(cols).apply { row?.let { r -> addRow(cols.map { r[it] }.toTypedArray()) } }
        }

        private fun instance(): Map<String, Any?>? {
            val begin = when (state) {
                Event.PRESENT -> start
                Event.MOVED -> start + 3_600_000L
                else -> return null
            }
            return mapOf(
                CalendarContract.Instances.EVENT_ID to 1L,
                CalendarContract.Instances.CALENDAR_ID to 1L,
                CalendarContract.Instances.TITLE to "会議",
                CalendarContract.Instances.DESCRIPTION to "",
                CalendarContract.Instances.EVENT_LOCATION to "",
                CalendarContract.Instances.BEGIN to begin,
                CalendarContract.Instances.END to begin + 1_800_000L,
                CalendarContract.Instances.ALL_DAY to 0,
                CalendarContract.Instances.SELF_ATTENDEE_STATUS to CalendarContract.Attendees.ATTENDEE_STATUS_NONE,
                CalendarContract.Instances.AVAILABILITY to CalendarContract.Events.AVAILABILITY_BUSY,
            )
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }

    private lateinit var app: CalendarAlarmApp
    private val repository get() = app.container.repository
    private val rows get() = app.container.db.scheduledInstances()

    @Before
    fun setup() {
        app = ApplicationProvider.getApplicationContext()
        runBlocking { app.settingsDataStore.edit { it.clear() } }
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALENDAR)
        OneEventCalendar.state = Event.PRESENT
        OneEventCalendar.hang = null
        OneEventCalendar.start = System.currentTimeMillis() + 5 * 60_000L
        Robolectric.buildContentProvider(OneEventCalendar::class.java).create(CalendarContract.AUTHORITY)
        AlarmService.ringingInstanceId.value = null
    }

    @After
    fun tearDown() {
        OneEventCalendar.hang?.countDown()
        OneEventCalendar.hang = null
        AlarmService.ringingInstanceId.value = null
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun state(id: String) = runBlocking { rows.byId(id)?.state }

    private fun audited(action: String) = runBlocking { app.container.db.auditLog().latestByAction(action) != null }

    private fun waitUntil(cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + 8_000
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            if (cond()) return true
            Thread.sleep(20)
        }
        return cond()
    }

    /** 再同期で予約した予定のアラームの id */
    private fun scheduledId(): String = runBlocking {
        repository.resync("test")
        rows.all().single { it.state == AlarmState.PENDING.name }.id
    }

    /** 予定のアラームを鳴らして止め、2 分後の鳴り直しとして予約された行の id を返す */
    private fun reringId(): String = runBlocking {
        val id = scheduledId()
        repository.setState(id, AlarmState.FIRED)
        repository.onDismissed(id)
        rows.all().single { it.state == AlarmState.PENDING.name && it.snoozeSeq == 1 }.id
    }

    private fun fire(id: String) {
        while (shadowOf(app).nextStartedService != null) Unit
        app.sendBroadcast(
            Intent(app, AlarmReceiver::class.java).apply {
                action = AlarmReceiver.ACTION_FIRE
                data = Uri.parse("alarm://instance/$id")
            },
        )
    }

    /** アプリが起こしたサービスのうち、[action] の宛先の id */
    private fun startedFor(action: String): String? =
        generateSequence { shadowOf(app).nextStartedService }
            .firstOrNull { it.action == action }
            ?.getStringExtra(AlarmService.EXTRA_INSTANCE_ID)

    @Test
    fun `予定がある間は、鳴り直しの時刻に鳴動を始める`() {
        val child = reringId()
        fire(child)
        assertTrue("鳴動サービスを起こすこと", waitUntil { startedFor(AlarmService.ACTION_START) == child })
    }

    @Test
    fun `鳴り直しの予約の後に予定を消すと、その時刻に鳴動を始めない`() {
        val child = reringId()
        OneEventCalendar.state = Event.DELETED
        fire(child)
        assertTrue("鳴り直しを取り消すこと", waitUntil { state(child) == AlarmState.CANCELLED.name })
        Thread.sleep(500)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(null, startedFor(AlarmService.ACTION_START))
    }

    @Test
    fun `カレンダーが応答しない時は、鳴り直しを鳴らす`() {
        val child = reringId()
        OneEventCalendar.state = Event.DELETED
        OneEventCalendar.hang = CountDownLatch(1)
        fire(child)
        assertTrue("上限の時間で諦めて鳴らすこと", waitUntil { startedFor(AlarmService.ACTION_START) == child })
    }

    /** [after] に変わった後の再同期で、鳴動中の予定に停止を送ったか */
    private fun stoppedWhileRinging(after: Event): Boolean {
        val id = scheduledId()
        runBlocking { repository.setState(id, AlarmState.FIRED) }
        AlarmService.ringingInstanceId.value = id
        while (shadowOf(app).nextStartedService != null) Unit
        OneEventCalendar.state = after
        runBlocking { repository.resync("calendar change") }
        if (!audited("RING_EVENT_DELETED")) return false
        assertTrue("鳴動中の id を付けて停止を送ること", waitUntil { startedFor(AlarmService.ACTION_DISMISS) == id })
        return true
    }

    @Test
    fun `鳴っている間に予定を消すと、その鳴動を止める`() = assertTrue(stoppedWhileRinging(Event.DELETED))

    @Test
    fun `鳴っている間に繰り返しのその回だけを消しても、その鳴動を止める`() =
        assertTrue(stoppedWhileRinging(Event.OCCURRENCE_CANCELED))

    @Test
    fun `鳴っている間に予定が残っていれば止めない`() = assertFalse(stoppedWhileRinging(Event.PRESENT))

    @Test
    fun `鳴っている間に予定の時刻を動かしただけなら止めない`() = assertFalse(stoppedWhileRinging(Event.MOVED))

    @Test
    fun `カレンダーごと見えなくなった時は鳴動を止めない`() = assertFalse(stoppedWhileRinging(Event.CALENDAR_GONE))

    @Test
    fun `消した予定とは別の鳴動が鳴っている時は止めない`() {
        scheduledId()
        AlarmService.ringingInstanceId.value = "tm:other"
        OneEventCalendar.state = Event.DELETED
        runBlocking { repository.resync("calendar change") }
        assertFalse(audited("RING_EVENT_DELETED"))
    }
}
