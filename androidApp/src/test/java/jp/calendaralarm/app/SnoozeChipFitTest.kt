package jp.calendaralarm.app

import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.TextView
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.toSize
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.data.db.ScheduledInstanceEntity
import jp.calendaralarm.app.engine.AlarmService
import jp.calendaralarm.app.engine.RingingActivity
import jp.calendaralarm.app.engine.RingingOverlay
import jp.calendaralarm.app.engine.SLIDE_TRACK_TAG
import jp.calendaralarm.app.engine.SNOOZE_CHOOSE_TAG
import jp.calendaralarm.app.shared.model.AlarmInstance
import jp.calendaralarm.app.shared.model.AlarmKind
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** スヌーズの札が、英語でも文字を大きくしても、1行で切れずに出て、横に送れば全部に届くこと (#292) */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SnoozeChipFitTest(private val lang: String, private val fontScale: Float) {

    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private var scenario: ActivityScenario<RingingActivity>? = null
    private val labels = listOf(5, 10, 15, 30, 45, 60).map { if (lang == "ja") "+${it}分" else "+$it min" }

    companion object {
        private const val WIDTH = 360

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun params() = listOf("ja", "en").flatMap { l -> listOf(1f, 1.3f, 2f).map { arrayOf<Any>(l, it) } }
    }

    private fun app(): CalendarAlarmApp {
        RuntimeEnvironment.setQualifiers("$lang-w360dp-h740dp-mdpi")
        RuntimeEnvironment.setFontScale(fontScale)
        AlarmService.ringingInstanceId.value = null
        return ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        scenario?.close()
        AlarmService.ringingInstanceId.value = null
        RuntimeEnvironment.setFontScale(1f)
    }

    private fun chip(label: String): SemanticsMatcher = hasClickAction() and hasAnyDescendant(hasText(label))

    // WHY: boundsInRoot は、送って隠れた分を切り取った大きさを返す
    private fun boundsOf(matcher: SemanticsMatcher): Rect =
        compose.onNode(matcher, useUnmergedTree = true).fetchSemanticsNode().let { Rect(it.positionInRoot, it.size.toSize()) }

    private val chipScroll = SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)

    // WHY: StandardTestDispatcher では時計を進めるまで送りが動かない。performScrollTo は進めずに繰り返し、メモリが尽きる
    private fun scrollTo(label: String) {
        val nodes = compose.onAllNodes(chipScroll, useUnmergedTree = true)
        assertEquals("横に送れる列の数", 1, nodes.fetchSemanticsNodes().size)
        val delta = boundsOf(chip(label)).right - nodes[0].fetchSemanticsNode().boundsInRoot.right
        if (delta <= 0f) return
        nodes[0].performSemanticsAction(SemanticsActions.ScrollBy) { it(delta, 0f) }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    @Test
    fun `鳴動画面`() {
        val app = app()
        runBlocking {
            app.container.db.scheduledInstances().upsert(
                listOf(ScheduledInstanceEntity.of(AlarmInstance("tm:chip", System.currentTimeMillis(), "Chip", AlarmKind.TIMER))),
            )
        }
        scenario = ActivityScenario.launch(RingingActivity.intent(app, "tm:chip"))
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag(SLIDE_TRACK_TAG, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithTag(SNOOZE_CHOOSE_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        val stopBefore = boundsOf(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, SLIDE_TRACK_TAG))
        compose.onNodeWithTag(SNOOZE_CHOOSE_TAG).performClick()
        // WHY: 停止のつまみは設定を読む前から出る。札は設定が届いてから出るので、6枚そろうまで待つ
        compose.waitUntil("札が6枚そろう", 5_000) { labels.all { compose.onAllNodes(chip(it), useUnmergedTree = true).fetchSemanticsNodes().size == 1 } }
        assertEquals(
            "停止の位置は札を開いても動かない", stopBefore,
            boundsOf(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, SLIDE_TRACK_TAG)),
        )

        if (lang == "ja" && fontScale == 1f) {
            // WHY: 312dp から間の 6dp x 5 を引いて 6 等分した幅。英語のために日本語の並びを変えない
            assertEquals(List(6) { 47f }, labels.map { boundsOf(chip(it)).width })
            assertEquals("日本語の既定の大きさでは横に送らない", 0, compose.onAllNodes(chipScroll, useUnmergedTree = true).fetchSemanticsNodes().size)
        }
        labels.forEach { label ->
            if (lang != "ja" || fontScale != 1f) scrollTo(label)
            val box = boundsOf(chip(label))
            val node = compose.onNode(hasText(label), useUnmergedTree = true).fetchSemanticsNode()
            val layouts = mutableListOf<TextLayoutResult>()
            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)!!.action!!(layouts)
            val text = layouts.single()
            assertEquals("$label の行数", 1, text.lineCount)
            assertEquals("$label の文字の大きさ", 13f, text.layoutInput.style.fontSize.value, 0f)
            assertEquals("$label が途中で切れる", label.length, text.getLineEnd(0, visibleEnd = true))
            assertTrue(
                "$label の幅が足りない: ${text.multiParagraph.intrinsics.maxIntrinsicWidth} > ${box.width}",
                text.multiParagraph.intrinsics.maxIntrinsicWidth <= box.width,
            )
            assertEquals("$label の札の高さ", 40f, box.height, 0f)
            // WHY: 行の高さは文字の上下の空きを含む。切れるかどうかは、下線より下も含む文字の枠で見る
            val base = node.positionInRoot.y + text.firstBaseline
            assertTrue("$label の上が切れる: $base $box", base - 13 * fontScale >= box.top)
            assertTrue("$label の下が切れる: $base $box", base + 13 * fontScale * 0.25f <= box.bottom)
            assertTrue("$label に届かない: $box", box.left >= 0f && box.right <= WIDTH)
        }
    }

    @Test
    fun `重ねて出す停止画面`() {
        val root = RingingOverlay.buildView(app(), "tm:chip", "Chip", 10, listOf(5, 10, 15, 30, 45, 60)) as ViewGroup
        fun layout() {
            root.measure(
                View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(740, View.MeasureSpec.EXACTLY),
            )
            root.layout(0, 0, WIDTH, 740)
        }
        layout()
        val stop = root.findViewWithTag<View>(SLIDE_TRACK_TAG)
        val stopBefore = stop.top
        root.findViewWithTag<View>(SNOOZE_CHOOSE_TAG).performClick()
        layout()
        assertEquals("停止の位置は札を開いても動かない", stopBefore, stop.top)

        val scroll = (0 until root.childCount).map(root::getChildAt).filterIsInstance<HorizontalScrollView>().single()
        val row = scroll.getChildAt(0) as ViewGroup
        val chips = (0 until row.childCount).map { row.getChildAt(it) as TextView }
        assertEquals(labels, chips.map { it.text.toString() })
        if (lang == "ja" && fontScale == 1f) assertEquals(List(6) { 47 }, chips.map { it.width })
        chips.forEach { chip ->
            assertEquals("${chip.text} の行数", 1, chip.lineCount)
            assertEquals("${chip.text} の札の高さ", 40, chip.height)
            assertTrue("${chip.text} の幅が足りない: ${chip.width}", chip.layout.getLineWidth(0) <= chip.width - chip.paddingLeft - chip.paddingRight)
            assertTrue("${chip.text} の高さが足りない: ${chip.layout.height}", chip.layout.height <= chip.height)
        }
        scroll.scrollTo(Int.MAX_VALUE / 2, 0)
        assertTrue("最後の札に届かない", chips.last().right - scroll.scrollX <= scroll.width)
    }
}
