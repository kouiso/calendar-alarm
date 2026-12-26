package com.calendaralarm

import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTextExactly
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.data.AlarmRepository
import com.calendaralarm.shared.model.EventAction
import com.calendaralarm.shared.model.EventOverride
import com.calendaralarm.ui.AgendaList
import com.calendaralarm.ui.AgendaScreen
import com.calendaralarm.ui.DayTimelineView
import com.calendaralarm.ui.EventDetailSheet
import com.calendaralarm.ui.MonthView
import com.calendaralarm.ui.NextAlarmBanner
import com.calendaralarm.ui.NextAlarmStrip
import com.calendaralarm.ui.ThreeDayView
import com.calendaralarm.ui.eventDateOf
import com.calendaralarm.ui.theme.CalendarAlarmTheme
import com.calendaralarm.ui.theme.NIGHT_DIVIDER_TAG
import kotlin.time.Clock
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 予定の画面の形 (#338。板 d68/home.dc.html と d68/views.dc.html) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-notnight-mdpi")
class AgendaShapeTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private fun show(content: @Composable () -> Unit) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            CalendarAlarmTheme(darkTheme = false) { Surface(color = MaterialTheme.colorScheme.background) { content() } }
        }
        compose.waitForIdle()
    }

    private fun SemanticsNodeInteraction.bounds() = getUnclippedBoundsInRoot()

    private fun textBounds(text: String): DpRect = compose.onNodeWithText(text, useUnmergedTree = true).bounds()

    private fun buttonBounds(text: String): DpRect = compose.onNode(hasText(text) and hasClickAction()).bounds()

    private fun assertDp(message: String, expected: Float, actual: Float) = assertEquals(message, expected, actual, 0.5f)

    private fun textLayout(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.single()
    }

    /** WHY: 箱の端も getLineRight も切れた後の値になるので、文字が本来要る幅と比べる */
    private fun assertNotCut(layout: TextLayoutResult) {
        val text = layout.layoutInput.text.text
        assertEquals("$text は1行", 1, layout.lineCount)
        val needed = layout.multiParagraph.maxIntrinsicWidth
        assertTrue("$text が切れた。要る幅 $needed 箱 ${layout.size.width}", needed <= layout.size.width + 0.5f)
    }

    private fun assertNotCut(text: String) = assertNotCut(textLayout(text))

    private fun showList(items: List<AlarmRepository.AgendaItem> = AgendaBoardItems.all) =
        show { AgendaList(items = items, onSelect = {}, onToggle = { _, _ -> }) }

    /** 予定が無い端末で本当の画面を開き、見出しの下に部品が左右 16・間 12 で並ぶ事を見る */
    @Test
    fun 画面の中身は左右16で間12() {
        val app = ApplicationProvider.getApplicationContext<CalendarAlarmApp>()
        show { AgendaScreen(app.container.repository) }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("この先2週間の予定はありません").fetchSemanticsNodes().isNotEmpty()
        }
        // 切り替えは外の余白 2 を持つので、ボタンの端は 2 内側に来る
        val list = buttonBounds("一覧")
        val search = compose.onNodeWithContentDescription("予定を検索").bounds()
        val sync = compose.onNodeWithContentDescription("予定を取り込み直す").bounds()
        assertDp("切り替えの左", 18f, list.left.value)
        assertDp("同期の右", 344f, sync.right.value)
        assertDp("印の幅", 44f, search.width.value)
        assertDp("印の高さ", 44f, search.height.value)
        assertDp("印の間", 2f, (sync.left - search.right).value)
        assertDp("切り替えと印の間", 4f, (search.left - buttonBounds("時間軸").right).value)
        val eye = textBounds("次のアラーム")
        assertDp("欄の左 16 と中の余白 18", 34f, eye.left.value)
        assertEquals("見出し 78・上 6・欄の中 14", 98f, eye.top.value, 1.5f)
    }

    private fun assertViewModesNotBroken(labels: List<String>) {
        val app = ApplicationProvider.getApplicationContext<CalendarAlarmApp>()
        show { AgendaScreen(app.container.repository) }
        for (label in labels) {
            val layout = textLayout(label)
            val lines = (0 until layout.lineCount).map { label.substring(layout.getLineStart(it), layout.getLineEnd(it, true)) }
            // 1行か、語の間で折れた形のどちらか
            assertTrue("$lines", lines == listOf(label) || lines == label.split(" "))
            assertTrue("$label が切れた", layout.multiParagraph.minIntrinsicWidth <= layout.size.width + 0.5f)
        }
        val bounds = labels.map(::buttonBounds)
        for (b in bounds) assertTrue("押せる高さ ${b.height}", b.height.value >= 39.5f)
        bounds.zipWithNext { a, b -> assertDp("ボタンの間", 2f, (b.left - a.right).value) }
        assertTrue("押せる幅 ${bounds.map { it.width }}", bounds.all { it.width.value >= 44f })
    }

    @Test
    @Config(qualifiers = "en-w360dp-h740dp-notnight-mdpi", fontScale = 1.3f)
    fun 英語の大きい文字でも表示の切り替えは語の途中で折れない() =
        assertViewModesNotBroken(listOf("List", "3 days", "Month", "Timeline"))

    @Test
    fun 日本語の表示の切り替えは等幅のまま() {
        val labels = listOf("一覧", "3日", "月", "時間軸")
        assertViewModesNotBroken(labels)
        val widths = labels.map { buttonBounds(it).width.value }
        assertEquals("$widths", widths.min(), widths.max(), 1f)
    }

    @Test
    @Config(qualifiers = "en-w360dp-h740dp-notnight-mdpi", fontScale = 2f)
    fun 英語の文字200パーセントでも月の曜日は切れない() {
        show {
            Column(Modifier.padding(horizontal = 16.dp)) {
                MonthView(
                    month = AgendaBoardItems.DAY, items = emptyList(), focusDate = null,
                    onSelectDay = {}, onSelectEvent = {}, firstWeekday = 7,
                )
            }
        }
        for (day in listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")) {
            assertNotCut(day)
            val layout = textLayout(day)
            val needed = layout.multiParagraph.height
            assertTrue("$day の下が切れた。要る高さ $needed 箱 ${layout.size.height}", needed <= layout.size.height + 0.5f)
        }
    }

    @Test
    fun 一日に3件ある時は行の間に線が2本() {
        showList(AgendaBoardItems.all.take(3))
        assertEquals(2, compose.onAllNodesWithTag(NIGHT_DIVIDER_TAG).fetchSemanticsNodes().size)
    }

    @Test
    fun 一日に1件だけなら線は無い() {
        showList(listOf(AgendaBoardItems.trip))
        assertEquals(0, compose.onAllNodesWithTag(NIGHT_DIVIDER_TAG).fetchSemanticsNodes().size)
    }

    @Test
    fun 予定の行は高さ62以上で題の左は時刻の列と点の右() {
        showList(AgendaBoardItems.all.take(3))
        val row = buttonBounds("定例ミーティング")
        assertTrue("行の高さ ${row.height}", row.height.value >= 61.5f)
        assertDp("面の中の余白 16", 16f, row.left.value)
        assertDp("面の中の余白 16", 344f, row.right.value)
        // 時刻の列 + 間 10 + 点 8 + 間 10。列は板の 50 より、一番長い時刻が入る分だけ広い
        val column = textBounds("定例ミーティング").left.value - 16f - 28f
        assertTrue("時刻の列 $column", column in 50f..60f)
        for (time in listOf("9:00", "13:30", "18:00")) assertNotCut(time)
        val switch = compose.onAllNodes(isToggleable())[0].bounds()
        assertDp("スイッチの右", 344f, switch.right.value)
        assertDp("スイッチの高さ", 32f, switch.height.value)
    }

    private fun assertTimeColumnReadable() {
        showList(AgendaBoardItems.all.take(3))
        for (time in listOf("9:00", "13:30", "18:00")) assertNotCut(time)
        val dotLeft = textBounds("ジム").left.value - 18f
        assertTrue("時刻の右端 ${textBounds("18:00").right} 点の左端 $dotLeft", textBounds("18:00").right.value <= dotLeft)
        assertDp("題の左は行でそろう", textBounds("定例ミーティング").left.value, textBounds("ジム").left.value)
    }

    @Test
    @Config(fontScale = 1.3f)
    fun 大きい文字でも時刻は1行で点に重ならない() = assertTimeColumnReadable()

    /** Android 14 以上は大きい sp ほど拡大の倍率が小さい */
    @Test
    @Config(fontScale = 2f)
    fun 文字200パーセントでも時刻は切れず点に重ならない() = assertTimeColumnReadable()

    private fun useHours(hours: String) {
        val app = ApplicationProvider.getApplicationContext<CalendarAlarmApp>()
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, hours)
    }

    /** 題の文字の幅は題の長さで変わるので、題に使える幅を見る */
    private fun titleColumnWidth(title: String) = textLayout(title).layoutInput.constraints.maxWidth.toFloat()

    private fun assertTwelveHourTimeColumnReadable() {
        useHours("12")
        val late = AgendaBoardItems.timed("Gym", AgendaBoardItems.at(22), 44)
        showList(listOf(AgendaBoardItems.meeting, late))
        for (time in listOf("9:00 AM", "10:00 PM", "~10:44 PM")) assertNotCut(time)
        val dotLeft = textBounds("Gym").left.value - 18f
        assertTrue("時刻の右端 ${textBounds("10:00 PM").right} 点の左端 $dotLeft", textBounds("10:00 PM").right.value <= dotLeft)
        assertDp("題の左は行でそろう", textBounds("定例ミーティング").left.value, textBounds("Gym").left.value)
        val titleWidth = titleColumnWidth("定例ミーティング")
        assertTrue("題の幅が残る $titleWidth", titleWidth >= 96f)
    }

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h740dp-notnight-mdpi")
    fun 十二時間表記でも時刻は1行で点に重ならない() = assertTwelveHourTimeColumnReadable()

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h740dp-notnight-mdpi", fontScale = 1.3f)
    fun 十二時間表記の大きい文字でも時刻は1行で点に重ならない() = assertTwelveHourTimeColumnReadable()

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h740dp-notnight-mdpi", fontScale = 2f)
    fun 十二時間表記の文字200パーセントでも時刻は1行で点に重ならない() = assertTwelveHourTimeColumnReadable()

    /** 20時台は「18:00」より字の幅が広い。前に0が付く地域では朝の時刻も広い */
    private fun assertWideTwentyFourHourTimesNotCut(morning: String) {
        useHours("24")
        val times = listOf(0 to 0, 9 to 0, 20 to 0, 22 to 44)
        showList(times.map { (h, m) -> AgendaBoardItems.timed("予定$h", AgendaBoardItems.at(h, m), 30) })
        for (time in listOf(morning, "20:00", "22:44")) assertNotCut(time)
        val dotLeft = textBounds("予定20").left.value - 18f
        assertTrue("時刻の右端 ${textBounds("20:00").right} 点の左端 $dotLeft", textBounds("20:00").right.value <= dotLeft)
    }

    @Test
    fun 二十四時間表記の夜の時刻は切れない() = assertWideTwentyFourHourTimesNotCut("0:00")

    @Test
    @Config(qualifiers = "en-rGB-w360dp-h740dp-notnight-mdpi")
    fun 前に0が付く二十四時間表記でも時刻は切れない() = assertWideTwentyFourHourTimesNotCut("00:00")

    @Test
    @Config(qualifiers = "en-rGB-w360dp-h740dp-notnight-mdpi", fontScale = 2f)
    fun 前に0が付く二十四時間表記は文字200パーセントでも切れない() = assertWideTwentyFourHourTimesNotCut("00:00")

    private fun showNext(title: String) = show {
        Column(Modifier.padding(horizontal = 16.dp)) {
            NextAlarmBanner(title, AgendaBoardItems.at(22, 44), "Ready to ring")
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h740dp-notnight-mdpi")
    fun 十二時間表記でも次のアラームの題は切れない() {
        useHours("12")
        showNext("Weekly team meeting")
        assertNotCut("Weekly team meeting")
        assertNotCut("10:44 PM")
    }

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h740dp-notnight-mdpi")
    fun 次のアラームの長い題は省略の印で終わる() {
        useHours("12")
        val title = "Quarterly planning with the whole design team"
        showNext(title)
        assertTrue("省略の印が無い", textLayout(title).isLineEllipsized(0))
    }

    @Test
    fun 二十四時間表記の次のアラームの時刻は44で小見出しは11() {
        useHours("24")
        showNext("定例ミーティング")
        val time = textLayout("22:44").layoutInput.style
        assertEquals(44.sp, time.fontSize)
        assertEquals(FontWeight.Light, time.fontWeight)
        val eyebrow = textLayout("次のアラーム").layoutInput.style
        assertEquals(11.sp, eyebrow.fontSize)
        assertEquals(0.14.em, eyebrow.letterSpacing)
    }

    private fun stripLayout(title: String): TextLayoutResult {
        show {
            Column(Modifier.padding(horizontal = 16.dp)) { NextAlarmStrip(AgendaBoardItems.at(22, 44), title) }
        }
        val results = mutableListOf<TextLayoutResult>()
        compose.onNode(hasText(title, substring = true), useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.single()
    }

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h740dp-notnight-mdpi")
    fun 十二時間表記の次のアラームの帯は2行で名前まで読める() {
        useHours("12")
        val layout = stripLayout("Morning workout")
        assertEquals(2, layout.lineCount)
        assertTrue("名前が切れた", !layout.didOverflowHeight && !layout.isLineEllipsized(1))
    }

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h740dp-notnight-mdpi")
    fun 二十四時間表記の次のアラームの帯は1行のままで長い名前は省略の印で終わる() {
        useHours("24")
        val layout = stripLayout("Morning workout with the whole team")
        assertEquals(1, layout.lineCount)
        assertTrue("省略の印が無い", layout.isLineEllipsized(0))
    }

    /** アプリが動いている間に端末の時間帯が変わった形にする。渡す予定は、変わった後の時間帯の20時から1時間 */
    private fun afterZoneChange(check: (AlarmRepository.AgendaItem) -> Unit) {
        val before = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Tokyo"))
            eventDateOf(AgendaBoardItems.meeting)
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/Los_Angeles"))
            check(AgendaBoardItems.timed("夕会", AgendaBoardItems.at(20), 60))
        } finally {
            java.util.TimeZone.setDefault(before)
        }
    }

    @Test
    fun 時間帯が変わっても時間軸の時刻の文字と置く高さがそろう() = afterZoneChange { evening ->
        show { DayTimelineView(date = AgendaBoardItems.DAY, items = listOf(evening), onSelectEvent = {}) }
        textBounds("20:00〜21:00")
        val axis = textBounds("20:00")
        assertEquals("20時の線の高さ", (axis.top + axis.bottom).value / 2, buttonBounds("夕会").top.value, 1f)
    }

    @Test
    fun 時間帯が変わっても3日表示の予定は時刻の文字と同じ日の列に入る() = afterZoneChange { evening ->
        show { ThreeDayView(startDate = AgendaBoardItems.DAY, items = listOf(evening), onSelectDay = {}, onSelectEvent = {}) }
        textBounds("20:00")
        val titleLeft = textBounds("夕会").left.value
        assertDp("最初の日の列", textBounds("29(火)").left.value + 9f, titleLeft)
    }

    @Test
    fun 日付の見出しは左6で面との間8() {
        showList()
        val header = textBounds("10/29(火)")
        assertDp("左", 6f, header.left.value)
        val row = buttonBounds("定例ミーティング")
        assertDp("面の上端まで", 8f, (row.top - header.bottom).value - 4f)
        val nextHeader = textBounds("10/30(水)")
        assertDp("前の面の下 12 と見出しの上 4", 16f, (nextHeader.top - buttonBounds("ジム").bottom).value - 4f)
    }

    @Test
    fun 月のますは高さ40() {
        var tapped: LocalDate? = null
        show {
            MonthView(
                month = AgendaBoardItems.DAY, items = AgendaBoardItems.all, focusDate = AgendaBoardItems.DAY,
                onSelectDay = { tapped = it }, onSelectEvent = {}, firstWeekday = 7,
            )
        }
        assertDp("ますの高さ", 40f, buttonBounds("15").height.value)
        assertDp("曜日の見出しから最初の週まで 22", 22f, (buttonBounds("5").top - textBounds("日").top).value)
        assertEquals("下の一覧は面と線", 2, compose.onAllNodesWithTag(NIGHT_DIVIDER_TAG).fetchSemanticsNodes().size)
        compose.onNode(hasText("15") and hasClickAction()).performClick()
        assertEquals(LocalDate(2030, 10, 15), tapped)
    }

    @Test
    fun 三日の列の間は8() {
        show {
            ThreeDayView(
                startDate = AgendaBoardItems.DAY, items = AgendaBoardItems.all, onSelectDay = {}, onSelectEvent = {},
            )
        }
        val first = textBounds("29(火)")
        val second = textBounds("30(水)")
        assertDp("列の左", 0f, first.left.value)
        assertDp("列の間", 8f, (second.left - first.right).value)
        val block = buttonBounds("定例ミーティング")
        assertDp("予定の幅は列いっぱい", first.width.value, block.width.value)
        assertDp("予定の間", 6f, (buttonBounds("歯医者").top - block.bottom).value)
        assertDp("予定の中の余白", 9f, (textBounds("9:00").left - block.left).value)
    }

    @Test
    fun 時間軸の予定は左46右2で時刻は線の高さ() {
        show { DayTimelineView(date = AgendaBoardItems.DAY, items = AgendaBoardItems.all, onSelectEvent = {}) }
        val block = compose.onNode(hasText("定例ミーティング") and hasClickAction()).performScrollTo().bounds()
        assertDp("左", 46f, block.left.value)
        assertDp("右", 358f, block.right.value)
        assertDp("1時間の高さ", 48f, block.height.value)
        val label = textBounds("09:00")
        assertDp("時刻の文字の幅", 36f, label.width.value)
        assertEquals("時刻の文字の中央が線の高さ", block.top.value, (label.top + label.bottom).value / 2, 1f)
    }

    private fun assertAxisReadable() {
        show { DayTimelineView(date = AgendaBoardItems.DAY, items = AgendaBoardItems.all, onSelectEvent = {}) }
        val block = compose.onNode(hasText("定例ミーティング") and hasClickAction()).bounds()
        for (h in 0..23) assertNotCut("%02d:00".format(h))
        val label = textBounds("09:00")
        assertDp("目盛りと予定の間", 10f, (block.left - label.right).value)
        assertEquals("時刻の文字の中央が線の高さ", block.top.value, (label.top + label.bottom).value / 2, 1f)
        assertNotCut("9:00〜10:00")
        assertTrue("予定の時刻が下で切れない", !textLayout("9:00〜10:00").didOverflowHeight)
    }

    @Test
    @Config(fontScale = 1.3f)
    fun 大きい文字でも時間軸の目盛りは切れず予定に重ならない() = assertAxisReadable()

    @Test
    @Config(fontScale = 2f)
    fun 文字200パーセントでも時間軸の目盛りは切れず予定に重ならない() = assertAxisReadable()

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h740dp-notnight-mdpi")
    fun 十二時間表記でも時間軸の目盛りは切れず予定に重ならない() {
        useHours("12")
        show { DayTimelineView(date = AgendaBoardItems.DAY, items = listOf(AgendaBoardItems.dentist), onSelectEvent = {}) }
        for (half in listOf("AM", "PM")) for (h in 1..12) assertNotCut("$h:00 $half")
        val block = compose.onNode(hasText("歯医者") and hasClickAction()).performScrollTo().bounds()
        assertDp("目盛りと予定の間", 10f, (block.left - textBounds("12:00 PM").right).value)
    }

    @Test
    fun 今の時刻の線は時刻の高さで文字が切れない() = assertNowLine()

    @Test
    @Config(fontScale = 2f)
    fun 文字200パーセントでも今の時刻の線は時刻の高さ() = assertNowLine()

    private fun assertNowLine() {
        val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        show { DayTimelineView(date = today, items = emptyList(), onSelectEvent = {}) }
        val matcher = SemanticsMatcher("今 HH:mm") { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { NOW.matches(it.text) } == true
        }
        val now = compose.onNode(matcher, useUnmergedTree = true)
        val results = mutableListOf<TextLayoutResult>()
        now.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        val layout = results.single()
        assertNotCut(layout)
        val (hour, minute) = NOW.matchEntire(layout.layoutInput.text.text)!!.destructured
        val midnight = textBounds("00:00").let { (it.top + it.bottom).value / 2 }
        val expected = midnight + 48f * layout.layoutInput.density.fontScale * (hour.toInt() * 60 + minute.toInt()) / 60
        assertEquals("線の高さ", expected, now.bounds().let { (it.top + it.bottom).value / 2 }, 1.5f)
        val nowMinute = hour.toInt() * 60 + minute.toInt()
        val covered = com.calendaralarm.ui.coveredHour(nowMinute)
        val hidden = (0..23).filter { h ->
            val tick = mutableListOf<TextLayoutResult>()
            compose.onNode(hasTextExactly("%02d:00".format(h)), useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(tick)
            tick.single().layoutInput.style.color == androidx.compose.ui.graphics.Color.Transparent
        }
        assertEquals("「今」の文字に近い目盛りだけを隠す", listOfNotNull(covered).filter { it < 24 }, hidden)
    }

    /** 余白を板の 5 のままにすると、短い予定は題の高さが残らない */
    @Test
    fun 時間軸の短い予定も題が読める() {
        val items = listOf(
            AgendaBoardItems.timed("十五分", AgendaBoardItems.at(9), 15),
            AgendaBoardItems.timed("三十分", AgendaBoardItems.at(10), 30),
            AgendaBoardItems.timed("四十五分", AgendaBoardItems.at(11), 45),
        )
        show { DayTimelineView(date = AgendaBoardItems.DAY, items = items, onSelectEvent = {}) }
        assertDp("15分は面の高さを全部使う", 12f, textBounds("十五分").height.value)
        assertTrue("30分の題 ${textBounds("三十分").height}", textBounds("三十分").height.value >= 17f)
        val range = textBounds("11:00〜11:45")
        assertTrue("45分は時刻も収まる $range", range.height.value >= 13f && range.bottom <= buttonBounds("四十五分").bottom)
    }

    private fun showDetail(
        item: AlarmRepository.AgendaItem,
        onOverride: (EventOverride) -> Unit = {},
    ) = show {
        Column {
            EventDetailSheet(
                item = item, weatherEnabled = false, onOverride = onOverride, onClearOverride = {},
                weatherLoader = { null },
            )
        }
    }

    @Test
    fun 詳細の3択は切り替えの形() {
        val calls = mutableListOf<EventOverride>()
        showDetail(AgendaBoardItems.meeting) { calls += it }
        assertDp("高さ", 40f, buttonBounds("通知のみ").height.value)
        assertDp("左 22 と外の余白 2", 24f, buttonBounds("アラーム").left.value)
        assertDp("2段の間 6 と余白 2+2", 10f, (buttonBounds("15分前").top - buttonBounds("5分前").bottom).value)
        val radio = SemanticsMatcher("RadioButton") { it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton }
        assertEquals("3択と何分前 6つ", 9, compose.onAllNodes(radio).fetchSemanticsNodes().size)
        compose.onNode(hasText("アラーム") and hasClickAction()).assertIsSelected()
        compose.onNode(hasText("通知のみ") and hasClickAction()).assertIsNotSelected()
        compose.onNode(hasText("10分前") and hasClickAction()).assertIsSelected()

        compose.onNode(hasText("通知のみ") and hasClickAction()).performClick()
        compose.onNode(hasText("30分前") and hasClickAction()).performClick()
        assertEquals(
            "触った項目だけを渡す",
            listOf(EventOverride(action = EventAction.NOTIFY), EventOverride(minutesBefore = 30)),
            calls.toList(),
        )
    }

    @Test
    @Config(qualifiers = "ja-w320dp-h1600dp-mdpi", fontScale = 2f)
    fun 狭い幅で文字200パーセントでも切り替えの文字は欠けない() {
        showDetail(AgendaBoardItems.meeting)
        for (label in listOf("アラーム", "通知のみ", "鳴らさない", "10分前", "1時間前")) {
            val layout = textLayout(label)
            assertTrue("$label の文字の高さ ${layout.multiParagraph.height} 箱 ${layout.size.height}", !layout.didOverflowHeight)
        }
        assertDp("隣と同じ高さ", buttonBounds("鳴らさない").height.value, buttonBounds("アラーム").height.value)
    }

    @Test
    fun 詳細の追加の札は高さ40で間8() {
        val calls = mutableListOf<List<Int>?>()
        showDetail(AgendaBoardItems.meeting) { touched -> calls += touched.extraOffsets }
        val start = buttonBounds("+開始時")
        val five = buttonBounds("+5分前")
        assertDp("高さ", 40f, start.height.value)
        assertDp("間", 8f, (five.left - start.right).value)
        compose.onNodeWithText("+5分前").assertIsSelected()
        compose.onNodeWithText("+15分前").assertIsNotSelected().performClick()
        assertEquals(listOf<List<Int>?>(listOf(5, 15)), calls.toList())
    }

    @Test
    fun 決まった候補に無い何分前はどれも選ばない() {
        showDetail(AgendaBoardItems.timed("会議", AgendaBoardItems.at(9), 60, minutesBefore = 20))
        for (label in listOf("開始時", "5分前", "10分前", "15分前", "30分前", "1時間前")) {
            compose.onNode(hasText(label) and hasClickAction()).assertIsNotSelected()
        }
    }

    private companion object {
        val NOW = Regex("今 (\\d\\d):(\\d\\d)")
    }

    @Test
    @Config(qualifiers = "en-w360dp-h740dp-notnight-mdpi")
    fun 英語でも表示の切り替えは1行() {
        val app = ApplicationProvider.getApplicationContext<CalendarAlarmApp>()
        show { AgendaScreen(app.container.repository) }
        for (label in listOf("List", "3 days", "Month", "Timeline")) {
            assertNotCut(label)
            val pad = buttonBounds(label).width.value - textLayout(label).multiParagraph.maxIntrinsicWidth
            assertTrue("$label の左右の余白 $pad", pad >= 8f)
        }
    }

    @Test
    @Config(qualifiers = "en-w360dp-h740dp-notnight-mdpi")
    fun 英語の終日は語の間で折れて切れない() {
        // WHY: 時刻の列が狭いのは24時間表記の時
        useHours("24")
        showList(listOf(AgendaBoardItems.trip))
        val layout = textLayout("All day")
        val lines = (0 until layout.lineCount).map { "All day".substring(layout.getLineStart(it), layout.getLineEnd(it, true)) }
        assertEquals("All day", lines.joinToString(" "))
        assertTrue("$lines が切れた", !layout.didOverflowWidth && !layout.didOverflowHeight)
    }

    @Test
    @Config(qualifiers = "en-w360dp-h740dp-notnight-mdpi")
    fun 英語でも詳細の切り替えは1行() {
        showDetail(AgendaBoardItems.meeting)
        val labels = listOf("Alarm", "Notify only", "Don't ring", "At start", "10 min before", "30 min before", "1 h before")
        for (label in labels) assertNotCut(label)
    }
}
