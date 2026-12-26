package com.calendaralarm

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import com.calendaralarm.ui.WeatherBackdrop
import com.calendaralarm.ui.baseGradientStops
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

/** 鳴動画面の天気の下地 (#417。板 p152 列1) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-mdpi")
class WeatherBackdropStopsTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private val screen = Color(0xFF0A0C11)

    @Test
    fun 晴れの日中は板の3色で70パーセントから下は背景の色() {
        for (code in listOf(0, 1)) {
            assertEquals(
                listOf(0f to Color(0xFF1B2C47), 0.38f to Color(0xFF101826), 0.7f to screen),
                baseGradientStops(code, isDay = true),
            )
        }
    }

    @Test
    fun ほかの天気は前の2色を0と38パーセントに置き70パーセントで背景の色() {
        val expected = mapOf(
            (0 to false) to (0xFF1B1B3A to 0xFF06060F),
            (3 to true) to (0xFF3A4160 to 0xFF14161F),
            (45 to true) to (0xFF3F4150 to 0xFF191A20),
            (61 to true) to (0xFF24314F to 0xFF0A0D18),
            (80 to true) to (0xFF24314F to 0xFF0A0D18),
            (71 to true) to (0xFF39415C to 0xFF111320),
            (95 to true) to (0xFF232338 to 0xFF08080F),
            (999 to true) to (0xFF1B1B3A to 0xFF0B0B12),
        )
        for ((weather, colors) in expected) {
            assertEquals(
                "$weather",
                listOf(0f to Color(colors.first), 0.38f to Color(colors.second), 0.7f to screen),
                baseGradientStops(weather.first, weather.second),
            )
        }
    }

    private fun draw(name: String, code: Int, isDay: Boolean): Bitmap {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        activity.setContent { WeatherBackdrop(code, isDay) }
        compose.waitForIdle()
        val decor = activity.window.decorView
        val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bitmap))
        BoardShot.save(activity, "weather-$name")
        controller.pause().stop().destroy()
        return bitmap
    }

    private fun assertPixel(bitmap: Bitmap, y: Int, expected: Color) {
        // 日の光は右上に乗るので、左端の列は下地の色だけになる
        val actual = bitmap.getPixel(10, y)
        assertTrue("y=$y 期待 ${Integer.toHexString(expected.toArgb())} 実際 ${Integer.toHexString(actual)}", near(actual, expected))
    }

    private fun near(actual: Int, expected: Color): Boolean = listOf(16, 8, 0).all { shift ->
        abs(((actual shr shift) and 0xFF) - ((expected.toArgb() shr shift) and 0xFF)) <= 3
    }

    @Test
    fun 晴れの日中の下地の画像() {
        val bitmap = draw("clear-day", 0, isDay = true)
        assertPixel(bitmap, 0, Color(0xFF1B2C47))
        assertPixel(bitmap, 281, Color(0xFF101826))
        assertPixel(bitmap, 600, screen)
    }

    // NOTE: 雷は稲光が画面全体を明るくする瞬間に当たるので、色の値の試験だけで見る
    @Test
    fun ほかの天気も下の3割は背景の色() {
        for ((name, code, isDay) in listOf(
            Triple("clear-night", 0, false), Triple("cloudy", 3, true), Triple("fog", 45, true),
            Triple("rain", 61, true), Triple("snow", 71, true),
        )) {
            val bitmap = draw(name, code, isDay)
            // NOTE: 雨や雪の粒が乗る所があるので、行の大半が背景の色である事を見る
            val same = (0 until bitmap.width).count { x -> near(bitmap.getPixel(x, 730), screen) }
            assertTrue("$name は $same / ${bitmap.width}", same > bitmap.width * 0.8)
        }
    }
}
