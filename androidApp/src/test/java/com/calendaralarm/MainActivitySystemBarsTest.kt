package com.calendaralarm

import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.view.WindowCompat
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 上下の帯の印が画面の明暗に合い、3ボタン操作の時に下の帯へ明るい幕がかからない (#352) */
@RunWith(RobolectricTestRunner::class)
class MainActivitySystemBarsTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    @Test
    @Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-night-mdpi")
    fun ダークでは印が明るい色になる() = assertBars(light = false)

    @Test
    @Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-notnight-mdpi")
    fun ライトでは印が暗い色になる() = assertBars(light = true)

    private fun assertBars(light: Boolean) {
        val activity = Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN)).setup().get()
        compose.waitForIdle()
        val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        assertEquals("上の帯の印の明暗", light, bars.isAppearanceLightStatusBars)
        assertEquals("下の帯の印の明暗", light, bars.isAppearanceLightNavigationBars)
        assertFalse("下の帯に OS の幕がかかる", activity.window.isNavigationBarContrastEnforced)
    }
}
