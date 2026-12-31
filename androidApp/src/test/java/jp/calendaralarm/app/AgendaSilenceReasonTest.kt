package jp.calendaralarm.app

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.data.AlarmRepository
import jp.calendaralarm.app.shared.logic.SilenceReason
import jp.calendaralarm.app.shared.model.CalendarEvent
import jp.calendaralarm.app.shared.model.EventAction
import jp.calendaralarm.app.ui.EventRow
import jp.calendaralarm.app.ui.silenceReasonLine
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 予定一覧の鳴らない行の下の段に理由が出る (#425・#333) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h800dp-xxhdpi")
class AgendaSilenceReasonTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private fun item(reason: SilenceReason?, id: String = "1"): AlarmRepository.AgendaItem {
        val start = System.currentTimeMillis() + 3_600_000L
        return AlarmRepository.AgendaItem(
            event = CalendarEvent(
                id = id, calendarId = "1", title = "会議",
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

    private fun show(item: AlarmRepository.AgendaItem) = show(listOf(item))

    private fun show(items: List<AlarmRepository.AgendaItem>) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            MaterialTheme {
                Column { items.forEach { EventRow(item = it, onClick = {}, onToggle = {}) } }
            }
        }
        compose.waitForIdle()
    }

    private fun reasonNode(item: AlarmRepository.AgendaItem) =
        compose.onNodeWithTag("event_reason_${item.event.instanceKey}", useUnmergedTree = true)

    @Test
    fun `鳴らない行の下の段は理由だけ`() {
        val item = item(SilenceReason.INVITE)
        show(item)
        reasonNode(item).assertTextEquals("招待の返事で対象外")
        compose.onNodeWithText("仕事", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("10分前", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `自分で止めた行にも理由が出る`() {
        val item = item(SilenceReason.EVENT_OFF)
        show(item)
        reasonNode(item).assertTextEquals("この予定は鳴らさない")
    }

    @Test
    fun `すべてミュート中の行は理由を出さずカレンダー名のまま`() {
        val item = item(SilenceReason.MUTE_ALL)
        show(item)
        reasonNode(item).assertDoesNotExist()
        compose.onNodeWithText("ミュート", substring = true, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("仕事", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `鳴る行は下の段が今のまま`() {
        val item = item(null)
        show(item)
        reasonNode(item).assertDoesNotExist()
        compose.onNodeWithText("仕事", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("10分前", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `理由の種類ごとに文言が出る`() {
        val reasons = SilenceReason.entries - SilenceReason.MUTE_ALL
        val items = reasons.mapIndexed { i, reason -> item(reason, id = "$i") }
        show(items)
        val res = ApplicationProvider.getApplicationContext<Context>().resources
        reasons.zip(items).forEach { (reason, item) ->
            reasonNode(item).assertTextEquals(checkNotNull(silenceReasonLine(res, reason)))
        }
    }

    @Test
    @Config(qualifiers = "en-w360dp-h800dp-xxhdpi")
    fun `英語で長い理由も1行で収まる`() {
        val items = listOf(SilenceReason.FREE_TIME, SilenceReason.CALENDAR_ACTION_OFF)
            .mapIndexed { i, reason -> item(reason, id = "$i") }
        show(items)
        val rootRight = compose.onRoot().fetchSemanticsNode().boundsInRoot.right
        items.forEach {
            val node = reasonNode(it).fetchSemanticsNode()
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
            assertEquals(1, layouts.single().lineCount)
            assertTrue(node.boundsInRoot.right <= rootRight)
        }
    }
}
