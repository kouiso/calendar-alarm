package jp.calendaralarm.app

import android.content.Intent
import android.graphics.Color
import android.os.Build
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 上の時計・電池の印 (#501) と下の帯の3ボタン (#352) が、ダークでもライトでも読める。
 * API 34 以下は上下の帯の色と印の明暗の組、35 以上は下の帯が透明な事を確かめる (後ろの面は design_shot の写真で見る)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34, 35])
class MainActivitySystemBarsTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    @Test
    @Config(qualifiers = "ja-w360dp-h740dp-night-mdpi")
    fun ダークでは下の帯が下タブの面の色で上下の印は明るい() = assertBar(surface = 0xFF12151C.toInt(), darkIcons = false)

    @Test
    @Config(qualifiers = "ja-w360dp-h740dp-notnight-mdpi")
    fun ライトでは下の帯が下タブの面の色で上下の印は暗い() = assertBar(surface = 0xFFFFFFFF.toInt(), darkIcons = true)

    @Suppress("DEPRECATION") // 帯の色を読む方法はこれだけ
    private fun assertBar(surface: Int, darkIcons: Boolean) {
        val window = Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN)).setup().get().window
        compose.waitForIdle()
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        assertEquals("上の時計・電池の印の明暗", darkIcons, bars.isAppearanceLightStatusBars)
        assertEquals("下の帯の印の明暗", darkIcons, bars.isAppearanceLightNavigationBars)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            assertEquals("下の帯が透明でない", Color.TRANSPARENT, window.navigationBarColor)
        } else {
            assertEquals("下の帯の色が下タブの面と違う", surface, window.navigationBarColor)
            val icons = if (darkIcons) Color.BLACK else Color.WHITE
            assertTrue("下の印が帯の上で読めない", ColorUtils.calculateContrast(icons, window.navigationBarColor) >= 4.5)
            assertEquals("上の帯が透けてテーマの白が見える", 0xFF, Color.alpha(window.statusBarColor))
            assertTrue("上の印が帯の上で読めない", ColorUtils.calculateContrast(icons, window.statusBarColor) >= 4.5)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            assertFalse("下の帯に OS の幕がかかる", window.isNavigationBarContrastEnforced)
        }
    }
}
