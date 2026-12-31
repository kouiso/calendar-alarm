package jp.calendaralarm.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import jp.calendaralarm.app.data.ManualSyncStatus
import jp.calendaralarm.app.data.ManualSyncStatus.Phase
import jp.calendaralarm.app.ui.SyncIconButton
import jp.calendaralarm.app.ui.manualSyncMessageRes
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** ↻ のボタンの状態と、終わった時の言葉 (#222) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja-w360dp-h320dp-mdpi")
class SyncIconButtonTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private var clicks = 0

    private fun show(phase: Phase) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { CalendarAlarmTheme(darkTheme = false) { SyncIconButton(ManualSyncStatus(phase), onClick = { clicks++ }) } }
        compose.waitForIdle()
    }

    @Test
    fun `走っている間は輪が出て押せない`() {
        show(Phase.RUNNING)
        compose.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate), useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription("取り込み直しています").assertIsNotEnabled().performClick()
        assertEquals(0, clicks)
    }

    @Test
    fun `止まっている時は押すと1回呼ばれる`() {
        show(Phase.IDLE)
        compose.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate), useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("予定を取り込み直す")
            .assertHasClickAction().assertWidthIsAtLeast(44.dp).assertHeightIsAtLeast(44.dp).performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun `終わりの状態ごとに言葉が決まる`() {
        assertNull(manualSyncMessageRes(ManualSyncStatus(Phase.IDLE)))
        assertNull(manualSyncMessageRes(ManualSyncStatus(Phase.RUNNING)))
        assertEquals(R.string.sync_done_changed, manualSyncMessageRes(ManualSyncStatus(Phase.DONE, changed = true)))
        assertEquals(R.string.sync_done_same, manualSyncMessageRes(ManualSyncStatus(Phase.DONE)))
        assertEquals(R.string.sync_no_permission, manualSyncMessageRes(ManualSyncStatus(Phase.NO_CALENDAR_PERMISSION)))
        assertEquals(R.string.sync_unreadable, manualSyncMessageRes(ManualSyncStatus(Phase.CALENDAR_UNREADABLE)))
        assertEquals(R.string.sync_refused, manualSyncMessageRes(ManualSyncStatus(Phase.REFUSED)))
        assertEquals(
            R.string.sync_refused_permission,
            manualSyncMessageRes(ManualSyncStatus(Phase.REFUSED, refusedForPermission = true)),
        )
        assertEquals(R.string.sync_failed, manualSyncMessageRes(ManualSyncStatus(Phase.FAILED)))
    }
}
