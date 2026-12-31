package jp.calendaralarm.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import jp.calendaralarm.app.shared.logic.SnoozePresetChoices
import jp.calendaralarm.app.ui.DefaultSnoozeBlock
import jp.calendaralarm.app.ui.SnoozePresetBlock
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 設定の2つのスヌーズの見出し・説明と、選べる数の上限 (#217) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja-w360dp-h800dp-mdpi")
class SnoozeSettingsBlockTest {

    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private val six = listOf(1, 5, 10, 15, 20, 30)
    private val over = "鳴動画面に出るのは、小さい方から6つです。"
    private val none = "1つも選んでいない時は、鳴動画面に「スヌーズ時間を選ぶ」を出しません。"
    private val large = "「鳴動画面を大きいボタンにする」がオンの間は、鳴動画面にこの選択肢は出ません。"

    private fun show(content: @Composable () -> Unit) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { MaterialTheme { Column { content() } } }
        compose.waitForIdle()
    }

    private fun showPresets(selected: List<Int>, largeButtons: Boolean = false): List<List<Int>> {
        val changes = mutableListOf<List<Int>>()
        show { SnoozePresetBlock(selected, largeButtons) { changes += it } }
        return changes
    }

    private fun shownNotes() =
        listOf(over, none, large).filter { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun `2つのスヌーズに見出しと説明が出る`() {
        show {
            DefaultSnoozeBlock(10) {}
            SnoozePresetBlock(listOf(5, 10), false) {}
        }
        listOf(
            "いつものスヌーズ", "鳴動画面で選べるスヌーズ",
            "鳴った時に、あと何分後にもう一度鳴らすかを選べます（6つまで）。",
        ).forEach { compose.onNodeWithText(it).assertExists() }
        assertEquals(emptyList<String>(), shownNotes())
    }

    @Test
    fun `6つ選ぶと残りの札は押せず、選んだ札は外せる`() {
        val changes = showPresets(six)
        listOf("45分", "60分", "90分").forEach { compose.onNodeWithText(it).assertIsNotEnabled() }
        compose.onNodeWithText("5分").performClick()
        assertEquals(listOf(six - 5), changes)
        assertEquals(emptyList<String>(), shownNotes())
    }

    @Test
    fun `5つなら残りの札を足せる`() {
        val changes = showPresets(six - 30)
        compose.onNodeWithText("45分").assertIsEnabled().performClick()
        assertEquals(listOf(listOf(1, 5, 10, 15, 20, 45)), changes)
    }

    @Test
    fun `9つ保存している人には全部を選択中で出し、鳴動画面に出る数を知らせる`() {
        val changes = showPresets(SnoozePresetChoices.all)
        SnoozePresetChoices.all.forEach { compose.onNodeWithText("${it}分").assertIsSelected().assertIsEnabled() }
        assertEquals(listOf(over), shownNotes())
        compose.onNodeWithText("90分").performClick()
        assertEquals(listOf(SnoozePresetChoices.all - 90), changes)
    }

    @Test
    fun `0件と大きいボタンの時は説明の1行が出る`() {
        showPresets(emptyList(), largeButtons = true)
        assertEquals(listOf(none, large), shownNotes())
    }
}
