package jp.calendaralarm.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.engine.AlarmReceiver
import jp.calendaralarm.app.engine.NotificationAlarmService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBroadcastPendingResult
import org.robolectric.shadows.ShadowLog
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 落ちる前に拾った例外が記録に残り、記録そのものが呼び出し元を落とさないことの回帰テスト。
 * 単体テストのビルドには google-services.json が無く Firebase が初期化されないので、
 * Crashlytics へ送れない時の経路も同時に通る。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CrashReporterTest {

    @Before
    fun setUp() {
        ShadowLog.clear()
    }

    private fun recordedAt(where: String): Boolean =
        ShadowLog.getLogsForTag("CrashReporter").any { it.msg.contains(where) }

    @Test
    fun `記録は Firebase が使えなくても投げずに Log へ残る`() {
        CrashReporter.record("test.record", IllegalStateException("boom"))
        assertTrue(recordedAt("test.record"))
    }

    @Test
    fun `スコープの handler は投げた子を記録し、同じスコープの他の子は動き続ける`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CrashReporter.coroutineHandler("test.scope"))
        scope.launch { throw IllegalStateException("boom") }.join()
        val after = CompletableDeferred<Unit>()
        scope.launch { after.complete(Unit) }
        withTimeout(5_000) { after.await() }
        assertTrue(recordedAt("test.scope"))
    }

    @Test
    fun `FIRE の処理が投げても放送は終わり、例外は記録される`() {
        val app = ApplicationProvider.getApplicationContext<CalendarAlarmApp>()
        // applicationContext を CalendarAlarmApp でなくし、repository を取る所で投げさせる
        val broken = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
        }
        val receiver = AlarmReceiver()
        // create は package-private なので反射で呼ぶ。finish が呼ばれると future が完了する
        val pending = ReflectionHelpers.callStaticMethod<BroadcastReceiver.PendingResult>(
            ShadowBroadcastPendingResult::class.java, "create",
            ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ReflectionHelpers.ClassParameter.from(String::class.java, null),
            ReflectionHelpers.ClassParameter.from(android.os.Bundle::class.java, null),
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        ReflectionHelpers.callInstanceMethod<Unit>(
            receiver, "setPendingResult",
            ReflectionHelpers.ClassParameter.from(BroadcastReceiver.PendingResult::class.java, pending),
        )
        receiver.onReceive(
            broken,
            Intent(AlarmReceiver.ACTION_FIRE).setData(Uri.parse("alarm://instance/crash-fire")),
        )
        // 直す前は try の外で投げていたので finish が呼ばれず、ここで待ち切れなかった
        shadowOf(pending).future.get(5, TimeUnit.SECONDS)
        assertTrue(recordedAt("AlarmReceiver.FIRE"))
    }

    @Test
    fun `pendingOpens は複数スレッドから同時に触っても壊れず16件を超えない`() {
        NotificationAlarmService.pendingOpens.clear()
        val app = ApplicationProvider.getApplicationContext<CalendarAlarmApp>()
        val pi = android.app.PendingIntent.getActivity(
            app, 0, Intent(app, MainActivity::class.java), android.app.PendingIntent.FLAG_IMMUTABLE,
        )
        val threads = 8
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val errors = java.util.Collections.synchronizedList(mutableListOf<Throwable>())
        repeat(threads) { t ->
            Thread {
                try {
                    start.await()
                    repeat(2_000) { i ->
                        val id = "nf:$t-$i"
                        NotificationAlarmService.pendingOpens[id] = pi
                        NotificationAlarmService.pendingOpens.containsKey(id)
                        NotificationAlarmService.pendingOpens.remove("nf:$t-${i - 1}")
                    }
                } catch (e: Throwable) {
                    errors += e
                } finally {
                    done.countDown()
                }
            }.start()
        }
        start.countDown()
        assertTrue(done.await(30, TimeUnit.SECONDS))
        assertEquals(emptyList<Throwable>(), errors)
        assertTrue(NotificationAlarmService.pendingOpens.size <= 16)
        NotificationAlarmService.pendingOpens.clear()
    }
}
