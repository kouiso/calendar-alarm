package com.calendaralarm

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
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

    @Test
    fun scrollsTheListThatHoldsTheTarget() {
        show {
            Column {
                LazyColumn(Modifier.height(220.dp)) { items(40) { Text("上 $it", Modifier.height(50.dp)) } }
                LazyColumn(Modifier.height(220.dp)) { items(40) { Text("下 $it", Modifier.height(50.dp)) } }
            }
        }
        // WHY: 5 行目は端だけ見えている。上の一覧を送っても、丸ごと見える所へは来ない
        compose.scrollIntoView(hasText("下 4")).assertIsDisplayed()
        compose.onNode(hasText("上 0")).assertIsDisplayed()
    }

    @Test
    fun findsARowAboveTheCurrentPosition() {
        show {
            LazyColumn(Modifier.height(400.dp), rememberLazyListState(30)) {
                items(40) { Text("行 $it", Modifier.height(50.dp)) }
            }
        }
        compose.scrollIntoView(hasText("行 2")).assertIsDisplayed()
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
