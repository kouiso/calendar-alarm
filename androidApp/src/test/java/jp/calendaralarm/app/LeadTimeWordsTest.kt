package jp.calendaralarm.app

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.data.AlarmRepository
import jp.calendaralarm.app.engine.EventNotifier
import jp.calendaralarm.app.shared.model.AlarmInstance
import jp.calendaralarm.app.shared.model.AlarmKind
import jp.calendaralarm.app.shared.model.CalendarEvent
import jp.calendaralarm.app.shared.model.EventAction
import jp.calendaralarm.app.ui.EventRow
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 一覧の札と通知の文が、詳細の選択肢と同じ言い方になるかを、実際に出る文で確かめる (#224)。
 * 共通関数だけを見ると、呼び出し側が別の文字リソースを使っていても通ってしまうため。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h800dp-xxhdpi")
class LeadTimeWordsTest {

    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private val minutes = listOf(0, 5, 10, 15, 30, 60, 90, 120, 1440, 1530)

    private fun item(minutesBefore: Int, extras: List<Int>) = AlarmRepository.AgendaItem(
        event = CalendarEvent(
            id = "e1",
            calendarId = "c1",
            title = "定例",
            startMillis = 1_700_000_000_000L,
            endMillis = 1_700_000_000_000L + 3_600_000L,
            allDay = false,
        ),
        calendarName = "仕事",
        calendarColor = 0xFF8AB4F8.toInt(),
        startAction = EventAction.ALARM,
        reminderAction = EventAction.ALARM,
        minutesBefore = minutesBefore,
        extraOffsets = extras,
        hasOverride = false,
    )

    /** 行に出ている札の文。予定名とカレンダー名と時刻には「前」も「before」も無い。
     * 0分は札を出さないので、「開始時」「At start」が出たら落とす */
    private fun chips(extras: List<Int> = emptyList()): Map<Int, List<String>> {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    minutes.forEach { m ->
                        Box(Modifier.testTag("row_$m")) { EventRow(item(m, extras), onClick = {}, onToggle = {}) }
                    }
                }
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("定例").fetchSemanticsNodes().size == minutes.size
        }
        return minutes.associateWith { m ->
            compose.onAllNodes(
                hasAnyAncestor(hasTestTag("row_$m")) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
                useUnmergedTree = true,
            )
                .fetchSemanticsNodes()
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                .map { it.text }
                .filter { "前" in it || "before" in it || "開始" in it || "start" in it }
        }
    }

    private fun notificationTexts(): Map<Int, String> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(NotificationManager::class.java)
        return minutes.associateWith { m ->
            val instance = AlarmInstance(
                id = "n$m", triggerAtMillis = 1_700_000_000_000L, title = "定例",
                kind = AlarmKind.EVENT, minutesBefore = m,
            )
            EventNotifier.post(context, instance)
            shadowOf(manager).getNotification(instance.id.hashCode())
                .extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        }
    }

    @Test
    fun `一覧の札は詳細の選択肢と同じ言い方`() {
        assertEquals(
            mapOf(
                0 to emptyList(), 5 to listOf("5分前"), 10 to listOf("10分前"), 15 to listOf("15分前"),
                30 to listOf("30分前"), 60 to listOf("1時間前"), 90 to listOf("1時間30分前"),
                120 to listOf("2時間前"), 1440 to listOf("1日前"), 1530 to listOf("1日1時間30分前"),
            ),
            chips(),
        )
    }

    @Test
    fun `追加の時刻がある札は数を後ろに付ける`() {
        assertEquals(listOf("1時間前 +1"), chips(extras = listOf(5)).getValue(60))
    }

    @Test
    @Config(qualifiers = "en-w360dp-h800dp-xxhdpi")
    fun `英語の一覧の札も同じ言い方`() {
        assertEquals(
            mapOf(
                0 to emptyList(), 5 to listOf("5 min before"), 10 to listOf("10 min before"),
                15 to listOf("15 min before"), 30 to listOf("30 min before"), 60 to listOf("1 h before"),
                90 to listOf("1 h 30 min before"), 120 to listOf("2 h before"), 1440 to listOf("1 d before"),
                1530 to listOf("1 d 1 h 30 min before"),
            ),
            chips(),
        )
    }

    @Test
    fun `通知の文は60分以上を時間と日で言う`() {
        assertEquals(
            mapOf(
                0 to "開始時刻です", 5 to "5分前です", 10 to "10分前です", 15 to "15分前です",
                30 to "30分前です", 60 to "1時間前です", 90 to "1時間30分前です",
                120 to "2時間前です", 1440 to "1日前です", 1530 to "1日1時間30分前です",
            ),
            notificationTexts(),
        )
    }

    @Test
    @Config(qualifiers = "en-w360dp-h800dp-xxhdpi")
    fun `英語の通知の文は before を続けない`() {
        assertEquals(
            mapOf(
                0 to "Starting now", 5 to "In 5 minutes", 10 to "In 10 minutes", 15 to "In 15 minutes",
                30 to "In 30 minutes", 60 to "In 1 h", 90 to "In 1 h 30 min",
                120 to "In 2 h", 1440 to "In 1 d", 1530 to "In 1 d 1 h 30 min",
            ),
            notificationTexts(),
        )
    }
}
