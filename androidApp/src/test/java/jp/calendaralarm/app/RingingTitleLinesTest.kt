package jp.calendaralarm.app

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.data.db.ScheduledInstanceEntity
import jp.calendaralarm.app.engine.AlarmService
import jp.calendaralarm.app.engine.RingingActivity
import jp.calendaralarm.app.engine.RingingSlideSpec
import jp.calendaralarm.app.engine.TITLE_TAG
import jp.calendaralarm.app.shared.model.AlarmInstance
import jp.calendaralarm.app.shared.model.AlarmKind
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 鳴動画面の題の行数。題の高さは「行数 x 行の高さ」に固定するが、行数を固定した高さで測ると
 * 1 行ぶんの枠が折り返しを 1 行に切り、2 行になる題が省略記号つきの 1 行になる (CodeRabbit の指摘)。
 * 文字を実際に測る NATIVE の描画で確かめる。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi")
class RingingTitleLinesTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private var scenario: ActivityScenario<RingingActivity>? = null

    @Before
    fun setup() {
        AlarmService.ringingInstanceId.value = null
    }

    @After
    fun tearDown() {
        scenario?.close()
        AlarmService.ringingInstanceId.value = null
    }

    @Test
    fun `2行に折り返す題は、1行に切られず2行ぶんの高さで出る`() {
        val app: CalendarAlarmApp = ApplicationProvider.getApplicationContext()
        val title = "とても長い会議のタイトルがここに入って二行に折り返される場合のための長い題"
        runBlocking {
            app.container.db.scheduledInstances().upsert(
                listOf(ScheduledInstanceEntity.of(AlarmInstance("tm:two", System.currentTimeMillis(), title, AlarmKind.TIMER))),
            )
        }
        scenario = ActivityScenario.launch(RingingActivity.intent(app, "tm:two"))
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()

        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag(TITLE_TAG).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        assertEquals("題は 2 行で出る", 2, results.single().lineCount)
        compose.onNodeWithTag(TITLE_TAG).assertHeightIsEqualTo((RingingSlideSpec.TITLE_LINE_SP * 2).dp)
        scenario!!.onActivity { BoardShot.save(it, "ringing-title-two-lines") }
    }
}
