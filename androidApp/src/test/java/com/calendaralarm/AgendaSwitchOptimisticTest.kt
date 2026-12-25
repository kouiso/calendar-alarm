package com.calendaralarm

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.performClick
import com.calendaralarm.shared.model.AlarmState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 予定の行のスイッチは、保存と再同期を待たずに切り替わる (#222) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-xhdpi")
class AgendaSwitchOptimisticTest : MainScaffoldTestBase() {
    private fun row() = compose.onNode(isToggleable())

    private fun showRow(dark: Boolean = false) {
        gate.complete(Unit)
        show(dark)
        waitFor(isToggleable())
        row().assertIsOn()
    }

    private fun pending() = runBlocking {
        db.scheduledInstances().all().count { it.state == AlarmState.PENDING.name && it.id.startsWith("ev:") }
    }

    @Test
    fun `行のスイッチは保存が終わる前に切り替わる`() {
        showRow()
        val hold = CompletableDeferred<Unit>()
        repository.afterResyncReadForTest = { hold.await() }
        row().performClick()
        compose.waitForIdle()
        row().assertIsOff().assertIsNotEnabled()
        hold.complete(Unit)
        waitFor(isToggleable() and isEnabled())
        row().assertIsOff()
        assertEquals("切った予定の予約", 0, pending())
        repository.afterResyncReadForTest = null
        row().performClick()
        compose.waitForIdle()
        row().assertIsOn()
        waitFor(isToggleable() and isEnabled())
        row().assertIsOn()
        assertEquals("入れ直した予定の予約", 1, pending())
    }

    @Test
    fun `変更できなかった時は元に戻して知らせる`() {
        showRow()
        repository.afterResyncReadForTest = { error("database is down") }
        row().performClick()
        waitFor(hasText("変更できませんでした。もう一度押してください。"))
        row().assertIsOn().assertIsEnabled()
    }

    /** BOARD_SHOT_DIR がある時だけ PNG を書き出す */
    private fun shot(tag: String, dark: Boolean = false) {
        showRow(dark)
        repository.afterResyncReadForTest = { awaitCancellation() }
        row().performClick()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        BoardShot.save(activity, "agenda-$tag-switch-pressed-${if (dark) "dark" else "light"}")
    }

    @Test
    fun `証跡 日本語 明`() = shot("ja")

    @Test
    fun `証跡 日本語 暗`() = shot("ja", dark = true)

    @Test
    @Config(qualifiers = "en-w360dp-h740dp-xhdpi")
    fun `証跡 英語 明`() = shot("en")
}
