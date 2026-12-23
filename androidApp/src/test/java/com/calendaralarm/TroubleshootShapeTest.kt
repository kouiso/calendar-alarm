package com.calendaralarm

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.ui.CheckState
import com.calendaralarm.ui.TROUBLESHOOT_CHECKS_CARD_TAG
import com.calendaralarm.ui.TROUBLESHOOT_FORCE_CARD_TAG
import com.calendaralarm.ui.TroubleshootItem
import com.calendaralarm.ui.TroubleshootingContent
import com.calendaralarm.ui.theme.CalendarAlarmTheme
import com.calendaralarm.ui.theme.NIGHT_DIVIDER_TAG
import com.calendaralarm.ui.troubleshootChipColors
import com.calendaralarm.ui.troubleshootDotTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #354: トラブルシューティングの形 (面・区切り線・札・「設定を開く」・スイッチ) と札の色が
 * 板 p153.dc.html の値になっている事を確かめる。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-mdpi")
class TroubleshootShapeTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule()

    private val app: CalendarAlarmApp = ApplicationProvider.getApplicationContext()

    private fun show(onRecheck: () -> Unit = {}) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            CalendarAlarmTheme(darkTheme = true) {
                TroubleshootingContent(
                    troubleshootBoardItems(app), app.container.settings,
                    onBack = {}, onRecheck = onRecheck, onFix = {}, onShare = {},
                )
            }
        }
        compose.waitForIdle()
    }

    private fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot()

    private fun assertDp(expected: Dp, actual: Dp) = assertEquals(expected.value, actual.value, 1f)

    private fun scrollTo(tag: String) {
        compose.onNodeWithTag("troubleshoot_list").performScrollToNode(hasTestTag(tag))
        compose.waitForIdle()
    }

    @Test
    fun `8つの点検は1つの面で線が7本`() {
        show()
        assertEquals(1, compose.onAllNodesWithTag(TROUBLESHOOT_CHECKS_CARD_TAG).fetchSemanticsNodes().size)
        assertEquals(7, compose.onAllNodesWithTag(NIGHT_DIVIDER_TAG).fetchSemanticsNodes().size)
        val card = bounds(TROUBLESHOOT_CHECKS_CARD_TAG)
        assertDp(16.dp, card.left)
        assertDp(344.dp, card.right)
        assertDp(84.dp, card.top)
    }

    @Test
    fun `札は高さ24で左に点がある`() {
        show()
        compose.onNodeWithTag("troubleshoot_state_exact", useUnmergedTree = true).assertHeightIsEqualTo(24.dp)
        val chip = bounds("troubleshoot_state_exact")
        val dot = bounds(troubleshootDotTag("exact"))
        assertDp(6.dp, dot.right - dot.left)
        assertDp(6.dp, dot.bottom - dot.top)
        assertDp(10.dp, dot.left - chip.left)
        assertDp(328.dp, chip.right)
    }

    @Test
    fun `設定を開くは高さ44以上で左寄せ`() {
        show()
        compose.onNodeWithTag("troubleshoot_open_exact", useUnmergedTree = true).assertHeightIsAtLeast(44.dp)
        assertDp(bounds("troubleshoot_exact").left, bounds("troubleshoot_open_exact").left)
        assertEquals(0, compose.onAllNodesWithTag("troubleshoot_open_calendar", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test
    fun `行の上下の余白は12`() {
        show()
        val row = bounds("troubleshoot_calendar")
        val chip = bounds("troubleshoot_state_calendar")
        assertDp(12.dp, chip.top - row.top)
        val description = compose.onNodeWithText(app.getString(R.string.trouble_calendar_desc), useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        assertDp(12.dp, row.bottom - description.bottom)
        assertDp(4.dp, description.top - chip.bottom)
    }

    @Test
    fun `再チェックは44で押せる`() {
        var rechecked = 0
        show(onRecheck = { rechecked++ })
        compose.onNodeWithTag("troubleshoot_refresh")
            .assertWidthIsEqualTo(44.dp)
            .assertHeightIsEqualTo(44.dp)
            .assertHasClickAction()
            .assert(hasContentDescription(app.getString(R.string.trouble_recheck)))
            .performClick()
        assertEquals(1, rechecked)
    }

    @Test
    fun `強制と共有は12ずつ空けた別の面でスイッチは52と32`() {
        show()
        scrollTo("share_log_row")
        val checks = bounds(TROUBLESHOOT_CHECKS_CARD_TAG)
        val force = bounds(TROUBLESHOOT_FORCE_CARD_TAG)
        val share = bounds("share_log_row")
        assertDp(12.dp, force.top - checks.bottom)
        assertDp(12.dp, share.top - force.bottom)
        assertDp(16.dp, share.left)
        val switch = compose.onNode(isToggleable()).getUnclippedBoundsInRoot()
        assertDp(52.dp, switch.right - switch.left)
        assertDp(32.dp, switch.bottom - switch.top)
        assertDp(14.dp, switch.top - force.top)
        assertDp(328.dp, switch.right)
    }

    @Test
    fun `点検が後から読めても一番上から見える`() {
        var items by mutableStateOf(emptyList<TroubleshootItem>())
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            CalendarAlarmTheme(darkTheme = true) {
                TroubleshootingContent(
                    items, app.container.settings,
                    onBack = {}, onRecheck = {}, onFix = {}, onShare = {},
                )
            }
        }
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithTag(TROUBLESHOOT_CHECKS_CARD_TAG).fetchSemanticsNodes().size)
        items = troubleshootBoardItems(app)
        compose.waitForIdle()
        assertDp(84.dp, bounds(TROUBLESHOOT_CHECKS_CARD_TAG).top)
    }

    private fun assertChipColors(dark: Boolean, expected: Map<CheckState, Pair<Color, Color>>) {
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        val actual = mutableMapOf<CheckState, Pair<Color, Color>>()
        var card = Color.Unspecified
        Robolectric.buildActivity(ComponentActivity::class.java).setup().get().setContent {
            CalendarAlarmTheme(darkTheme = dark) {
                card = MaterialTheme.colorScheme.surfaceContainerLow
                CheckState.entries.forEach { actual[it] = troubleshootChipColors(it) }
            }
        }
        compose.waitForIdle()
        assertEquals(expected, actual)
        for ((state, colors) in actual) {
            val (face, text) = colors
            val on = listOf(text.luminance(), face.compositeOver(card).luminance())
            val ratio = (on.max() + 0.05) / (on.min() + 0.05)
            assertTrue("$state の札のコントラスト比 $ratio", ratio >= 4.5)
        }
    }

    // NOTE: 要対応の面のダークの濃さは #403 が .12 へ直すので、ここでは今の値 .10 を見る
    @Test
    fun `札の色は板の変数の値で読める_ダーク`() = assertChipColors(
        dark = true,
        mapOf(
            CheckState.OK to (Color(0x216FD6A6) to Color(0xFF6FD6A6)),
            CheckState.NG to (Color(0x1AFF8A80) to Color(0xFFFF8A80)),
            CheckState.NA to (Color(0xFF1A1F2A) to Color(0xFF9AA3B2)),
            CheckState.INFO to (Color(0xFF1A1F2A) to Color(0xFF9AA3B2)),
        ),
    )

    @Test
    fun `札の色は板の変数の値で読める_ライト`() = assertChipColors(
        dark = false,
        mapOf(
            CheckState.OK to (Color(0x1A18734B) to Color(0xFF18734B)),
            CheckState.NG to (Color(0xFFFDECEA) to Color(0xFFB3261E)),
            CheckState.NA to (Color(0xFFEDEFF4) to Color(0xFF5B6372)),
            CheckState.INFO to (Color(0xFFEDEFF4) to Color(0xFF5B6372)),
        ),
    )
}
