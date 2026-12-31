package jp.calendaralarm.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.data.AlarmRepository
import jp.calendaralarm.app.data.SettingsRepository
import jp.calendaralarm.app.data.calendar.CalendarContractReader
import jp.calendaralarm.app.data.settingsDataStore
import jp.calendaralarm.app.engine.AlarmScheduler
import jp.calendaralarm.app.ui.SettingsSection
import jp.calendaralarm.app.ui.SettingsSectionScreen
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 設定の画面の中で、3つの操作の行がカレンダーの欄の最後に置かれ、取り込みの状態とつながる (#218) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// NOTE: 設定は LazyColumn なので、カレンダーの欄まで描かれるよう画面を高くする
@Config(sdk = [34], qualifiers = "ja-w360dp-h6000dp-mdpi")
class CalendarActionsScreenTest {

    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private class CalendarsProvider : ContentProvider() {
        companion object {
            var names: List<String> = emptyList()
            var broken = false
        }
        override fun onCreate() = true
        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?,
        ): Cursor {
            if (broken) throw IllegalStateException("provider is down")
            val columns = projection.orEmpty()
            val cursor = MatrixCursor(columns)
            if (uri.path.orEmpty().contains("calendars")) names.forEachIndexed { i, name ->
                val row = mapOf(
                    CalendarContract.Calendars._ID to i + 1L,
                    CalendarContract.Calendars.CALENDAR_DISPLAY_NAME to name,
                    CalendarContract.Calendars.ACCOUNT_NAME to "work@example.com",
                    CalendarContract.Calendars.ACCOUNT_TYPE to "com.google",
                    CalendarContract.Calendars._SYNC_ID to name,
                    CalendarContract.Calendars.CALENDAR_COLOR to 0xFF3366CC.toInt(),
                    CalendarContract.Calendars.IS_PRIMARY to 1,
                    CalendarContract.Calendars.VISIBLE to 1,
                )
                cursor.addRow(columns.map { row[it] })
            }
            return cursor
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }

    private lateinit var context: Context
    private lateinit var testDb: ScreenTestDb
    private lateinit var settings: SettingsRepository
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var controller: ActivityController<ComponentActivity>? = null

    /** 再同期を途中で待たせる門。開けると先へ進み、例外を入れると再同期が失敗する */
    private val gate = CompletableDeferred<Unit>()

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        runBlocking { context.settingsDataStore.edit { it.clear() } }
        testDb = ScreenTestDb(context)
        settings = SettingsRepository(context)
        CalendarsProvider.names = listOf("仕事")
        CalendarsProvider.broken = false
        Robolectric.buildContentProvider(CalendarsProvider::class.java).create(CalendarContract.AUTHORITY)
    }

    @After
    fun tearDown() {
        controller?.pause()?.stop()?.destroy()
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        testDb.close()
        runBlocking { context.settingsDataStore.edit { it.clear() } }
    }

    private fun count(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size

    private fun waitFor(text: String) = compose.waitUntil(timeoutMillis = 10_000) { count(text) > 0 }

    private fun showSettings(dark: Boolean = false): ComponentActivity {
        val repository = AlarmRepository(
            db = testDb.db, scheduler = AlarmScheduler(context), calendarReader = CalendarContractReader(context), settings = settings,
            hasCalendarPermission = { true }, appScope = scope, restoreGate = gate,
        )
        val shown = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller = shown
        val activity = shown.get()
        activity.setContent {
            CalendarAlarmTheme(darkTheme = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    SettingsSectionScreen(SettingsSection.CALENDARS, repository, settings, onBack = {})
                }
            }
        }
        return activity
    }

    private fun top(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top

    @Test
    fun `3つの操作はカレンダーの一覧のすぐ下にあり、印だけの操作と重なる入口は無い`() {
        showSettings()
        waitFor("仕事")
        val rows = listOf("仕事", "端末にアカウントを追加", "今すぐ取り込み直す", "取り込みについて").map(::top)
        assertEquals("上からの並び", rows.sorted(), rows)
        assertEquals("Google だけの入口", 0, count("Google アカウントを追加"))
        listOf("アカウントを追加", "取り込みの説明", "今すぐ再同期").forEach {
            assertEquals(it, 0, compose.onAllNodesWithContentDescription(it).fetchSemanticsNodes().size)
        }
    }

    @Test
    fun `取り込み直すと、走っている間は押せず、終わると時刻と新しいカレンダーが出る`() {
        showSettings()
        waitFor("仕事")
        compose.onNodeWithText("今すぐ取り込み直す").performClick()
        waitFor("取り込み直しています…")
        compose.onNodeWithText("取り込み直しています…").assertIsNotEnabled()
        CalendarsProvider.names = listOf("仕事", "家族")
        gate.complete(Unit)
        waitFor("取り込み直しました（")
        waitFor("家族")
        assertEquals(0, count("取り込み直しています…"))
    }

    @Test
    fun `取り込みが例外で終わると、もう一度押せる形で失敗を出す`() {
        showSettings()
        waitFor("仕事")
        gate.completeExceptionally(IllegalStateException("resync failed"))
        compose.onNodeWithText("今すぐ取り込み直す").performClick()
        waitFor("取り込み直せませんでした。もう一度押してください。")
        assertEquals(1, count("今すぐ取り込み直す"))
        assertEquals(0, count("取り込み直しました"))
    }

    @Test
    fun `カレンダーを読めなくなっても画面は落ちず、一覧を残して失敗を出す`() {
        gate.complete(Unit)
        showSettings()
        waitFor("仕事")
        CalendarsProvider.broken = true
        compose.onNodeWithText("今すぐ取り込み直す").performClick()
        waitFor("カレンダーを読めませんでした。前の予約はそのままです。")
        // NOTE: 一覧の読み直しは失敗の表示より後に裏で終わる。落ちるならここで落ちる
        repeat(20) {
            Thread.sleep(25)
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        assertTrue(count("仕事") > 0)
    }

    @Test
    fun `カレンダーが1つも無い時も、アカウントを足す行がある`() {
        CalendarsProvider.names = emptyList()
        showSettings()
        waitFor("端末にアカウントを追加")
        assertEquals(1, count("今すぐ取り込み直す"))
    }

    @Test
    fun `取り込みについてを押すと説明が開く`() {
        showSettings()
        // WHY: 一覧が後から出ると行が下へずれる。出そろう前に押すと、ずれる前の場所を押してしまう
        waitFor("仕事")
        compose.onNodeWithText("取り込みについて").performClick()
        waitFor("「カレンダーと同期」をオン")
        assertTrue(count("閉じる") > 0)
    }

    /** 設定の画面の中での見た目の証跡。カレンダーの欄から次の欄の頭までを切り出す。BOARD_SHOT_DIR がある時だけ PNG を書き出す */
    private fun shotScreen(tag: String, dark: Boolean = false) {
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        val activity = showSettings(dark)
        waitFor("work@example.com")
        waitFor(activity.getString(R.string.settings_calendar_about))
        val density = activity.resources.displayMetrics.density
        fun y(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().first().boundsInRoot
        val from = y("work@example.com").top - 40 * density
        val to = y(activity.getString(R.string.settings_calendar_about)).bottom + 120 * density
        BoardShot.save(activity, "settings-calendar-$tag-${if (dark) "dark" else "light"}", from.toInt()..to.toInt())
    }

    @Test
    @Config(qualifiers = "ja-w360dp-h6000dp-xhdpi")
    fun `画面の証跡 日本語 明`() = shotScreen("ja")

    @Test
    @Config(qualifiers = "ja-w360dp-h6000dp-xhdpi")
    fun `画面の証跡 日本語 暗`() = shotScreen("ja", dark = true)

    @Test
    @Config(qualifiers = "en-w360dp-h6000dp-xhdpi")
    fun `画面の証跡 英語 明`() = shotScreen("en")

    @Test
    @Config(qualifiers = "en-w360dp-h6000dp-xhdpi")
    fun `画面の証跡 英語 暗`() = shotScreen("en", dark = true)

    @Test
    @Config(qualifiers = "ja-w360dp-h9000dp-xhdpi", fontScale = 2f)
    fun `画面の証跡 日本語の200パーセント`() = shotScreen("ja-large-text")

    @Test
    @Config(qualifiers = "en-w360dp-h9000dp-xhdpi", fontScale = 2f)
    fun `画面の証跡 英語の200パーセント`() = shotScreen("en-large-text")
}
