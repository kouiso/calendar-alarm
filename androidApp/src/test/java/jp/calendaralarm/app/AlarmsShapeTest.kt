package jp.calendaralarm.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.shared.model.StandaloneAlarm
import jp.calendaralarm.app.ui.ALARM_CARD_TAG
import jp.calendaralarm.app.ui.ALARM_SKIP_BADGE_TAG
import jp.calendaralarm.app.ui.AlarmEditScreen
import jp.calendaralarm.app.ui.AlarmRow
import jp.calendaralarm.app.ui.AlarmsScreen
import jp.calendaralarm.app.ui.NEXT_ALARM_STRIP_TAG
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
import jp.calendaralarm.app.ui.theme.NIGHT_DIVIDER_TAG
import jp.calendaralarm.app.ui.theme.NIGHT_TOP_BAR_BACK_TAG
import jp.calendaralarm.app.ui.theme.NightChip
import jp.calendaralarm.app.ui.theme.NightDayCircle
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.number
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** アラームの一覧と編集の形 (#340。板 d68/tabs.dc.html の列1・列2) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-notnight-mdpi")
class AlarmsShapeTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private val app get() = ApplicationProvider.getApplicationContext<CalendarAlarmApp>()

    private fun show(content: @Composable () -> Unit) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            CalendarAlarmTheme(darkTheme = false) { Surface(color = MaterialTheme.colorScheme.background) { content() } }
        }
        compose.settle()
    }

    private fun waitForText(text: String) = compose.waitUntil(5_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun showRow(exceptions: Set<LocalDate> = emptySet()) = show {
        AlarmRow(
            alarm = StandaloneAlarm(id = 1, hour = 7, minute = 0, label = "起床", daysOfWeek = WEEKDAYS, exceptions = exceptions),
            nextInstance = null, allMuted = false, nowMillis = System.currentTimeMillis(), onToggle = {}, onDelete = {}, onClick = {},
        )
    }

    private fun showEdit(alarmId: Long = 0L) {
        show { AlarmEditScreen(app.container.repository, app.container.settings, alarmId, onDone = {}) }
        waitForText("曜日")
    }

    private fun SemanticsNodeInteraction.bounds() = getUnclippedBoundsInRoot()

    /** .alr は中央寄せで、幅はスイッチの 52。面の右の余白 8 はスイッチの右に、幅 44 の削除はその中央に来る */
    @Test
    fun 右の列はスイッチと削除を間2で中央にそろえ右の余白は8() {
        showRow()
        val card = compose.onNodeWithTag(ALARM_CARD_TAG).bounds()
        val switch = compose.onNode(isToggleable()).bounds()
        val delete = compose.onNodeWithContentDescription("削除").bounds()
        assertEquals(8f, (card.right - switch.right).value, 0.5f)
        assertEquals(44f, delete.height.value, 0.5f)
        assertEquals(44f, delete.width.value, 0.5f)
        assertEquals((switch.left + switch.right).value, (delete.left + delete.right).value, 1f)
        assertEquals(2f, (delete.top - switch.bottom).value, 0.5f)
    }

    @Test
    fun スイッチと削除と面は別々に押せる() {
        val log = mutableListOf<String>()
        show {
            AlarmRow(
                alarm = StandaloneAlarm(id = 1, hour = 7, minute = 0), nextInstance = null, allMuted = false,
                nowMillis = System.currentTimeMillis(),
                onToggle = { log += "toggle $it" }, onDelete = { log += "delete" }, onClick = { log += "edit" },
            )
        }
        compose.onNode(isToggleable()).performClick()
        compose.onNodeWithContentDescription("削除").performClick()
        compose.onNodeWithTag(ALARM_CARD_TAG).performTouchInput { click(Offset(20f, 20f)) }
        compose.settle()
        assertEquals(listOf("toggle false", "delete", "edit"), log)
    }

    @Test
    fun 休止の札は高さ22() {
        showRow(setOf(LocalDate(2026, 11, 3)))
        assertEquals(22f, compose.onNodeWithTag(ALARM_SKIP_BADGE_TAG, useUnmergedTree = true).bounds().height.value, 0.5f)
        compose.onNodeWithText("休止 1", useUnmergedTree = true).assertExists()
    }

    @Test
    fun 繰り返しは時刻の下に6あける() {
        showRow()
        val time = compose.onNodeWithText("7:00", useUnmergedTree = true).bounds()
        val repeat = compose.onNodeWithText("毎週 月火水木金", useUnmergedTree = true).bounds()
        assertEquals(6f, (repeat.top - time.bottom).value, 0.5f)
    }

    /** 全ミュートの帯・「次」の帯・面が同じ左右 16 にそろい、間が 12 になる */
    @Test
    fun 一覧の中身は左右16で間12() {
        runBlocking {
            app.container.settings.setMuteAll(false)
            // 1日1回なので、試験をいつ流しても次の予約がある
            app.container.repository.upsertStandaloneAlarm(StandaloneAlarm(hour = 7, minute = 0, label = "起床", daysOfWeek = DayOfWeek.entries.toSet()))
            app.container.repository.upsertStandaloneAlarm(StandaloneAlarm(hour = 8, minute = 30, label = "ゴミ出し", daysOfWeek = DayOfWeek.entries.toSet()))
        }
        show { AlarmsScreen(app.container.repository, app.container.settings, onEdit = {}) }
        waitForText("8:30")
        compose.waitUntil(5_000) { compose.onAllNodesWithTag(NEXT_ALARM_STRIP_TAG).fetchSemanticsNodes().isNotEmpty() }
        val strip = compose.onNodeWithTag(NEXT_ALARM_STRIP_TAG).bounds()
        val cards = compose.onAllNodesWithTag(ALARM_CARD_TAG)
        val first = cards[0].bounds()
        val second = cards[1].bounds()
        // 見出しの文字 (30sp) は行の高さが 45 あり、帯が 78 より 1 高い
        assertEquals("見出しと上の余白 6", 84f, strip.top.value, 1f)
        for (b in listOf(strip, first, second)) {
            assertEquals(16f, b.left.value, 0.5f)
            assertEquals(344f, b.right.value, 0.5f)
        }
        assertEquals(12f, (first.top - strip.bottom).value, 0.5f)
        assertEquals(12f, (second.top - first.bottom).value, 0.5f)
    }

    @Test
    fun 札は高さ40で押すと選ばれる() {
        var count = 0
        show { NightChip("曜日", selected = false, onClick = { count++ }) }
        assertEquals(40f, compose.onNodeWithText("曜日").bounds().height.value, 0.5f)
        compose.onNodeWithText("曜日").performClick()
        assertEquals(1, count)
    }

    @Test
    fun 曜日の丸は36で押すと選ばれる() {
        var count = 0
        show { NightDayCircle("月", selected = false, onClick = { count++ }) }
        val circle = compose.onNodeWithText("月").bounds()
        assertEquals(36f, circle.height.value, 0.5f)
        assertEquals(36f, circle.width.value, 0.5f)
        compose.onNodeWithText("月").performClick()
        assertEquals(1, count)
    }

    @Test
    fun 編集の帯と札と曜日の並び() {
        showEdit()
        val back = compose.onNodeWithTag(NIGHT_TOP_BAR_BACK_TAG).bounds()
        assertEquals("帯の上の余白", 26f, back.top.value, 0.5f)
        assertEquals("戻るの左の余白", 12f, back.left.value, 0.5f)

        val once = compose.scrollIntoView(hasText("1回")).bounds()
        val weekly = compose.onNodeWithText("曜日").bounds()
        assertEquals("面の左 16 と中の余白 16", 32f, once.left.value, 0.5f)
        assertEquals("札の間", 8f, (weekly.left - once.right).value, 0.5f)
        assertEquals("札の高さ", 40f, once.height.value, 0.5f)

        compose.onNodeWithText("曜日").performClick()
        compose.settle()
        val days = listOf("日", "月", "火", "水", "木", "金", "土").map { compose.scrollIntoView(hasText(it)).bounds() }
        assertEquals("1行に並ぶ", 1, days.map { it.top }.distinct().size)
        days.zipWithNext { a, b -> assertEquals("曜日の間", 6f, (b.left - a.right).value, 0.5f) }

        compose.onNodeWithText("火").performClick()
        compose.settle()
        assertEquals(true, compose.onNodeWithText("火").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected))
        assertEquals(false, compose.onNodeWithText("水").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected))
    }

    /** 幅 320 では丸7つが1行に入らない。折り返さないと「土」がつぶれて選べない */
    @Test
    @Config(qualifiers = "ja-w320dp-h640dp-notnight-mdpi")
    fun 幅320でも曜日の丸は7つとも面の中に収まり選べる() {
        showEdit()
        compose.scrollIntoView(hasText("曜日")).performClick()
        compose.settle()
        for (label in listOf("日", "月", "火", "水", "木", "金", "土")) {
            val circle = compose.scrollIntoView(hasText(label)).bounds()
            assertEquals("$label の幅", 36f, circle.width.value, 0.5f)
            assertEquals("$label の高さ", 36f, circle.height.value, 0.5f)
            assertTrue("$label の右端 ${circle.right}", circle.right.value <= 288.5f)
        }
        val firstRow = compose.onNodeWithText("日").bounds()
        val lastRow = compose.onNodeWithText("土").bounds()
        assertEquals("行の間", 6f, (lastRow.top - firstRow.bottom).value, 0.5f)
        compose.onNodeWithText("土").performClick()
        compose.settle()
        assertEquals(true, compose.onNodeWithText("土").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected))
    }

    @Test
    fun 下の面は3本の線で区切り保存は高さ52() {
        showEdit()
        assertEquals(3, compose.onAllNodesWithTag(NIGHT_DIVIDER_TAG).fetchSemanticsNodes().size)
        assertEquals("スヌーズの札", 36f, compose.scrollIntoView(hasText("10分")).bounds().height.value, 0.5f)
        for (label in listOf("休止日を追加", "音を選ぶ")) {
            assertEquals(label, 44f, compose.scrollIntoView(hasContentDescription(label)).bounds().height.value, 0.5f)
        }
        val save = compose.scrollIntoView(hasText("保存")).assertHasClickAction().bounds()
        assertEquals(52f, save.height.value, 0.5f)
        assertEquals(16f, save.left.value, 0.5f)
        assertEquals(344f, save.right.value, 0.5f)
    }

    /** 休止日が多くても画面の外へ出ず、押すと1つだけ消える */
    @Test
    fun 休止日の札は折り返して押すと消える() {
        val dates = (1..6).map { LocalDate(2027, 11, 20 + it) }.toSet()
        runBlocking {
            app.container.repository.upsertStandaloneAlarm(
                StandaloneAlarm(id = 5, hour = 8, minute = 30, daysOfWeek = setOf(DayOfWeek.TUESDAY), exceptions = dates),
            )
        }
        showEdit(alarmId = 5)
        waitForText("11/26")
        val chips = dates.map { compose.scrollIntoView(hasText("${it.month.number}/${it.day}")).bounds() }
        chips.forEach { assertTrue("札の右端 ${it.right} が面の外", it.right.value <= 328.5f) }
        assertTrue("2行以上に折り返す", chips.last().top > chips.first().top || chips.map { it.left }.distinct().size < chips.size)

        compose.scrollIntoView(hasText("11/21")).performClick()
        compose.settle()
        assertEquals(0, compose.onAllNodesWithText("11/21").fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodesWithText("11/22").fetchSemanticsNodes().size)
    }

    private companion object {
        val WEEKDAYS = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
    }
}
