package com.calendaralarm

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.calendaralarm.shared.model.AlarmState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 「テストで鳴らす」は、鳴るまでの10秒間、押せずに言葉が変わる (#222) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// NOTE: 設定は LazyColumn なので、下の欄まで描かれるよう画面を高くする
@Config(sdk = [34], qualifiers = "ja-w360dp-h6000dp-mdpi")
class TestRingButtonTest : MainScaffoldTestBase() {
    private val idle = "テストで鳴らす（10秒後）"
    private val waiting = "10秒後に鳴ります"

    private fun timers() = runBlocking {
        db.scheduledInstances().all().count { it.state == AlarmState.PENDING.name && !it.id.startsWith("ev:") }
    }

    @Test
    fun `押した後の10秒は押せず、言葉が変わる`() {
        gate.complete(Unit)
        show()
        compose.onNodeWithText("設定").performClick()
        waitFor(hasText(idle))
        compose.onNode(hasText(idle) and hasClickAction()).performClick()
        waitFor(hasText(waiting))
        compose.onNode(hasText(waiting) and hasClickAction()).assertIsNotEnabled().performClick()
        compose.waitUntil(5_000) { timers() == 1 }
        compose.waitForIdle()
        assertEquals("連打で増えない", 1, timers())
        compose.mainClock.advanceTimeBy(10_500)
        waitFor(hasText(idle))
    }

    @Test
    fun `予約を断られた時は、鳴ると言わずに知らせる`() {
        refuseAlarms = true
        gate.complete(Unit)
        show()
        compose.onNodeWithText("設定").performClick()
        waitFor(hasText(idle))
        compose.onNode(hasText(idle) and hasClickAction()).performClick()
        waitFor(hasText("テストを予約できませんでした。許可を確かめてから、もう一度押してください。"))
        assertEquals("鳴ると言わない", 0, count(hasText(waiting)))
        compose.onNode(hasText(idle) and hasClickAction()).assertIsEnabled()
        assertEquals(0, timers())
    }

    /** BOARD_SHOT_DIR がある時だけ PNG を書き出す */
    private fun shot(tag: String, dark: Boolean = false) {
        gate.complete(Unit)
        show(dark)
        compose.onNodeWithText(activity.getString(R.string.tab_settings)).performClick()
        val button = hasText(activity.getString(R.string.settings_health_test_ring)) and hasClickAction()
        waitFor(button)
        val top = compose.onNode(button).fetchSemanticsNode().boundsInRoot
        compose.onNode(button).performClick()
        waitFor(hasText(activity.getString(R.string.settings_test_ring_pending)))
        compose.waitForIdle()
        val rows = (top.top - 200).toInt()..(top.bottom + 300).toInt()
        BoardShot.save(activity, "settings-$tag-test-ring-${if (dark) "dark" else "light"}", rows)
    }

    @Test
    @Config(qualifiers = "ja-w360dp-h6000dp-xhdpi")
    fun `証跡 日本語 明`() = shot("ja")

    @Test
    @Config(qualifiers = "ja-w360dp-h6000dp-xhdpi")
    fun `証跡 日本語 暗`() = shot("ja", dark = true)

    @Test
    @Config(qualifiers = "en-w360dp-h9000dp-xhdpi", fontScale = 2f)
    fun `証跡 英語の200パーセント`() = shot("en-large-text")
}
