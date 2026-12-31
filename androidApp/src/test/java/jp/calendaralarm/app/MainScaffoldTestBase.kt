package jp.calendaralarm.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.provider.CalendarContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.data.AlarmRepository
import jp.calendaralarm.app.data.SettingsRepository
import jp.calendaralarm.app.data.calendar.CalendarContractReader
import jp.calendaralarm.app.data.db.AppDatabase
import jp.calendaralarm.app.data.settingsDataStore
import jp.calendaralarm.app.engine.AlarmScheduler
import jp.calendaralarm.app.shared.model.AlarmInstance
import jp.calendaralarm.app.ui.PermissionAsker
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController

/** アプリの枠ごと画面を出す試験の土台。端末カレンダーは「会議」1件だけを返す */
abstract class MainScaffoldTestBase {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    /** 「会議」1件だけを返す端末カレンダー。broken なら予定を読めない */
    protected class MeetingProvider : ContentProvider() {
        companion object {
            var eventStart = 0L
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
                path.contains("instances") -> mapOf(
                    CalendarContract.Instances.EVENT_ID to 1L,
                    CalendarContract.Instances.CALENDAR_ID to 1L,
                    CalendarContract.Instances.TITLE to "会議",
                    CalendarContract.Instances.BEGIN to begin,
                    CalendarContract.Instances.END to begin + 3_600_000L,
                    CalendarContract.Instances.ALL_DAY to 0,
                    CalendarContract.Instances.SELF_ATTENDEE_STATUS to CalendarContract.Attendees.ATTENDEE_STATUS_NONE,
                    CalendarContract.Instances.AVAILABILITY to CalendarContract.Events.AVAILABILITY_BUSY,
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


    protected lateinit var context: Context
    private lateinit var testDb: ScreenTestDb
    protected val db: AppDatabase get() = testDb.db
    protected lateinit var settings: SettingsRepository
    protected lateinit var scope: CoroutineScope
    protected lateinit var repository: AlarmRepository
    protected lateinit var activity: ComponentActivity
    private var controller: ActivityController<ComponentActivity>? = null
    protected var permission = true

    /** true = OS がアラームの予約を断る */
    protected var refuseAlarms = false

    /** true = 許可を頼むシートも一緒に出す */
    protected var askPermissions = false

    /** 再同期を途中で待たせる門 */
    protected val gate = CompletableDeferred<Unit>()

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        runBlocking { context.settingsDataStore.edit { it.clear() } }
        testDb = ScreenTestDb(context)
        settings = SettingsRepository(context)
        MeetingProvider.eventStart = System.currentTimeMillis() + 3 * 3_600_000L
        MeetingProvider.broken = false
        Robolectric.buildContentProvider(MeetingProvider::class.java).create(CalendarContract.AUTHORITY)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun tearDown() {
        controller?.pause()?.stop()?.destroy()
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        testDb.close()
        runBlocking { context.settingsDataStore.edit { it.clear() } }
    }

    protected fun show(dark: Boolean = false) {
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        val scheduler = object : AlarmScheduler(context) {
            override fun schedule(instance: AlarmInstance) = !refuseAlarms && super.schedule(instance)
        }
        repository = AlarmRepository(
            db = db, scheduler = scheduler, calendarReader = CalendarContractReader(context), settings = settings,
            hasCalendarPermission = { permission }, appScope = scope, restoreGate = gate,
        )
        open(state = null, dark)
    }

    /** 画面を閉じて、同じプロセスのまま開き直す。[rotated] なら画面の回転と同じく、画面の状態を引き継ぐ。[sign] は開いた画面の目印 */
    protected fun reopen(rotated: Boolean = false, sign: SemanticsMatcher = syncNow()) {
        val state = Bundle()
        val shown = checkNotNull(controller)
        if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) shown.pause().stop()
        shown.saveInstanceState(state).destroy()
        open(state.takeIf { rotated }, dark = false, sign)
    }

    private fun syncNow() = hasContentDescription(activity.getString(R.string.sync_now))

    private fun open(state: Bundle?, dark: Boolean, sign: SemanticsMatcher? = null) {
        val shown = Robolectric.buildActivity(ComponentActivity::class.java).let { if (state == null) it.setup() else it.setup(state) }
        controller = shown
        activity = shown.get()
        activity.setContent {
            CalendarAlarmTheme(darkTheme = dark) {
                val snackbar = remember { SnackbarHostState() }
                MainScaffold(repository, settings, snackbar)
                if (askPermissions) PermissionAsker(repository, snackbar)
            }
        }
        waitFor(sign ?: syncNow())
    }

    /** ホームへ出た時と同じ。画面は壊れずに残る */
    protected fun goHome() {
        checkNotNull(controller).pause().stop()
    }

    /** ホームから、壊れずに残っていた同じ画面へ戻った時と同じ */
    protected fun comeBack() {
        checkNotNull(controller).start().resume()
    }

    /** 設定の画面へ行って戻った時と同じ */
    protected fun leaveAndReturn() {
        checkNotNull(controller).pause().resume()
    }

    protected fun count(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().size
    protected fun waitFor(matcher: SemanticsMatcher) = compose.waitUntil(timeoutMillis = 15_000) { count(matcher) > 0 }
}
