package com.calendaralarm

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.shared.model.AccountSetting
import com.calendaralarm.shared.model.CalendarSource
import com.calendaralarm.ui.AccountHeader
import com.calendaralarm.ui.CalendarRow
import com.calendaralarm.ui.SettingsScreen
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 設定のチップや値だけだった行に、何の設定かを示す名前が出る (#482) */
@RunWith(RobolectricTestRunner::class)
// NOTE: 設定は LazyColumn なので、下の方のカードまで描かれるよう画面を高くする
@Config(sdk = [34], qualifiers = "ja-w360dp-h6000dp-mdpi")
class SettingRowNamesTest {

    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private fun show(content: @Composable () -> Unit) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { MaterialTheme { content() } }
    }

    private fun count(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().size

    private fun assertSettingsScreenNames(names: List<String>) {
        val app = ApplicationProvider.getApplicationContext<CalendarAlarmApp>()
        show { SettingsScreen(app.container.repository, app.container.settings) }
        compose.waitUntil(timeoutMillis = 5_000) { count(app.getString(R.string.settings_background_image)) > 0 }
        assertEquals("名前の無い行", emptyList<String>(), names.filter { count(it) != 1 })
    }

    @Test
    fun `テーマ・招待・スヌーズの選択肢・鳴動ログに名前がある`() =
        assertSettingsScreenNames(
            listOf("テーマ", "どの返事の招待を鳴らすか", "鳴動画面で選べるスヌーズ", "鳴動ログ"),
        )

    @Test
    @Config(qualifiers = "en-w360dp-h6000dp-mdpi")
    fun `英語の端末では名前が英語で出る`() =
        assertSettingsScreenNames(
            listOf(
                "Theme", "Which invitations ring, by your reply",
                "Snooze choices on the ringing screen", "Alarm log",
            ),
        )

    @Test
    fun `アカウントの何分前の札に名前がある`() {
        show { Column { AccountHeader("a@example.com", AccountSetting(), appDefaultMinutes = 0, calendarCount = 1, ringingCount = 1, expanded = true, onToggleExpanded = {}, onChange = {}) } }
        compose.waitForIdle()
        assertEquals(1, count("何分前に鳴らすか"))
    }

    @Test
    fun `カレンダーの行を開くと、何分前の札に名前がある`() {
        val calendar = CalendarSource(id = "1", name = "仕事", accountName = "a@example.com", color = 0)
        show { CalendarRow(calendar, pref = null, defaultMinutes = 0, onChange = { _, _, _, _, _ -> }) }
        compose.waitForIdle()
        assertEquals(0, count("何分前に鳴らすか"))
        compose.onNodeWithText("仕事").performClick()
        compose.waitForIdle()
        assertEquals(1, count("何分前に鳴らすか"))
    }
}
