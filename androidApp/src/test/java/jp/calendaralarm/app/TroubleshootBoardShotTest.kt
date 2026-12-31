package jp.calendaralarm.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.ui.TroubleshootingContent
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
 * #354: 板 p153.dc.html の列1 (上の方) と列2 (下の方) をダークとライトで描く (360x740dp)。
 * BOARD_SHOT_DIR がある時だけ PNG を書き出す。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-notnight-mdpi")
class TroubleshootBoardShotTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    @Test
    fun 列1と列2() {
        val app = ApplicationProvider.getApplicationContext<CalendarAlarmApp>()
        for (dark in listOf(true, false)) {
            RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
            val theme = if (dark) "dark" else "light"
            val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            controller.get().setContent {
                CalendarAlarmTheme(darkTheme = dark) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        TroubleshootingContent(
                            troubleshootBoardItems(app), app.container.settings,
                            onBack = {}, onRecheck = {}, onFix = {}, onShare = {},
                        )
                    }
                }
            }
            compose.settle()
            compose.onNodeWithTag("troubleshoot_calendar").assertExists()
            BoardShot.save(controller.get(), "trouble-col1-$theme")
            compose.scrollIntoView(hasTestTag("share_log_row"))
            BoardShot.save(controller.get(), "trouble-col2-$theme")
            controller.pause().stop().destroy()
        }
    }
}
