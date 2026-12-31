package jp.calendaralarm.app

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.engine.TimeChangeReceiver
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 時刻の変更の受け口は、OS が送る3つの知らせだけで予定を組み直す (#220) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TimeChangeReceiverTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun reasonsFor(action: String?): List<String> {
        val reasons = mutableListOf<String>()
        TimeChangeReceiver.handle(context, action) { _, reason -> reasons += reason }
        return reasons
    }

    @Test
    fun 時刻とタイムゾーンと日付の変更では組み直す() {
        listOf(
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_DATE_CHANGED,
        ).forEach { assertEquals(listOf("time:$it"), reasonsFor(it)) }
    }

    @Test
    fun ほかの知らせでは組み直さない() {
        listOf(null, "", Intent.ACTION_BOOT_COMPLETED, "com.example.OTHER").forEach {
            assertEquals("$it", emptyList<String>(), reasonsFor(it))
        }
    }
}
