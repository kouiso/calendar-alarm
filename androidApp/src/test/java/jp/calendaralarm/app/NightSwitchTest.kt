package jp.calendaralarm.app

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.ui.SettingsSection
import jp.calendaralarm.app.ui.SettingsSectionScreen
import jp.calendaralarm.app.ui.theme.AppPalette
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
import jp.calendaralarm.app.ui.theme.NightSwitch
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * #402: スイッチの色を、板の CSS (.sw) の値と画素で比べる。mdpi なので 1dp が 1 画素。
 * BOARD_SHOT_DIR がある時は、前後を見比べる画像も書き出す。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-mdpi")
class NightSwitchTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private lateinit var scheme: ColorScheme

    private fun out(dark: Boolean) = if (dark) Color(0xFF7B8494) else Color(0xFF737B8A)

    private fun show(
        dark: Boolean,
        themeId: String = "default",
        content: @Composable () -> Unit,
    ): ActivityController<ComponentActivity> {
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent {
            CalendarAlarmTheme(themeId = themeId, darkTheme = dark) {
                scheme = MaterialTheme.colorScheme
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, content = content)
            }
        }
        compose.waitForIdle()
        return controller
    }

    private fun ActivityController<ComponentActivity>.finish() {
        // WHY: 壊さないと次の描画で根が2つになり、部品を1つに決められない
        pause().stop().destroy()
    }

    private fun ActivityController<ComponentActivity>.bitmap(): Bitmap {
        val view = get().window.decorView
        return Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }

    private fun assertPixel(what: String, expected: Color, bitmap: Bitmap, x: Float, y: Float) {
        val e = expected.toArgb()
        val a = bitmap.getPixel(x.toInt(), y.toInt())
        val worst = (0..2).maxOf { abs(((e ushr (it * 8)) and 0xFF) - ((a ushr (it * 8)) and 0xFF)) }
        assertTrue("$what: 期待 ${Integer.toHexString(e)} 実際 ${Integer.toHexString(a)}", worst <= 3)
    }

    /** 100dp の面の真ん中に置く。見た目は 52×32 なので左上は (24, 34) */
    @Composable
    private fun Cell(tag: String, content: @Composable () -> Unit) {
        Box(
            Modifier.size(100.dp).background(MaterialTheme.colorScheme.surfaceContainerLow).testTag(tag),
            contentAlignment = Alignment.Center,
        ) { content() }
    }

    private fun assertBoardColors(dark: Boolean, themeId: String) {
        val controller = show(dark, themeId) {
            Column {
                for (enabled in listOf(true, false)) {
                    Row {
                        for (on in listOf(false, true)) {
                            Cell("$on-$enabled") { NightSwitch(checked = on, onCheckedChange = {}, enabled = enabled) }
                        }
                    }
                }
            }
        }
        BoardShot.save(controller.get(), "switch-states-$themeId-${if (dark) "dark" else "light"}")
        val bitmap = controller.bitmap()
        val face = scheme.surfaceContainerLow
        for (enabled in listOf(true, false)) {
            fun seen(c: Color) = if (enabled) c else c.copy(alpha = 0.4f).compositeOver(face)
            val name = "$themeId dark=$dark enabled=$enabled"
            fun at(on: Boolean): Offset =
                compose.onNodeWithTag("$on-$enabled").fetchSemanticsNode().boundsInRoot.topLeft + Offset(24f, 34f)
            val off = at(false)
            assertPixel("$name OFF のつまみ", seen(out(dark)), bitmap, off.x + 16, off.y + 16)
            assertPixel("$name OFF の枠", seen(out(dark)), bitmap, off.x + 26, off.y + 1)
            assertPixel("$name OFF の中は面が透ける", face, bitmap, off.x + 40, off.y + 16)
            val on = at(true)
            assertPixel("$name ON の地", seen(scheme.primary), bitmap, on.x + 8, on.y + 16)
            assertPixel("$name ON の縁", seen(scheme.primary), bitmap, on.x + 26, on.y + 1)
            assertPixel("$name ON のつまみ", seen(scheme.onPrimary), bitmap, on.x + 36, on.y + 16)
        }
        controller.finish()
    }

    @Test
    fun 色は板の値と同じ_ダーク() = listOf("default", "indigo").forEach { assertBoardColors(dark = true, it) }

    @Test
    fun 色は板の値と同じ_ライト() = listOf("default", "indigo").forEach { assertBoardColors(dark = false, it) }

    private fun ratio(a: Color, b: Color): Double {
        val l1 = maxOf(a.luminance(), b.luminance()).toDouble()
        val l2 = minOf(a.luminance(), b.luminance()).toDouble()
        return (l1 + 0.05) / (l2 + 0.05)
    }

    @Test
    fun 枠と地はどの面の上でも3対1以上の差がある() {
        for (dark in listOf(true, false)) {
            for (theme in AppPalette.entries.map { it.id }) {
                show(dark, theme) {}.finish()
                for (face in listOf(scheme.background, scheme.surfaceContainerLow, scheme.surfaceContainerHigh)) {
                    val hex = Integer.toHexString(face.toArgb())
                    assertTrue("OFF $hex ${ratio(out(dark), face)}", ratio(out(dark), face) >= 3.0)
                    assertTrue("ON $theme $hex ${ratio(scheme.primary, face)}", ratio(scheme.primary, face) >= 3.0)
                }
                assertTrue("つまみ $theme", ratio(scheme.onPrimary, scheme.primary) >= 3.0)
            }
        }
    }

    @Test
    fun 役割と状態を読み上げ_見た目より外の48dpまで押せる() {
        var on by mutableStateOf(false)
        var enabled by mutableStateOf(true)
        show(dark = true) {
            Column {
                Cell("cell") { NightSwitch(checked = on, onCheckedChange = { on = it }, enabled = enabled) }
            }
        }
        val node = compose.onNode(isToggleable())
        node.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)).assertIsEnabled().assertIsOff()
        // 見た目の上の端は 34、下の端は 66。48dp の範囲は 26〜74
        compose.onNodeWithTag("cell").performTouchInput { click(Offset(50f, 27f)) }
        node.assertIsOn()
        compose.onNodeWithTag("cell").performTouchInput { click(Offset(50f, 73f)) }
        node.assertIsOff()
        enabled = false
        compose.waitForIdle()
        node.assertIsNotEnabled().assertIsOff()
        compose.onNodeWithTag("cell").performTouchInput { click(Offset(50f, 50f)) }
        node.assertIsOff()
    }

    private fun assertSettingsSwitches(shot: String) {
        val app = ApplicationProvider.getApplicationContext<CalendarAlarmApp>()
        // 画面ごとのスイッチの数。切ったスイッチがある画面だけを見る
        val sections = listOf(SettingsSection.RING_TARGETS to 7, SettingsSection.SOUND to 4, SettingsSection.APPEARANCE to 3)
        for (dark in listOf(true, false)) for ((section, count) in sections) {
            val controller = show(dark) {
                SettingsSectionScreen(section, app.container.repository, app.container.settings, onBack = {})
            }
            compose.waitUntil(5_000) { compose.onAllNodes(isToggleable()).fetchSemanticsNodes().size >= count }
            compose.waitForIdle()
            BoardShot.save(controller.get(), "$shot-${section.key}-${if (dark) "dark" else "light"}")
            val bitmap = controller.bitmap()
            // 行全体が切り替えになる行もあるので、右の端から 52 を見た目の幅とみなす
            val switches: List<Pair<Rect, ToggleableState>> = compose.onAllNodes(isToggleable()).fetchSemanticsNodes()
                .map { it.boundsInRoot to it.config[SemanticsProperties.ToggleableState] }
            assertTrue("OFF のスイッチが1つも無い", switches.any { it.second == ToggleableState.Off })
            for ((bounds, state) in switches) {
                if (state != ToggleableState.Off) continue
                val x = bounds.right - 52
                val y = bounds.center.y
                // 許可が無くて押せない行は薄くなるので、面との差だけを見る
                val thumb = Color(bitmap.getPixel((x + 16).toInt(), y.toInt()))
                val inside = Color(bitmap.getPixel((x + 40).toInt(), y.toInt()))
                assertEquals("y=$y の中が面の色でない", scheme.surfaceContainerLow.toArgb(), inside.toArgb())
                val dim = out(dark).copy(alpha = 0.4f).compositeOver(scheme.surfaceContainerLow)
                assertTrue(
                    "y=$y のつまみ ${Integer.toHexString(thumb.toArgb())}",
                    listOf(out(dark), dim).any { near(it, thumb) },
                )
            }
            val centers = switches.map { it.first.center.y }.sorted()
            for ((a, b) in centers.zipWithNext()) assertTrue("隣のスイッチと押せる範囲が重なる ($a, $b)", b - a >= 48f)
            controller.finish()
        }
    }

    private fun near(a: Color, b: Color): Boolean =
        (0..2).all { abs(((a.toArgb() ushr (it * 8)) and 0xFF) - ((b.toArgb() ushr (it * 8)) and 0xFF)) <= 3 }

    @Test
    @Config(qualifiers = "ja-w360dp-h6000dp-mdpi")
    fun 設定の画面のスイッチも同じ色で_隣と押せる範囲が重ならない() = assertSettingsSwitches("settings")

    @Test
    @Config(qualifiers = "ja-w360dp-h12000dp-mdpi", fontScale = 2f)
    fun 文字を2倍にしても設定の画面のスイッチは潰れない() = assertSettingsSwitches("settings-font2")
}
