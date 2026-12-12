package com.calendaralarm

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import com.calendaralarm.ui.SettingsScreen
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Open-Meteo の利用条件（CC-BY 4.0）が求める出典の表示が、設定の天気の行の下に出る (#448)。
 * 直す前は札の node が無く落ちる。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja-w360dp-h4000dp-mdpi")
class WeatherAttributionTest {

    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    @Test
    fun `設定の天気の下に提供元の名前が出る`() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<CalendarAlarmApp>()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            MaterialTheme { SettingsScreen(app.container.repository, app.container.settings) }
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("鳴動画面").fetchSemanticsNodes().isNotEmpty()
        }
        val nodes = compose.onAllNodesWithTag("weather_attribution").fetchSemanticsNodes()
        assertEquals("weather_attribution の札は1つ", 1, nodes.size)
        assertTrue(
            compose.onAllNodesWithText("天気のデータ: Open-Meteo.com").fetchSemanticsNodes().isNotEmpty(),
        )
    }
}
