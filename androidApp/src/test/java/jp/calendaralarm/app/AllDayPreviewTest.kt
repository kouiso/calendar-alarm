package jp.calendaralarm.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import jp.calendaralarm.app.data.db.CalendarPrefEntity
import jp.calendaralarm.app.shared.model.CalendarSource
import jp.calendaralarm.app.shared.model.EventAction
import jp.calendaralarm.app.ui.ALL_DAY_PREVIEW_TAG
import jp.calendaralarm.app.ui.CalendarRow
import jp.calendaralarm.app.ui.highlightTime
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** カレンダーの「終日」の下に出す、鳴る時刻の見本 (#410) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-mdpi")
class AllDayPreviewTest {

    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private val calendar = CalendarSource(id = "1", name = "仕事", accountName = "a@example.com", color = 0)
    private var pref by mutableStateOf<CalendarPrefEntity?>(CalendarPrefEntity(calendarId = "1", enabled = true, minutesBefore = null))

    private fun open(dark: Boolean = false, defaultMinutes: Int = 0, follows: Boolean = false, start: EventAction = EventAction.ALARM): ComponentActivity {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            CalendarAlarmTheme(darkTheme = dark) {
                Surface(Modifier.fillMaxSize()) {
                    CalendarRow(calendar, pref, defaultMinutes = defaultMinutes, defaultFollowsCalendar = follows, defaultStartAction = start, onChange = { _, _, allDay, _, _ ->
                        if (allDay != null) pref = pref?.copy(allDayMinutes = allDay)
                    })
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("仕事").performClick()
        compose.waitForIdle()
        return activity
    }

    private fun previewCount() = compose.onAllNodesWithTag(ALL_DAY_PREVIEW_TAG).fetchSemanticsNodes().size

    @Test
    fun `終日の時刻を選び直すと、見本の時刻も変わる`() {
        open()
        compose.onNodeWithText("10月28日 (水) 終日「出張」なら").assertExists()
        compose.onNodeWithText("10月28日 9:00 に鳴る").assertExists()

        compose.onNodeWithText("12:00").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("10月28日 12:00 に鳴る").assertExists()
    }

    @Test
    fun `何分前を選んでいる時は、見本もその分だけ早い`() {
        open(defaultMinutes = 10)
        compose.onNodeWithText("10月28日 8:50 に鳴る").assertExists()

        pref = pref?.copy(minutesBefore = 30)
        compose.waitForIdle()
        compose.onNodeWithText("10月28日 8:30 に鳴る").assertExists()
    }

    @Test
    fun `カレンダーの通知どおりの時は、終日の時刻を出す`() {
        open(defaultMinutes = 10, follows = true)
        compose.onNodeWithText("10月28日 9:00 に鳴る").assertExists()

        pref = pref?.copy(minutesBefore = 30)
        compose.waitForIdle()
        compose.onNodeWithText("10月28日 8:30 に鳴る").assertExists()
    }

    @Test
    fun `予定の開始を鳴らさない時は見本を出さない`() {
        open()
        pref = pref?.copy(startAction = "MUTE")
        compose.waitForIdle()
        assertEquals(0, previewCount())
    }

    @Test
    fun `全体の既定が鳴らさないなら、選んでいないカレンダーの見本も出さない`() {
        val chosen = pref
        pref = null
        open(start = EventAction.MUTE)
        assertEquals(0, previewCount())

        pref = chosen
        compose.waitForIdle()
        assertEquals(1, previewCount())
    }

    @Test
    fun `鳴らさない時は見本を出さない`() {
        open()
        assertEquals(1, previewCount())
        pref = pref?.copy(allDayMinutes = -1)
        compose.waitForIdle()
        assertEquals(0, previewCount())
    }

    @Test
    fun `時刻の所だけに色が付く`() {
        val styled = highlightTime("Rings at 9:00 on Oct 28", "9:00", Color.Red)
        assertEquals("Rings at 9:00 on Oct 28", styled.text)
        assertEquals(listOf(9 to 13), styled.spanStyles.map { it.start to it.end })
        assertEquals(Color.Red, styled.spanStyles.single().item.color)
    }

    @Test
    fun `暗い画面の画像`() = BoardShot.save(open(dark = true), "allday-preview-dark")

    @Test
    @Config(qualifiers = "en-w360dp-h740dp-mdpi")
    fun `英語の端末では見本も英語で出る`() {
        BoardShot.save(open(), "allday-preview-en")
        compose.onNodeWithText("Rings at 9:00", substring = true).assertExists()
    }

    @Test
    fun `明るい画面の画像`() {
        BoardShot.save(open(), "allday-preview-light")
    }
}
