package jp.calendaralarm.app

import android.app.Notification
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.data.settingsDataStore
import jp.calendaralarm.app.engine.NotificationAlarmService
import jp.calendaralarm.app.shared.model.NotificationRuleSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * プロセスが起きた直後は、通知の設定をまだ読み終えていない。その間に届いた通知を捨てないこと (#384)。
 * 通知の読み取りの接続より前に渡して、「まだ読んでいない」状態を毎回作る。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationBeforeSettingsTest {

    private val app: CalendarAlarmApp = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        runBlocking { app.settingsDataStore.edit { it.clear() } }
    }

    private fun save(enabled: Boolean) = runBlocking {
        app.container.settings.setNotificationRules(
            listOf(NotificationRuleSpec(name = "code", anyKeywords = listOf("code"))),
        )
        app.container.settings.setNotificationAlarmEnabled(enabled)
    }

    /** 通知を1件渡し、サービスが始めた処理が終わるのを待って、予約の行の数を返す。札はテストごとに変える (間隔の表が静的なため) */
    private fun postAndCountRows(tag: String): Int = runBlocking {
        val service = Robolectric.buildService(NotificationAlarmService::class.java).create().get()
        val notification = Notification.Builder(app, "test")
            .setContentTitle("CATEST")
            .setContentText("code 111111")
            .build()
        @Suppress("DEPRECATION")
        val sbn = StatusBarNotification(
            "com.example.sender", "com.example.sender", 1, tag, 10_001, 0, 0,
            notification, Process.myUserHandle(), System.currentTimeMillis(),
        )
        service.onNotificationPosted(sbn)
        val job = ReflectionHelpers.getField<CoroutineScope>(service, "scope").coroutineContext[Job]!!
        withTimeout(10_000) {
            while (true) {
                val running = job.children.toList()
                if (running.isEmpty()) break
                running.joinAll()
            }
        }
        val id = "nf:${sbn.key.hashCode().toString(16)}"
        app.container.db.scheduledInstances().chainOf(id).size
    }

    @Test
    fun `設定を読み終える前に届いた通知も、ルールに合えば予約する`() {
        save(enabled = true)
        assertEquals(1, postAndCountRows("before-load-on"))
    }

    @Test
    fun `設定を読み終える前に届いた通知でも、通知アラームが OFF なら予約しない`() {
        save(enabled = false)
        assertEquals(0, postAndCountRows("before-load-off"))
    }
}
