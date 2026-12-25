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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.data.AlarmRepository
import com.calendaralarm.data.SettingsRepository
import com.calendaralarm.data.calendar.CalendarContractReader
import com.calendaralarm.data.db.AppDatabase
import com.calendaralarm.data.settingsDataStore
import com.calendaralarm.engine.AlarmScheduler
import com.calendaralarm.ui.theme.CalendarAlarmTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** アプリの枠ごと出して、取り込み直しの印と結果の知らせが画面につながっている事を見る (#222) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-xhdpi")
class ManualSyncScreenTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    /** 「会議」1件だけを返す端末カレンダー。broken なら予定を読めない */
    private class MeetingProvider : ContentProvider() {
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


    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var settings: SettingsRepository
    private lateinit var scope: CoroutineScope
    private lateinit var activity: ComponentActivity
    private var permission = true

    /** 再同期を途中で待たせる門 */
    private val gate = CompletableDeferred<Unit>()

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        runBlocking { context.settingsDataStore.edit { it.clear() } }
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        settings = SettingsRepository(context)
        MeetingProvider.eventStart = System.currentTimeMillis() + 3 * 3_600_000L
        MeetingProvider.broken = false
        Robolectric.buildContentProvider(MeetingProvider::class.java).create(CalendarContract.AUTHORITY)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
        runBlocking { context.settingsDataStore.edit { it.clear() } }
    }

    private fun show(dark: Boolean = false) {
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        val repository = AlarmRepository(
            db = db, scheduler = AlarmScheduler(context), calendarReader = CalendarContractReader(context), settings = settings,
            hasCalendarPermission = { permission }, appScope = scope, restoreGate = gate,
        )
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { CalendarAlarmTheme(darkTheme = dark) { MainScaffold(repository, settings) } }
        waitFor(hasContentDescription(activity.getString(R.string.sync_now)))
    }

    private fun count(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().size
    private fun waitFor(matcher: SemanticsMatcher) = compose.waitUntil(timeoutMillis = 15_000) { count(matcher) > 0 }
    private fun press() = compose.onNodeWithContentDescription(activity.getString(R.string.sync_now)).performClick()

    @Test
    fun `押すとすぐ走っている印に変わり、別のタブへ移っても結果が出る`() {
        show()
        press()
        waitFor(hasContentDescription("取り込み直しています"))
        compose.onNodeWithText("タイマー").performClick()
        gate.complete(Unit)
        val message = "取り込み直しました。アラームを更新しました。"
        waitFor(hasText(message))
        val spoken = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        assertEquals("読み上げに流れる", 1, count(spoken and (hasText(message) or hasAnyDescendant(hasText(message)))))
        compose.onNodeWithText("予定").performClick()
        waitFor(hasContentDescription("予定を取り込み直す"))
    }

    @Test
    fun `カレンダーを読めなかった時は、できたと言わず、もう一度を押すと走り直す`() {
        gate.complete(Unit)
        show()
        MeetingProvider.broken = true
        press()
        waitFor(hasText("カレンダーを読めませんでした。前の予約はそのままです。"))
        assertEquals(0, count(hasText("取り込み直しました", substring = true)))
        MeetingProvider.broken = false
        compose.onNodeWithText("もう一度").performClick()
        waitFor(hasText("取り込み直しました。アラームを更新しました。"))
    }

    @Test
    fun `許可が無い時は、直すから権限の画面へ行ける`() {
        permission = false
        gate.complete(Unit)
        show()
        press()
        waitFor(hasText("カレンダーの許可が無いので、予定を取り込めません。"))
        // NOTE: 許可の足りない帯にも同じ「直す」があるので、知らせの中の物 (後に描かれる方) を押す
        val fixes = compose.onAllNodes(hasText("直す") and hasClickAction())
        fixes[fixes.fetchSemanticsNodes().size - 1].performClick()
        waitFor(hasText(activity.getString(R.string.perm_screen_title)))
    }

    @Test
    fun `長引いている時は1回だけ知らせ、終わったら結果に替わる`() {
        show()
        press()
        waitFor(hasContentDescription("取り込み直しています"))
        compose.mainClock.advanceTimeBy(10_500)
        waitFor(hasText("取り込みに時間がかかっています。終わったら知らせます。"))
        gate.complete(Unit)
        waitFor(hasText("取り込み直しました。アラームを更新しました。"))
        assertEquals(0, count(hasText("取り込みに時間がかかっています。終わったら知らせます。")))
    }

    /** BOARD_SHOT_DIR がある時だけ PNG を書き出す */
    private fun shots(tag: String, dark: Boolean = false) {
        val mode = if (dark) "dark" else "light"
        fun result(name: String, message: Int) {
            press()
            waitFor(hasText(activity.getString(message)))
            // NOTE: 知らせは薄い所から現れるので、出切ってから写す
            compose.mainClock.advanceTimeBy(500)
            compose.waitForIdle()
            BoardShot.save(activity, "agenda-$tag-$name-$mode")
            compose.mainClock.advanceTimeBy(12_000)
            compose.waitForIdle()
        }
        show(dark)
        waitFor(isToggleable())
        BoardShot.save(activity, "agenda-$tag-idle-$mode")
        press()
        waitFor(hasContentDescription(activity.getString(R.string.sync_in_progress)))
        compose.waitForIdle()
        BoardShot.save(activity, "agenda-$tag-running-$mode")
        gate.complete(Unit)
        waitFor(hasText(activity.getString(R.string.sync_done_changed)))
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        BoardShot.save(activity, "agenda-$tag-done-$mode")
        compose.mainClock.advanceTimeBy(12_000)
        compose.waitForIdle()
        MeetingProvider.broken = true
        result("failed", R.string.sync_failed)
        MeetingProvider.broken = false
        permission = false
        result("no-permission", R.string.sync_no_permission)
    }

    @Test
    fun `証跡 日本語 明`() = shots("ja")

    @Test
    fun `証跡 日本語 暗`() = shots("ja", dark = true)

    @Test
    @Config(qualifiers = "en-w360dp-h740dp-xhdpi")
    fun `証跡 英語 明`() = shots("en")

    @Test
    @Config(qualifiers = "en-w360dp-h740dp-xhdpi")
    fun `証跡 英語 暗`() = shots("en", dark = true)

    @Test
    @Config(fontScale = 2f)
    fun `証跡 日本語の200パーセント`() = shots("ja-large-text")

    @Test
    @Config(qualifiers = "en-w360dp-h740dp-xhdpi", fontScale = 2f)
    fun `証跡 英語の200パーセント`() = shots("en-large-text")
}
