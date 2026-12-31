package jp.calendaralarm.app

import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.ui.AlarmEditScreen
import jp.calendaralarm.app.ui.DateTimeText
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** アラームの編集の時計が端末の12/24時間の設定に従う (#293) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// WHY: 地域の無い en だと、時計の部品の AM/PM が疑似言語 (en-XC) の文言になる
@Config(sdk = [34], qualifiers = "en-rUS-w360dp-h800dp-xxhdpi")
class AlarmEditTimePickerTest {

    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private val app = ApplicationProvider.getApplicationContext<CalendarAlarmApp>()

    private fun useHours(hours: String) {
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, hours)
    }

    private fun count(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().size

    private fun amLabels(hours: String): Int {
        useHours(hours)
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            MaterialTheme {
                AlarmEditScreen(app.container.repository, app.container.settings, alarmId = 0L, onDone = {})
            }
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            count("Once") > 0
        }
        return count("AM")
    }

    @Test
    fun twelveHourShowsAmPm() {
        assertTrue(amLabels("12") >= 1)
    }

    @Test
    fun twentyFourHourHidesAmPm() {
        assertEquals(0, amLabels("24"))
    }

    /** 編集を開いたまま端末の設定を変えて戻ると、時計の形だけが変わり、選んだ時刻は残る */
    @Test
    fun settingChangeSwitchesTheOpenClockAndKeepsTheTime() {
        amLabels("12")
        compose.onNodeWithText("PM").performClick()
        compose.waitForIdle()

        useHours("24")
        DateTimeText.refresh(app)
        // NOTE: 設定の反映は次の描き直しで届く。混んでいると waitForIdle の直後にはまだ届いていない
        compose.waitUntil("AM が残る", timeoutMillis = 5_000) { count("AM") == 0 }
        assertTrue("19時のまま", count("19") >= 1)

        useHours("12")
        DateTimeText.refresh(app)
        compose.waitUntil("AM が戻らない", timeoutMillis = 5_000) { count("AM") >= 1 }
        assertTrue("7時のまま", count("07") >= 1)
    }
}
