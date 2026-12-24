package com.calendaralarm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.shared.logic.SettingsPreview
import com.calendaralarm.ui.ringTimesText
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 設定の「鳴る時刻」のカードの例が端末の言語で出る (#313)。日本語は移す前と一字一句同じにする */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsPreviewTextTest {

    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun texts() = listOf(30 to 5, 5 to 5, 10 to null).map { (app, google) ->
        ringTimesText(context, SettingsPreview.ringTimes(SettingsPreview.SAMPLE_EVENT_MINUTE, app, google))
    }

    @Test
    @Config(qualifiers = "ja")
    fun japaneseKeepsTheOldText() {
        assertEquals(listOf("8:30（アプリ）・8:55（Google）", "8:55（アプリ・Google）", "8:50（アプリ）"), texts())
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun englishText() {
        assertEquals(listOf("8:30 AM (App) · 8:55 AM (Google)", "8:55 AM (App, Google)", "8:50 AM (App)"), texts())
    }
}
