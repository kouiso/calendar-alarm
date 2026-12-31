package jp.calendaralarm.app

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import jp.calendaralarm.app.shared.logic.RingStatus
import jp.calendaralarm.app.ui.MuteAllBanner
import jp.calendaralarm.app.ui.NextAlarmBanner
import jp.calendaralarm.app.ui.PermissionsScreen
import jp.calendaralarm.app.ui.RING_STATUS_DOT_TAG
import jp.calendaralarm.app.ui.ringStatusWarns
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
import jp.calendaralarm.app.ui.theme.StatusColors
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
import kotlin.math.abs

/** 状態の色と点を板にそろえる (#403。板 d68/home.dc.html・d68/perm.dc.html) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-night-mdpi")
class RingStatusDotTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private lateinit var activity: ComponentActivity

    private fun show(dark: Boolean = true, content: @Composable () -> Unit) {
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            CalendarAlarmTheme(darkTheme = dark) { Surface(color = MaterialTheme.colorScheme.background) { content() } }
        }
        compose.waitForIdle()
    }

    private fun assertPixel(expected: Color, x: Float, y: Float) {
        val decor = activity.window.decorView
        val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bitmap))
        val actual = bitmap.getPixel(x.toInt(), y.toInt())
        for (shift in listOf(16, 8, 0)) {
            val gap = abs(((actual shr shift) and 0xFF) - ((expected.toArgb() shr shift) and 0xFF))
            assertTrue("期待 ${Integer.toHexString(expected.toArgb())} 実際 ${Integer.toHexString(actual)}", gap <= 3)
        }
    }

    private fun assertDot(kind: RingStatus.Kind, expected: Color) {
        show { NextAlarmBanner("定例ミーティング", null, "状態", statusKind = kind) }
        val dot = compose.onNodeWithTag(RING_STATUS_DOT_TAG).getUnclippedBoundsInRoot()
        assertPixel(expected, (dot.left.value + dot.right.value) / 2, (dot.top.value + dot.bottom.value) / 2)
    }

    private fun textColor(text: String): Color {
        val results = mutableListOf<TextLayoutResult>()
        compose.onAllNodesWithText(text, useUnmergedTree = true)[0].fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.single().layoutInput.style.color
    }

    private fun statusColors(): List<Color> {
        lateinit var colors: List<Color>
        show { colors = listOf(StatusColors.warnBackground, StatusColors.okBackground, StatusColors.warn, StatusColors.ok) }
        return colors
    }

    @Test
    fun ダークの状態の色は板の値() =
        assertEquals(listOf(0x1FFF8A80, 0x216FD6A6, 0xFFFF8A80, 0xFF6FD6A6).map { Color(it) }, statusColors())

    @Test
    @Config(qualifiers = "ja-w360dp-h740dp-notnight-mdpi")
    fun ライトの状態の色は板の値() =
        assertEquals(listOf(0xFFFDECEA, 0x1A18734B, 0xFFB3261E, 0xFF18734B).map { Color(it) }, statusColors())

    @Test
    fun 赤くする状態は4つ() = assertEquals(
        setOf(
            RingStatus.Kind.MISSING_PERMISSION, RingStatus.Kind.ALL_MUTED,
            RingStatus.Kind.ALARM_MUTED, RingStatus.Kind.MISSED_RECENTLY,
        ),
        RingStatus.Kind.entries.filter { ringStatusWarns(it) }.toSet(),
    )

    @Test
    fun 許可が足りない時は点が赤() = assertDot(RingStatus.Kind.MISSING_PERMISSION, Color(0xFFFF8A80))

    @Test
    fun 準備ができている時は点が緑() = assertDot(RingStatus.Kind.READY, Color(0xFF6FD6A6))

    @Test
    fun 予約が無い時は点の左に余白を足さない() {
        show { NextAlarmBanner(null, null, "状態", statusKind = RingStatus.Kind.NO_ALARM) }
        assertEquals(18f, compose.onNodeWithTag(RING_STATUS_DOT_TAG).getUnclippedBoundsInRoot().left.value, 0.5f)
    }

    @Test
    fun 予約がある時は輪の分だけ右へ寄せる() {
        show { NextAlarmBanner(null, null, "状態", statusKind = RingStatus.Kind.READY) }
        assertEquals(22f, compose.onNodeWithTag(RING_STATUS_DOT_TAG).getUnclippedBoundsInRoot().left.value, 0.5f)
    }

    @Test
    fun 帯の面と文字は板の赤() {
        show { MuteAllBanner(onUnmute = {}) }
        assertEquals(Color(0xFFFF8A80), textColor("解除"))
        assertEquals(Color(0xFFFF8A80), textColor("すべてのアラームをミュート中です"))
        // 地 #0A0C11 に濃さ 0.12 の赤を重ねた色。角の丸みと文字を避けた上の縁の近く
        assertPixel(Color(0xFF271B1E), 180f, 4f)
    }

    @Test
    fun 未許可の文字は板の赤() {
        show { PermissionsScreen(onBack = {}) }
        assertEquals(Color(0xFFFF8A80), textColor("未許可"))
    }

    @Test
    @Config(qualifiers = "ja-w360dp-h740dp-notnight-mdpi")
    fun ライトの未許可の文字は板の赤() {
        show(dark = false) { PermissionsScreen(onBack = {}) }
        assertEquals(Color(0xFFB3261E), textColor("未許可"))
    }
}
