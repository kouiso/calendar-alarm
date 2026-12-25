package com.calendaralarm

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.shared.model.AlarmState
import com.calendaralarm.ui.ASK_CTA_TAG
import com.calendaralarm.ui.TestRingButton
import com.calendaralarm.ui.theme.CalendarAlarmTheme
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

    /** 予約がとても遅い時は、押せるようになった後に前の回の答えが返る */
    @Test
    fun `前の回が断られても、押し直した回の待ちは消さない`() {
        gate.complete(Unit)
        show()
        val refusals = mutableListOf<() -> Unit>()
        activity.setContent { CalendarAlarmTheme(darkTheme = false) { TestRingButton(onRing = { refusals += it }) } }
        fun press() {
            waitFor(hasText(idle))
            compose.onNode(hasText(idle) and hasClickAction()).performClick()
            waitFor(hasText(waiting))
        }
        press()
        val pressedBy = System.currentTimeMillis()
        compose.mainClock.advanceTimeBy(10_500)
        // WHY: 回は押した時刻で見分ける。試験の時計だけを進めると、2回が同じミリ秒になりうる
        compose.waitUntil(5_000) { System.currentTimeMillis() > pressedBy }
        press()
        refusals[0]()
        compose.settle()
        assertEquals(1, count(hasText(waiting)))
        refusals[1]()
        waitFor(hasText(idle))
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
