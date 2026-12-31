package jp.calendaralarm.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.ui.CLOCK_TAG
import jp.calendaralarm.app.ui.LapRow
import jp.calendaralarm.app.ui.TimerScreen
import jp.calendaralarm.app.ui.clockTicks
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
import jp.calendaralarm.app.ui.theme.OutfitFontFamily
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** タイマーのタブの形 (#342。板 d68/tabs.dc.html の列3・列4) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-notnight-mdpi")
class TimerShapeTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private fun show(content: @Composable () -> Unit) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { CalendarAlarmTheme(darkTheme = false) { content() } }
        compose.waitForIdle()
    }

    private fun showTimer() {
        val app = ApplicationProvider.getApplicationContext<CalendarAlarmApp>()
        show { TimerScreen(app.container.repository, app.container.settings) }
    }

    private fun width(text: String) = compose.onNodeWithText(text).getUnclippedBoundsInRoot().width.value

    @Test
    fun 目盛りは細い60本と太い12本() {
        val ticks = clockTicks()
        val minor = ticks.take(60)
        val major = ticks.drop(60)
        assertEquals(72, ticks.size)
        assertEquals(List(60) { it * 6f }, minor.map { it.angleDeg })
        assertEquals(setOf(listOf(108.5f, 116f, 2.3f)), minor.map { listOf(it.innerRadiusDp, it.outerRadiusDp, it.strokeWidthDp) }.toSet())
        assertEquals(setOf(false), minor.map { it.major }.toSet())
        assertEquals(List(12) { it * 30f }, major.map { it.angleDeg })
        assertEquals(setOf(listOf(102.5f, 116f, 3.8f)), major.map { listOf(it.innerRadiusDp, it.outerRadiusDp, it.strokeWidthDp) }.toSet())
        assertEquals(setOf(true), major.map { it.major }.toSet())
    }

    @Test
    fun 文字盤は248() {
        showTimer()
        val clock = compose.onNodeWithTag(CLOCK_TAG).getUnclippedBoundsInRoot()
        assertEquals(248f, clock.width.value, 0.5f)
        assertEquals(248f, clock.height.value, 0.5f)
    }

    @Test
    fun 選んだ分数は文字盤の中央で前後の数も切れない() {
        showTimer()
        fun centerY(bounds: DpRect) = (bounds.top.value + bounds.bottom.value) / 2
        val clock = centerY(compose.onNodeWithTag(CLOCK_TAG).getUnclippedBoundsInRoot())
        // 選んだ数の行 56 と前後の行 29 の間は 2 なので、前後の行の中央は 28 + 2 + 14.5 離れる
        for ((text, offset) in listOf("4" to -44.5f, "5" to 0f, "6" to 44.5f)) {
            assertEquals(text, clock + offset, centerY(compose.onNodeWithText(text).getUnclippedBoundsInRoot()), 1f)
        }
    }

    @Test
    fun ラップの時間だけOutfit() {
        show { LapRow(2, 190_020L) }
        val text = compose.onNodeWithText("ラップ 2: 3:10.02").fetchSemanticsNode()
            .config[SemanticsProperties.Text].single()
        val span = text.spanStyles.single()
        assertEquals("3:10.02", text.text.substring(span.start, span.end))
        assertEquals(15.sp, span.item.fontSize)
        assertEquals(OutfitFontFamily, span.item.fontFamily)
    }

    @Test
    fun ストップウォッチのボタンは1行で比1_3と1と1() {
        showTimer()
        compose.onNodeWithText("ストップウォッチ").performClick()
        compose.waitForIdle()
        assertEquals(1.3f, width("開始") / width("ラップ"), 0.05f)
        assertEquals(1f, width("リセット") / width("ラップ"), 0.05f)
        val tops = listOf("開始", "ラップ", "リセット").map { compose.onNodeWithText(it).getUnclippedBoundsInRoot().top }
        assertEquals("1行に並ぶ", 1, tops.distinct().size)
    }
}
