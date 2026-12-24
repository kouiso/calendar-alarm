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

    private val res get() = ApplicationProvider.getApplicationContext<Context>().resources

    private fun texts() = listOf(30 to 5, 5 to 5, 10 to null).map { (app, google) ->
        ringTimesText(res, SettingsPreview.ringTimes(SettingsPreview.SAMPLE_EVENT_MINUTE, app, google))
    }

    @Test
    @Config(qualifiers = "ja")
    fun japaneseKeepsTheOldText() {
        assertEquals(listOf("8:30（アプリ）・8:55（Google）", "8:55（アプリ・Google）", "8:50（アプリ）"), texts())
    }

    @Test
    @Config(qualifiers = "en")
    fun englishText() {
        assertEquals(listOf("8:30 (App) · 8:55 (Google)", "8:55 (App, Google)", "8:50 (App)"), texts())
    }
}
