package jp.calendaralarm.app

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.shared.model.AlarmState
import jp.calendaralarm.app.ui.ASK_CTA_TAG
import jp.calendaralarm.app.ui.TestRingButton
import jp.calendaralarm.app.ui.scheduleTestRing
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowNotificationManager

/** 「テストで鳴らす」は、鳴るまでの10秒間、押せずに言葉が変わる (#222) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// NOTE: 設定は LazyColumn なので、下の欄まで描かれるよう画面を高くする
@Config(sdk = [34], qualifiers = "ja-w360dp-h6000dp-mdpi")
class TestRingButtonTest : MainScaffoldTestBase() {
    private val idle = "テストで鳴らす（10秒後）"
    private val waiting = "10秒後に鳴ります"

    private fun timers() = runBlocking {
        db.scheduledInstances().all().count { it.state == AlarmState.PENDING.name && !it.id.startsWith("ev:") }
    }

    @Test
    fun `押した後の10秒は押せず、言葉が変わる`() {
        gate.complete(Unit)
        show()
        compose.onNodeWithText("設定").performClick()
        waitFor(hasText(idle))
        compose.onNode(hasText(idle) and hasClickAction()).performClick()
        waitFor(hasText(waiting))
        compose.onNode(hasText(waiting) and hasClickAction()).assertIsNotEnabled().performClick()
        compose.waitUntil(5_000) { timers() == 1 }
        compose.waitForIdle()
        assertEquals("連打で増えない", 1, timers())
        compose.mainClock.advanceTimeBy(10_500)
        waitFor(hasText(idle))
    }

    @Test
    fun `許可が無くて予約を断られた時は、鳴ると言わずに許可を確かめてもらう`() =
        assertRefused(exactAllowed = false, "テストを予約できませんでした。許可を確かめてから、もう一度押してください。")

    @Test
    fun `許可があるのに予約を断られた時は、許可の事を言わない`() =
        assertRefused(exactAllowed = true, "テストを予約できませんでした。もう一度押してください。")

    private fun assertRefused(exactAllowed: Boolean, message: String) {
        ShadowAlarmManager.setCanScheduleExactAlarms(exactAllowed)
        refuseAlarms = true
        gate.complete(Unit)
        show()
        compose.onNodeWithText("設定").performClick()
        waitFor(hasText(idle))
        compose.onNode(hasText(idle) and hasClickAction()).performClick()
        waitFor(hasText(message))
        assertEquals("鳴ると言わない", 0, count(hasText(waiting)))
        compose.onNode(hasText(idle) and hasClickAction()).assertIsEnabled()
        assertEquals(0, timers())
    }

    /** 断られた事がボタンへ届いた回数 */
    private var refusals = 0

    private val failed = "テストを予約できませんでした。もう一度押してください。"

    /** 予約を断る端末で、断る答えが返る時を回ごとに選べるボタンを出す。戻り値の i 番目を開けると、その回が断られる */
    private fun showSlowlyRefusing(rounds: Int, host: SnackbarHostState = SnackbarHostState()): List<CompletableDeferred<Unit>> {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        refuseAlarms = true
        gate.complete(Unit)
        show()
        val answers = List(rounds) { CompletableDeferred<Unit>() }
        val waitingFor = answers.iterator()
        activity.setContent {
            CalendarAlarmTheme(darkTheme = false) {
                val presses = rememberCoroutineScope()
                Column {
                    TestRingButton(onRing = { onRefused ->
                        val answer = waitingFor.next()
                        presses.launch {
                            answer.await()
                            scheduleTestRing(repository, activity, host, activity) { onRefused().also { refusals++ } }
                        }
                    })
                    SnackbarHost(host)
                }
            }
        }
        return answers
    }

    /** 押して、待つ10秒が過ぎるまで進める */
    private fun pressAndLetTimePass() {
        press()
        val pressedBy = System.currentTimeMillis()
        compose.mainClock.advanceTimeBy(10_500)
        // WHY: 回は押した時刻で見分ける。試験の時計だけを進めると、2回が同じミリ秒になりうる
        compose.waitUntil(5_000) { System.currentTimeMillis() > pressedBy }
        waitFor(hasText(idle))
    }

    private fun press() {
        waitFor(hasText(idle))
        compose.onNode(hasText(idle) and hasClickAction()).performClick()
        waitFor(hasText(waiting))
    }

    /** 予約がとても遅い時は、押せるようになった後に前の回の答えが返る */
    @Test
    fun `前の回が遅れて断られても、押し直した回の待ちを消さず、知らせも出さない`() {
        val answers = showSlowlyRefusing(rounds = 2)
        pressAndLetTimePass()
        press()
        answers[0].complete(Unit)
        compose.waitUntil(5_000) {
            compose.settle()
            refusals == 1
        }
        // NOTE: 知らせは断られた後に出る。出るならここまでに出ている
        repeat(5) { compose.settle() }
        assertEquals("後の回の待ち", 1, count(hasText(waiting)))
        assertEquals("後の回が失敗したように見える", 0, count(hasText(failed)))
        answers[1].complete(Unit)
        waitFor(hasText(failed))
        waitFor(hasText(idle))
    }

    @Test
    fun `後の回が待ち終わった後に前の回が断られても、知らせない`() {
        val answers = showSlowlyRefusing(rounds = 2)
        pressAndLetTimePass()
        pressAndLetTimePass()
        answers[0].complete(Unit)
        compose.waitUntil(5_000) {
            compose.settle()
            refusals == 1
        }
        repeat(5) { compose.settle() }
        assertEquals("後の回が失敗したように見える", 0, count(hasText(failed)))
    }

    @Test
    fun `断られた知らせが順番を待つ間に押し直したら、前の回の知らせは出さない`() {
        val host = SnackbarHostState()
        val answers = showSlowlyRefusing(rounds = 2, host)
        val earlier = CoroutineScope(Dispatchers.Main).launch { host.showSnackbar("前の知らせ", duration = SnackbarDuration.Indefinite) }
        waitFor(hasText("前の知らせ"))
        press()
        answers[0].complete(Unit)
        waitFor(hasText(idle))
        repeat(5) { compose.settle() }
        press()
        earlier.cancel()
        compose.waitUntil(5_000) {
            compose.settle()
            count(hasText("前の知らせ")) == 0
        }
        repeat(5) { compose.settle() }
        assertEquals("後の回が失敗したように見える", 0, count(hasText(failed)))
        assertEquals("後の回の待ち", 1, count(hasText(waiting)))
        answers[1].complete(Unit)
        waitFor(hasText(failed))
    }

    @Test
    fun `遅れて断られても、押し直していなければ知らせる`() {
        val answers = showSlowlyRefusing(rounds = 1)
        pressAndLetTimePass()
        answers[0].complete(Unit)
        waitFor(hasText(failed))
    }

    /** Robolectric は全画面の許可を付けられないので、付いている端末にする */
    @Implements(NotificationManager::class)
    class FullScreenAllowed : ShadowNotificationManager() {
        @Implementation(minSdk = 34)
        protected fun canUseFullScreenIntent(): Boolean = true
    }

    @Test
    @Config(shadows = [FullScreenAllowed::class])
    fun `許可を頼み終えた後のテストも、断られたら知らせる`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR, Manifest.permission.POST_NOTIFICATIONS)
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        refuseAlarms = true
        askPermissions = true
        gate.complete(Unit)
        show()
        waitFor(hasTestTag(ASK_CTA_TAG))
        compose.onNodeWithTag(ASK_CTA_TAG).performClick()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        leaveAndReturn()
        waitFor(hasText(activity.getString(R.string.ask_ready_test)))
        compose.onNodeWithTag(ASK_CTA_TAG).performClick()
        waitFor(hasText("テストを予約できませんでした。もう一度押してください。"))
        assertEquals(0, timers())
    }

    /** BOARD_SHOT_DIR がある時だけ PNG を書き出す */
    private fun shot(tag: String, dark: Boolean = false) {
        gate.complete(Unit)
        show(dark)
        compose.onNodeWithText(activity.getString(R.string.tab_settings)).performClick()
        val button = hasText(activity.getString(R.string.settings_health_test_ring)) and hasClickAction()
        waitFor(button)
        val top = compose.onNode(button).fetchSemanticsNode().boundsInRoot
        compose.onNode(button).performClick()
        waitFor(hasText(activity.getString(R.string.settings_test_ring_pending)))
        compose.waitForIdle()
        val rows = (top.top - 200).toInt()..(top.bottom + 300).toInt()
        BoardShot.save(activity, "settings-$tag-test-ring-${if (dark) "dark" else "light"}", rows)
    }

    @Test
    @Config(qualifiers = "ja-w360dp-h6000dp-xhdpi")
    fun `証跡 日本語 明`() = shot("ja")

    @Test
    @Config(qualifiers = "ja-w360dp-h6000dp-xhdpi")
    fun `証跡 日本語 暗`() = shot("ja", dark = true)

    @Test
    @Config(qualifiers = "en-w360dp-h9000dp-xhdpi", fontScale = 2f)
    fun `証跡 英語の200パーセント`() = shot("en-large-text")
}
