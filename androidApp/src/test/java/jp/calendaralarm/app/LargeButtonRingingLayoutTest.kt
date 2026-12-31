package jp.calendaralarm.app

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.data.db.ScheduledInstanceEntity
import jp.calendaralarm.app.engine.AlarmService
import jp.calendaralarm.app.engine.LARGE_STOP_TAG
import jp.calendaralarm.app.engine.RING_DIAL_TAG
import jp.calendaralarm.app.engine.RingingActivity
import jp.calendaralarm.app.engine.SNOOZE_BUTTON_TAG
import jp.calendaralarm.app.engine.SNOOZE_CHOOSE_TAG
import jp.calendaralarm.app.engine.TITLE_TAG
import jp.calendaralarm.app.shared.model.AlarmInstance
import jp.calendaralarm.app.shared.model.AlarmKind
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 大きいボタンモード (#154) の鳴動画面を盤 p154 の 2 列目に合わせる。
 * スヌーズも停止と同じ大きさ (.bb 124)、「スヌーズ時間を選ぶ」は出さない、
 * 文字盤は dial.sm (176)、予定名は 22。OFF の時は板の通常の形 (スヌーズ64・選ぶ有り・文字盤240) で、予定名は32。
 * 縦を高くして、文字盤が窓の高さで縮められない状態で測る。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja-w360dp-h900dp-mdpi")
class LargeButtonRingingLayoutTest {

    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private lateinit var app: CalendarAlarmApp
    private var scenario: ActivityScenario<RingingActivity>? = null

    private companion object {
        const val ID = "tm:large-layout"
        const val TITLE = "LargeLayoutTitle"
    }

    private fun launch(large: Boolean, waitTag: String) {
        app = ApplicationProvider.getApplicationContext()
        AlarmService.ringingInstanceId.value = null
        runBlocking {
            app.container.settings.setLargeButtons(large)
            app.container.db.scheduledInstances().upsert(
                listOf(ScheduledInstanceEntity.of(AlarmInstance(ID, System.currentTimeMillis(), TITLE, AlarmKind.TIMER))),
            )
        }
        scenario = ActivityScenario.launch(RingingActivity.intent(app, ID))
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(TITLE).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithTag(waitTag).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
    }

    @After
    fun tearDown() {
        scenario?.close()
        AlarmService.ringingInstanceId.value = null
        runBlocking { app.container.settings.setLargeButtons(false) }
    }

    private fun titleFontSizeSp(): Float {
        val node: SemanticsNode = compose.onNodeWithTag(TITLE_TAG).fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.single().layoutInput.style.fontSize.value
    }

    @Test
    fun `大きいボタンではスヌーズが停止と同じ124の高さになる`() {
        launch(large = true, waitTag = LARGE_STOP_TAG)
        compose.onNodeWithTag(SNOOZE_BUTTON_TAG).assertHeightIsEqualTo(124.dp)
        compose.onNodeWithTag(LARGE_STOP_TAG).assertHeightIsEqualTo(124.dp)
        val snooze = compose.onNodeWithTag(SNOOZE_BUTTON_TAG).fetchSemanticsNode().boundsInRoot
        val stop = compose.onNodeWithTag(LARGE_STOP_TAG).fetchSemanticsNode().boundsInRoot
        assertEquals("スヌーズと停止の間", 12f, stop.top - snooze.bottom, 0f)
    }

    @Test
    fun `大きいボタンではスヌーズ時間を選ぶが出ない`() {
        // WHY: 選べる分数は設定から遅れて届く。届く前だけを見て通らないよう、一度出してから大きいボタンへ替える
        launch(large = false, waitTag = SNOOZE_CHOOSE_TAG)
        runBlocking { app.container.settings.setLargeButtons(true) }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag(LARGE_STOP_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(0, compose.onAllNodesWithTag(SNOOZE_CHOOSE_TAG).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("スヌーズ時間を選ぶ", substring = true).fetchSemanticsNodes().size)
    }

    @Test
    fun `大きいボタンでは文字盤が176に縮み、予定名は22になる`() {
        launch(large = true, waitTag = LARGE_STOP_TAG)
        compose.onNodeWithTag(RING_DIAL_TAG).assertWidthIsEqualTo(176.dp)
        assertEquals(22f, titleFontSizeSp(), 0.01f)
    }

    @Test
    fun `通常はスヌーズ64で、スヌーズ時間を選ぶが出て、文字盤は240、予定名は25`() {
        launch(large = false, waitTag = SNOOZE_CHOOSE_TAG)
        compose.onNodeWithTag(SNOOZE_BUTTON_TAG).assertHeightIsEqualTo(64.dp)
        compose.onNodeWithTag(RING_DIAL_TAG).assertWidthIsEqualTo(240.dp)
        assertEquals(25f, titleFontSizeSp(), 0.01f)
    }
}
