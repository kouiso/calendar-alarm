package com.calendaralarm

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.shared.model.InviteFilter
import com.calendaralarm.shared.model.InviteStatus
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Snooze
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import com.calendaralarm.ui.IconChipRow
import com.calendaralarm.ui.InviteFilterRow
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
import org.robolectric.annotation.GraphicsMode

/**
 * 設定の行 (アイコン + チップやスイッチ) が、狭い画面と大きい文字でも全部見えて押せる (#204)。
 * 招待予定のチップ (出席・未定・未回答・辞退) と、同じ部品 (IconChipRow) を使うスヌーズの選択肢 9 枚を見る。
 * 文字幅を実測させるため NATIVE グラフィックスで描く。外側の余白は設定画面のカード (画面 16dp + カード 14dp) と同じにする。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h800dp-xxhdpi", fontScale = 1.3f)
class SettingRowLayoutTest {

    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private val labels = listOf("出席", "未定", "未回答", "辞退")

    private fun show(onToggle: (InviteStatus) -> Unit = {}) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            MaterialTheme {
                Column(Modifier.fillMaxWidth().padding(horizontal = 30.dp)) {
                    InviteFilterRow(InviteFilter(), onToggle)
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `大きい文字でも4枚とも画面の中に収まり、文字が潰れない`() {
        show()
        val rootRight = compose.onRoot().fetchSemanticsNode().boundsInRoot.right
        labels.forEach { label ->
            val b = compose.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue("$label が画面の右端からはみ出さないこと (right=${b.right} root=$rootRight)", b.right <= rootRight)
            // 1 文字ずつに潰れると高さが文字数ぶん伸び、幅が 1 文字ぶんになる
            assertTrue("$label の幅が潰れないこと (width=${b.width} height=${b.height})", b.width > b.height)
        }
    }

    @Test
    fun `右端の辞退も押せて、辞退を切り替える`() {
        var toggled: InviteStatus? = null
        show { toggled = it }
        compose.onNodeWithText("辞退").performClick()
        assertEquals(InviteStatus.DECLINED, toggled)
    }

    private fun showRow(content: @Composable FlowRowScope.() -> Unit) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            MaterialTheme {
                Column(Modifier.fillMaxWidth().padding(horizontal = 30.dp)) {
                    IconChipRow(Icons.Default.Snooze, content)
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `スヌーズの選択肢9枚も折り返して全部見える`() {
        val minutes = listOf(1, 5, 10, 15, 20, 30, 45, 60, 90)
        showRow {
            minutes.forEach { m ->
                FilterChip(selected = m == 10, onClick = {}, label = { Text("${m}分", maxLines = 1) }, modifier = Modifier.padding(end = 4.dp))
            }
        }
        val rootRight = compose.onRoot().fetchSemanticsNode().boundsInRoot.right
        minutes.forEach { m ->
            val b = compose.onNodeWithText("${m}分", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue("${m}分 が画面の中にあること (right=${b.right} root=$rootRight)", b.right <= rootRight)
            assertTrue("${m}分 の幅が潰れないこと (width=${b.width} height=${b.height})", b.width > b.height)
        }
    }

    @Test
    @Config(qualifiers = "en-w360dp-h9000dp-mdpi")
    fun `英語の長い見出しがスイッチに重ならない`() {
        val app = ApplicationProvider.getApplicationContext<CalendarAlarmApp>()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { MaterialTheme { SettingsScreen(app.container.repository, app.container.settings) } }
        val titles = listOf(
            "Gradually increase volume", "Vibration", "Snooze automatically if left ringing", "Mute all alarms",
        )
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(titles.last()).fetchSemanticsNodes().isNotEmpty()
        }
        val switches = compose.onAllNodes(isToggleable()).fetchSemanticsNodes().map { it.boundsInRoot }
        titles.forEach { title ->
            val text = compose.onNodeWithText(title).fetchSemanticsNode().boundsInRoot
            val switch = switches.first { text.center.y in it.top..it.bottom }
            assertTrue("$title (right=${text.right}) がスイッチ (left=${switch.left}) に重なる", text.right <= switch.left)
            assertTrue("$title のスイッチの幅が潰れる (${switch.width})", switch.width >= 52f)
            assertTrue("$title のスイッチがカードの余白へ出る (${switch.right})", switch.right <= 330f)
        }
    }
}
