package jp.calendaralarm.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.ui.ringTimePoints
import jp.calendaralarm.app.ui.ringTimesText
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 設定の「鳴る時刻」の線の読み上げが端末の言語で出る (#313 #207) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsPreviewTextTest {

    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun texts() = listOf(30 to true, 5 to true, 10 to false).map { (app, follow) ->
        ringTimesText(context, ringTimePoints(app, follow))
    }

    @Test
    @Config(qualifiers = "ja")
    fun japaneseText() {
        assertEquals(
            listOf("8:30 に鳴る（アプリ）・8:55 に鳴る（Google）・9:00 の予定", "8:55 に鳴る（アプリ・Google）・9:00 の予定", "8:50 に鳴る（アプリ）・9:00 の予定"),
            texts(),
        )
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun englishText() {
        assertEquals(
            listOf(
                "Rings at 8:30 AM (App) · Rings at 8:55 AM (Google) · Event at 9:00 AM", "Rings at 8:55 AM (App, Google) · Event at 9:00 AM",
                "Rings at 8:50 AM (App) · Event at 9:00 AM",
            ),
            texts(),
        )
    }
}
