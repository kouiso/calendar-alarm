package jp.calendaralarm.app

import android.content.Intent
import android.os.Looper
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowUserManager

/** ロック中に起きたプロセスで、解除の知らせより先に画面が開いても、起動の処理を始める (#266) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [MainActivityUnlockTest.StartsLocked::class])
class MainActivityUnlockTest {

    /** アプリの onCreate は試験の本文より先に走るので、最初からロック中にしておく */
    @Implements(UserManager::class)
    class StartsLocked : ShadowUserManager() {
        init {
            setUserUnlocked(false)
        }
    }

    @Test
    fun `画面を開いたら、解除の知らせを待たずに門を開ける`() {
        val app: CalendarAlarmApp = ApplicationProvider.getApplicationContext()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("前提: ロック中は始めない", app.container.restoreGate.isCompleted)

        shadowOf(app.getSystemService(UserManager::class.java)).setUserUnlocked(true)
        Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN)).create().use {
            val end = System.currentTimeMillis() + 10_000
            while (!app.container.restoreGate.isCompleted && System.currentTimeMillis() < end) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }
            assertTrue(app.container.restoreGate.isCompleted)
        }
    }
}
