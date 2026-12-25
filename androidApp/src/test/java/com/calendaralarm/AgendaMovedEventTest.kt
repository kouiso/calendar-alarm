package com.calendaralarm

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.data.AlarmRepository
import com.calendaralarm.data.SettingsRepository
import com.calendaralarm.data.calendar.CalendarContractReader
import com.calendaralarm.data.db.AppDatabase
import com.calendaralarm.data.settingsDataStore
import com.calendaralarm.engine.AlarmScheduler
import com.calendaralarm.shared.model.AlarmState
import com.calendaralarm.ui.AgendaScreen
import com.calendaralarm.ui.theme.CalendarAlarmTheme
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * 予定の画面を開いたまま予定の時刻が動いても、古いキーへ指定を書かない (#283)。
 * 繰り返しの予定の指定は新しいキーへ引き継がれないので、古いキーに書くと「鳴らさない」にしても鳴る。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-notnight-mdpi")
class AgendaMovedEventTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repository: AlarmRepository
    private lateinit var scope: CoroutineScope
    private lateinit var controller: ActivityController<ComponentActivity>
    private val start = Clock.System.now().toEpochMilliseconds() + 3 * 3_600_000L
    private val moved = start + 2 * 3_600_000L

    /** 毎週の「会議」の、範囲に入る1回だけを返す端末カレンダー。eventStart が null なら読めない (0件) */
    private class WeeklyEventProvider : ContentProvider() {
        companion object {
            var eventStart: Long? = null
            var broken = false
        }
        override fun onCreate() = true
        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?,
        ): Cursor {
            val path = uri.path.orEmpty()
            if (broken && path.contains("instances")) throw IllegalStateException("provider is down")
            val begin = eventStart
            val row: Map<String, Any?>? = when {
                path.contains("instances") && begin != null -> mapOf(
                    CalendarContract.Instances.EVENT_ID to 1L,
                    CalendarContract.Instances.CALENDAR_ID to 1L,
                    CalendarContract.Instances.TITLE to "会議",
                    CalendarContract.Instances.BEGIN to begin,
                    CalendarContract.Instances.END to begin + 3_600_000L,
                    CalendarContract.Instances.ALL_DAY to 0,
                    CalendarContract.Instances.SELF_ATTENDEE_STATUS to CalendarContract.Attendees.ATTENDEE_STATUS_NONE,
                    CalendarContract.Instances.AVAILABILITY to CalendarContract.Events.AVAILABILITY_BUSY,
                    CalendarContract.Instances.RRULE to "FREQ=WEEKLY",
                )
                path.contains("calendars") -> mapOf(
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
        WeeklyEventProvider.eventStart = start
        WeeklyEventProvider.broken = false
        Robolectric.buildContentProvider(WeeklyEventProvider::class.java).create(CalendarContract.AUTHORITY)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        repository = AlarmRepository(
            db = db,
            scheduler = AlarmScheduler(context),
            calendarReader = CalendarContractReader(context),
            settings = SettingsRepository(context),
            hasCalendarPermission = { true },
            appScope = scope,
        )
        runBlocking { repository.resync("test") }
        controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent { CalendarAlarmTheme(darkTheme = false) { AgendaScreen(repository) } }
        compose.waitUntil(5_000) { count(isToggleable()) == 1 }
    }

    @After
    fun tearDown() {
        // WHY: 画面が記録を読んでいる途中で DB を閉じると、その読み取りが落ちて、関係の無い試験が失敗する
        controller.pause().stop().destroy()
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        db.close()
        runBlocking { context.settingsDataStore.edit { it.clear() } }
    }

    private fun count(matcher: androidx.compose.ui.test.SemanticsMatcher) =
        compose.onAllNodes(matcher).fetchSemanticsNodes().size

    private fun detailIsOpen() = compose.onAllNodesWithText("鳴らさない").fetchSemanticsNodes().isNotEmpty()

    private fun openDetail() {
        compose.onNode(hasText("会議") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { detailIsOpen() }
    }

    private fun moveTo(startMillis: Long?) {
        WeeklyEventProvider.eventStart = startMillis
        runBlocking { repository.resync("event moved") }
    }

    /** 裏の読み直しが済むまで待つ。変わらない事を見る試験では、待っても変わらない事を確かめる */
    private fun settle(done: () -> Boolean) {
        val until = System.currentTimeMillis() + 3_000
        while (!done() && System.currentTimeMillis() < until) {
            Thread.sleep(50)
            // WHY: 別のスレッドから届いた変化は、時計を進めないと画面に入らない
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
    }

    private fun ringingStarts(): List<Long> = runBlocking {
        db.scheduledInstances().all().filter { it.state == AlarmState.PENDING.name }.map { it.triggerAtMillis }
    }

    @Test
    fun 予定が動いたら開いていた詳細を閉じる() {
        openDetail()
        moveTo(moved)
        settle { !detailIsOpen() }
        assertEquals("古い予定の詳細が残っている", false, detailIsOpen())
    }

    @Test
    fun 動いた後の一覧のスイッチは今の予定に効く() {
        moveTo(moved)
        assertEquals(listOf(moved), ringingStarts())
        settle { false }
        compose.onNode(isToggleable()).performSemanticsAction(SemanticsActions.OnClick)
        settle { ringingStarts().isEmpty() }
        assertEquals("鳴らさないにしたのに予約が残った", emptyList<Long>(), ringingStarts())
    }

    @Test
    fun 動いていない予定の詳細は再同期しても閉じない() {
        openDetail()
        moveTo(start)
        settle { !detailIsOpen() }
        assertEquals(true, detailIsOpen())
    }

    /** 0件は「読めなかった」と区別できない */
    @Test
    fun 予定が1件も読めない時は詳細を閉じない() {
        openDetail()
        moveTo(null)
        settle { !detailIsOpen() }
        assertEquals(true, detailIsOpen())
    }

    /** 読み取りが失敗しても画面は落ちず、直った後の再同期で新しい時刻に追いつく */
    @Test
    fun 予定の読み取りが失敗しても一覧と詳細が残り後で読み直せる() {
        openDetail()
        WeeklyEventProvider.broken = true
        moveTo(moved)
        settle { !detailIsOpen() }
        assertEquals(true, detailIsOpen())
        assertEquals("一覧のスイッチが消えた", 1, count(isToggleable()))

        WeeklyEventProvider.broken = false
        moveTo(moved)
        settle { !detailIsOpen() }
        assertEquals("直った後も古い予定の詳細が残っている", false, detailIsOpen())
    }
}
