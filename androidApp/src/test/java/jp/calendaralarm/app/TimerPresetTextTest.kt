package jp.calendaralarm.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.ui.timerDurationLabel
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** タイマーのプリセットの長さが端末の言語で出る (#367)。日本語は移す前と一字一句同じにする */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TimerPresetTextTest {

    private fun labels() = listOf(300, 90, 45, 60, 0).map {
        timerDurationLabel(ApplicationProvider.getApplicationContext<Context>().resources, it)
    }

    @Test
    @Config(qualifiers = "ja")
    fun japaneseKeepsTheOldLabels() {
        assertEquals(listOf("5分", "1分30秒", "45秒", "1分", "0分"), labels())
    }

    @Test
    @Config(qualifiers = "en")
    fun englishLabels() {
        assertEquals(listOf("5 min", "1 min 30 s", "45 s", "1 min", "0 min"), labels())
    }
}
