package jp.calendaralarm.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 画面の試験の道具そのものの試験 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja")
class ScreenTestToolsTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private fun show(content: @Composable () -> Unit) =
        Robolectric.buildActivity(ComponentActivity::class.java).setup().get().setContent(content = content)

    // WHY: assertIsDisplayed は一部だけ見えていても通る
    private fun assertWholeIn(listTag: String, row: SemanticsNodeInteraction) {
        val list = compose.onNode(hasTestTag(listTag)).fetchSemanticsNode().boundsInRoot
        val node = row.fetchSemanticsNode()
        val top = node.positionInRoot.y
        val bottom = top + node.size.height
        assertTrue("行 $top..$bottom が一覧 ${list.top}..${list.bottom} に収まる", top >= list.top - 1f && bottom <= list.bottom + 1f)
    }

    @Test
    fun scrollsTheListThatHoldsTheTarget() {
        show {
            Column {
                LazyColumn(Modifier.height(220.dp)) { items(40) { Text("上 $it", Modifier.height(50.dp)) } }
                LazyColumn(Modifier.height(220.dp).testTag("下")) { items(40) { Text("下 $it", Modifier.height(50.dp)) } }
            }
        }
        // WHY: 5 行目は端だけ見えている。上の一覧を送っても、丸ごと見える所へは来ない
        assertWholeIn("下", compose.scrollIntoView(hasText("下 4")))
        compose.onNode(hasText("上 0")).assertIsDisplayed()
    }

    @Test
    fun findsARowAboveTheCurrentPosition() {
        show {
            LazyColumn(Modifier.height(400.dp).testTag("一覧"), rememberLazyListState(30)) {
                items(40) { Text("行 $it", Modifier.height(50.dp)) }
            }
        }
        assertWholeIn("一覧", compose.scrollIntoView(hasText("行 2")))
    }

    @Test
    fun findsARowThatTheLastScrollBringsIn() {
        show {
            LazyColumn(Modifier.height(400.dp).testTag("一覧")) { items(100) { Text("行 $it", Modifier.height(50.dp)) } }
        }
        // NOTE: 1回に 200dp 送るので、4350dp から始まる 87 行目は 20 回目で初めて見える
        assertWholeIn("一覧", compose.scrollIntoView(hasText("行 87")))
    }

    @Test
    fun refusesATargetThatMatchesTwoNodes() {
        show {
            LazyColumn(Modifier.height(400.dp)) {
                items(40) { Text(if (it == 0 || it == 2) "保存" else "行 $it", Modifier.height(50.dp)) }
            }
        }
        val error = assertThrows(AssertionError::class.java) { compose.scrollIntoView(hasText("保存")) }
        assertTrue(error.message, error.message.orEmpty().contains("2つ以上"))
    }
}
