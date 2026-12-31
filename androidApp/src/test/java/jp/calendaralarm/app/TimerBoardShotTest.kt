package jp.calendaralarm.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.ui.NightTabBar
import jp.calendaralarm.app.ui.NightTabItem
import jp.calendaralarm.app.ui.TimerScreen
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #342: 板 d68/tabs.dc.html の列3 (タイマー) と列4 (ストップウォッチ) をダークとライトで描く (360x740dp)。
 * BOARD_SHOT_DIR がある時だけ PNG を書き出す。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-notnight-mdpi")
class TimerBoardShotTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private fun shot(name: String, prepare: () -> Unit) {
        val app = ApplicationProvider.getApplicationContext<CalendarAlarmApp>()
        val tabs = listOf(NightTabItem("timer", R.string.tab_timer, Icons.Default.Timer))
        for (dark in listOf(true, false)) {
            RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
            val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            controller.get().setContent {
                CalendarAlarmTheme(darkTheme = dark) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Column {
                            Box(Modifier.weight(1f).background(MaterialTheme.colorScheme.background)) {
                                TimerScreen(app.container.repository, app.container.settings)
                            }
                            NightTabBar(tabs, "timer", {})
                        }
                    }
                }
            }
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.onAllNodesWithText("ゆで卵", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            prepare()
            compose.waitForIdle()
            BoardShot.save(controller.get(), "$name-${if (dark) "dark" else "light"}")
            controller.pause().stop().destroy()
        }
    }

    private fun click(text: String) {
        compose.onNodeWithText(text).performClick()
        compose.waitForIdle()
    }

    @Test
    fun タイマー() = shot("timer-timer") {}

    @Test
    fun ストップウォッチ() = shot("timer-stopwatch") {
        click("ストップウォッチ")
        click("開始")
        repeat(2) { click("ラップ") }
        click("停止")
    }
}
