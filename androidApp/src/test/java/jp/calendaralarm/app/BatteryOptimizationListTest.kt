package jp.calendaralarm.app

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.activity.ComponentActivity
import jp.calendaralarm.app.ui.openBatteryOptimizationList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * openBatteryOptimizationList の失敗経路を固定する (#212 子 B)。
 * 一覧を開けない端末 (Android Go 等) ではアプリの詳細へ倒す。activity == null は何もしない。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BatteryOptimizationListTest {

    /** 一覧の action だけ ActivityNotFoundException を投げる端末のまね */
    class ListLessActivity : ComponentActivity() {
        override fun startActivity(intent: Intent) {
            if (intent.action == Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) {
                throw ActivityNotFoundException()
            }
            super.startActivity(intent)
        }
    }

    @Test
    fun `一覧を開ける端末では省電力の設定の一覧を開く`() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        openBatteryOptimizationList(activity)
        val started: Intent = shadowOf(activity).nextStartedActivity
        assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, started.action)
        assertNull(started.data)
    }

    @Test
    fun `一覧を開けない端末ではアプリの詳細へ倒す`() {
        val activity = Robolectric.buildActivity(ListLessActivity::class.java).setup().get()
        openBatteryOptimizationList(activity)
        val started: Intent = shadowOf(activity).nextStartedActivity
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, started.action)
        assertEquals("package:${activity.packageName}", started.dataString)
    }

    @Test
    fun `activity が無い時は何もしない`() {
        // 早期 return の固定。例外を投げずに抜けることだけ確かめる
        openBatteryOptimizationList(null)
    }
}
