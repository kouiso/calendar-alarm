package com.calendaralarm

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.calendaralarm.data.AlarmRepository
import com.calendaralarm.shared.logic.SilenceReason
import com.calendaralarm.shared.model.CalendarEvent
import com.calendaralarm.shared.model.EventAction
import com.calendaralarm.ui.EventRow
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 予定一覧の鳴らない行に理由が出る (#425) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h800dp-xxhdpi")
class AgendaSilenceReasonTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private fun item(reason: SilenceReason?): AlarmRepository.AgendaItem {
        val start = System.currentTimeMillis() + 3_600_000L
        return AlarmRepository.AgendaItem(
            event = CalendarEvent(
                id = "1", calendarId = "1", title = "会議",
                startMillis = start, endMillis = start + 3_600_000L, allDay = false,
            ),
            calendarName = "仕事",
            calendarColor = 0xFF0000FF.toInt(),
            // カレンダーが OFF の行は展開と同じく解決後の動作が MUTE へ倒れる
            startAction = if (reason == null) EventAction.ALARM else EventAction.MUTE,
            reminderAction = if (reason == null) EventAction.ALARM else EventAction.MUTE,
            minutesBefore = 10,
            extraOffsets = emptyList(),
            hasOverride = false,
            calendarOff = reason == SilenceReason.CALENDAR_OFF,
            silenceReason = reason,
        )
    }

    private fun show(item: AlarmRepository.AgendaItem) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            MaterialTheme {
                EventRow(item = item, onClick = {}, onToggle = {})
            }
        }
    }

    @Test
    fun `カレンダーを鳴らさない設定の行は理由が出る`() {
        show(item(SilenceReason.CALENDAR_OFF))
        compose.onNodeWithText("カレンダーを鳴らさない設定です").assertExists()
    }

    @Test
    fun `すべてミュート中の行は理由が出る`() {
        show(item(SilenceReason.MUTE_ALL))
        compose.onNodeWithText("すべてミュート中です").assertExists()
    }

    @Test
    fun `予定ごとに止めた行は理由を出さない`() {
        // スイッチそのものが理由なので、理由の行は重複して出さない
        show(item(SilenceReason.EVENT_OFF))
        compose.onNodeWithText("この予定を鳴らさない設定です").assertDoesNotExist()
    }

    @Test
    fun `鳴る行は理由を出さない`() {
        show(item(null))
        compose.onNodeWithText("カレンダーを鳴らさない設定です").assertDoesNotExist()
    }
}
