package jp.calendaralarm.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import jp.calendaralarm.app.shared.model.AlarmInstance
import jp.calendaralarm.app.shared.model.AlarmKind
import jp.calendaralarm.app.shared.model.StandaloneAlarm
import jp.calendaralarm.app.ui.AlarmRow
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 全ミュート中のアラームの行は「ミュート中」を出す (#272) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h800dp-xxhdpi")
class AlarmRowMutedTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    /** 今日の 7:00:00.000 (試験の端末の時間帯で 7:00 になる) */
    private fun todaySeven(): Long = java.util.Calendar.getInstance().apply {
        set(java.util.Calendar.HOUR_OF_DAY, 7)
        set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0)
        set(java.util.Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun show(
        enabled: Boolean,
        withNext: Boolean,
        allMuted: Boolean,
        now: State<Long> = mutableLongStateOf(System.currentTimeMillis()),
    ) {
        val next = if (withNext) {
            AlarmInstance(
                id = "s1", triggerAtMillis = todaySeven(), title = "",
                kind = AlarmKind.STANDALONE, standaloneAlarmId = 1,
            )
        } else {
            null
        }
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            MaterialTheme {
                AlarmRow(
                    alarm = StandaloneAlarm(id = 1, enabled = enabled, hour = 7, minute = 0),
                    nextInstance = next,
                    allMuted = allMuted,
                    nowMillis = now.value,
                    onToggle = {},
                    onDelete = {},
                    onClick = {},
                )
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("7:00").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun 開いたまま日をまたぐと次の明日が今日になる() {
        val now = mutableLongStateOf(todaySeven() - 24 * 3_600_000L)
        show(enabled = true, withNext = true, allMuted = false, now = now)
        compose.onNodeWithText("次 明日 7:00").assertExists()
        compose.runOnIdle { now.longValue = todaySeven() - 3_600_000L }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("次 今日 7:00").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun mutedEnabledRowShowsMutedLabel() {
        show(enabled = true, withNext = false, allMuted = true)
        assertEquals(1, compose.onAllNodesWithText("ミュート中").fetchSemanticsNodes().size)
    }

    @Test
    fun mutedEnabledRowWithNextShowsMutedLabelInsteadOfNext() {
        show(enabled = true, withNext = true, allMuted = true)
        assertEquals(1, compose.onAllNodesWithText("ミュート中").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("次 今日 7:00").fetchSemanticsNodes().size)
    }

    @Test
    fun unmutedRowShowsNextAndNoMutedLabel() {
        show(enabled = true, withNext = true, allMuted = false)
        assertEquals(0, compose.onAllNodesWithText("ミュート中").fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodesWithText("次 今日 7:00").fetchSemanticsNodes().size)
    }

    @Test
    fun disabledRowNeverShowsMutedLabel() {
        show(enabled = false, withNext = false, allMuted = true)
        assertEquals(0, compose.onAllNodesWithText("ミュート中").fetchSemanticsNodes().size)
    }
}
