package jp.calendaralarm.app

import android.content.res.Resources
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.data.db.AuditLogEntity
import jp.calendaralarm.app.shared.logic.SnoozePresetChoices
import jp.calendaralarm.app.shared.model.AccountSetting
import jp.calendaralarm.app.shared.model.CalendarSource
import jp.calendaralarm.app.shared.model.InviteFilter
import jp.calendaralarm.app.shared.model.InviteStatus
import jp.calendaralarm.app.ui.AboutImportDialog
import jp.calendaralarm.app.ui.AccountHeader
import jp.calendaralarm.app.data.ManualSyncStatus
import jp.calendaralarm.app.data.ManualSyncStatus.Phase
import jp.calendaralarm.app.ui.CalendarActionsCard
import jp.calendaralarm.app.ui.CalendarRow
import jp.calendaralarm.app.ui.DefaultSnoozeBlock
import jp.calendaralarm.app.ui.InviteFilterRow
import jp.calendaralarm.app.ui.RingLogHead
import jp.calendaralarm.app.ui.SettingsSection
import jp.calendaralarm.app.ui.SettingsSectionScreen
import jp.calendaralarm.app.ui.SnoozePresetBlock
import jp.calendaralarm.app.ui.leadLabel
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 設定の行 (アイコン + チップやスイッチ) が、狭い画面と大きい文字でも全部見えて押せる (#204)。
 * 招待予定のチップ (出席・未定・未回答・辞退)、スヌーズの選択肢 9 枚、カレンダーの行の3択を見る。
 * 文字幅を実測させるため NATIVE グラフィックスで描く。外側の余白は設定画面のカード (画面 16dp + カード 14dp) と同じにする。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h800dp-xxhdpi", fontScale = 1.3f)
class SettingRowLayoutTest {

    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private val labels = listOf("出席", "未定", "未回答", "辞退")

    private fun show(onToggle: (InviteStatus) -> Unit = {}) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            MaterialTheme {
                Column(Modifier.fillMaxWidth().padding(horizontal = 30.dp)) {
                    InviteFilterRow(InviteFilter(), onToggle)
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `大きい文字でも4枚とも画面の中に収まり、文字が潰れない`() {
        show()
        val rootRight = compose.onRoot().fetchSemanticsNode().boundsInRoot.right
        labels.forEach { label ->
            val b = compose.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue("$label が画面の右端からはみ出さないこと (right=${b.right} root=$rootRight)", b.right <= rootRight)
            // 1 文字ずつに潰れると高さが文字数ぶん伸び、幅が 1 文字ぶんになる
            assertTrue("$label の幅が潰れないこと (width=${b.width} height=${b.height})", b.width > b.height)
        }
    }

    @Test
    fun `右端の辞退も押せて、辞退を切り替える`() {
        var toggled: InviteStatus? = null
        show { toggled = it }
        compose.onNodeWithText("辞退").performClick()
        assertEquals(InviteStatus.DECLINED, toggled)
    }

    /** 設定のカードの中と同じ幅に置く。返すのは文字の表と、カードの中身の右端 (px) */
    private fun showInCard(content: @Composable () -> Unit): Pair<Resources, Float> {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            MaterialTheme { Column(Modifier.fillMaxWidth().padding(horizontal = 30.dp)) { content() } }
        }
        compose.waitForIdle()
        val res = activity.resources
        return res to (res.configuration.screenWidthDp - 30) * res.displayMetrics.density
    }

    /** 同じ言葉が何か所かに出る時は全部を見る */
    private fun assertAllShown(texts: List<String>, right: Float) = texts.forEach { text ->
        val nodes = compose.onAllNodesWithText(text, useUnmergedTree = true)
        val count = nodes.fetchSemanticsNodes().size
        assertTrue("$text が無い", count > 0)
        repeat(count) {
            assertNotClipped(nodes[it])
            val b = nodes[it].fetchSemanticsNode().boundsInRoot
            assertTrue("$text が右端 $right からはみ出す (${b.right})", b.right <= right + 1f)
        }
    }

    @Test
    fun `スヌーズの選択肢9枚も折り返して全部見える`() {
        val (res, _) = showInCard { SnoozePresetBlock(listOf(10), largeButtons = false) {} }
        val rootRight = compose.onRoot().fetchSemanticsNode().boundsInRoot.right
        val density = res.displayMetrics.density
        SnoozePresetChoices.all.forEach { m ->
            val b = compose.onNodeWithText("${m}分", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue("${m}分 が画面の中にあること (right=${b.right} root=$rootRight)", b.right <= rootRight)
            assertTrue("${m}分 の幅が潰れないこと (width=${b.width} height=${b.height})", b.width > b.height)
            val touch = compose.onNodeWithText("${m}分").fetchSemanticsNode().touchBoundsInRoot
            assertTrue("${m}分 の押せる高さ ${touch.height}", touch.height >= 48 * density - 1f)
        }
    }

    /** 見出し・説明・注記・札が、切れずに画面の中に収まる */
    private fun assertSnoozeBlocksReadable() {
        val (res, right) = showInCard {
            DefaultSnoozeBlock(10) {}
            SnoozePresetBlock(emptyList(), largeButtons = true) {}
        }
        val max = SnoozePresetChoices.MAX_ON_RINGING_SCREEN
        val texts = listOf(
            res.getString(R.string.settings_snooze_title), res.getString(R.string.settings_snooze_presets_title),
            res.getString(R.string.settings_snooze_presets_note, max), res.getString(R.string.settings_snooze_presets_none),
            res.getString(R.string.settings_snooze_presets_large),
        ) + SnoozePresetChoices.all.map { res.getString(R.string.unit_minutes_value, it) }
        assertAllShown(texts, right)
    }

    @Test
    @Config(qualifiers = "ja-w360dp-h2000dp-mdpi", fontScale = 2f)
    fun `スヌーズの2つの設定は幅360の200パーセントでも読める`() = assertSnoozeBlocksReadable()

    @Test
    @Config(qualifiers = "en-w360dp-h2000dp-mdpi", fontScale = 2f)
    fun `英語のスヌーズの2つの設定は幅360の200パーセントでも読める`() = assertSnoozeBlocksReadable()

    /** カレンダーの3つの操作 (#218)。結果の1行が出ている時も、言葉が切れず 48dp の高さで押せる */
    private fun assertCalendarActionsReadable() {
        val (res, right) = showInCard { CalendarActionsCard(ManualSyncStatus(Phase.FAILED), 0L, {}, {}, {}) }
        val titles = listOf(R.string.settings_calendar_add_account, R.string.settings_calendar_resync, R.string.settings_calendar_about)
            .map { res.getString(it) }
        assertAllShown(
            titles + listOf(R.string.settings_calendar_add_account_note, R.string.sync_failed).map { res.getString(it) },
            right,
        )
        titles.forEach { title ->
            val row = compose.onNodeWithText(title).fetchSemanticsNode().size
            assertTrue("$title の押せる高さ ${row.height}", row.height >= 48 * res.displayMetrics.density)
        }
    }

    @Test
    @Config(qualifiers = "ja-w360dp-h2000dp-mdpi")
    fun `カレンダーの3つの操作は幅360で読めて押せる`() {
        // WHY: @Config の fontScale = 1f は既定の値なので、クラスの 1.3 を上書きしない
        RuntimeEnvironment.setFontScale(1f)
        assertCalendarActionsReadable()
    }

    @Test
    @Config(qualifiers = "ja-w320dp-h2000dp-mdpi", fontScale = 2f)
    fun `カレンダーの3つの操作は幅320の200パーセントでも読めて押せる`() = assertCalendarActionsReadable()

    @Test
    @Config(qualifiers = "en-w320dp-h2000dp-mdpi", fontScale = 2f)
    fun `英語のカレンダーの3つの操作は幅320の200パーセントでも読めて押せる`() = assertCalendarActionsReadable()

    @Test
    @Config(qualifiers = "ja-w320dp-h568dp-mdpi", fontScale = 2f)
    fun `取り込みについての説明は、低い画面の200パーセントでも最後まで流せる`() {
        showInCard { AboutImportDialog {} }
        val body = compose.onNodeWithText("Microsoft（Outlook・Exchange）", substring = true)
        val range = body.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue("試験の画面で説明があふれていない", range.maxValue() > 0f)
        assertNotClipped(body)
    }

    @Test
    @Config(qualifiers = "en-w360dp-h9000dp-mdpi")
    fun `英語の長い見出しがスイッチに重ならない`() {
        assertSwitchTitles(SettingsSection.SOUND, "Gradually increase volume", "Vibration", "Mute all alarms")
        assertSwitchTitles(SettingsSection.SNOOZE, "Snooze automatically if left ringing")
    }

    private fun showSection(section: SettingsSection): ActivityController<ComponentActivity> {
        val container = ApplicationProvider.getApplicationContext<CalendarAlarmApp>().container
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent {
            MaterialTheme { SettingsSectionScreen(section, container.repository, container.settings, onBack = {}) }
        }
        return controller
    }

    private fun assertSwitchTitles(section: SettingsSection, vararg titles: String) {
        val controller = showSection(section)
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(titles.last()).fetchSemanticsNodes().isNotEmpty()
        }
        val switches = compose.onAllNodes(isToggleable()).fetchSemanticsNodes().map { it.boundsInRoot }
        titles.forEach { title ->
            val text = compose.onNodeWithText(title).fetchSemanticsNode().boundsInRoot
            val switch = switches.first { text.center.y in it.top..it.bottom }
            assertTrue("$title (right=${text.right}) がスイッチ (left=${switch.left}) に重なる", text.right <= switch.left)
            assertTrue("$title のスイッチの幅が潰れる (${switch.width})", switch.width >= 52f)
            assertTrue("$title のスイッチがカードの余白へ出る (${switch.right})", switch.right <= 330f)
        }
        // WHY: 壊さないと次の画面と根が2つになる
        controller.pause().stop().destroy()
    }

    /** 12時間表記のために列を伸ばせるようにしても、日本語の24時間表記は一番長い日時まで 88 のまま */
    @Test
    fun `鳴動ログの日時の列は日本語の24時間表記で88のまま`() {
        // WHY: @Config の fontScale = 1f は既定の値なので、クラスの 1.3 を上書きしない
        RuntimeEnvironment.setFontScale(1f)
        val at = java.time.LocalDateTime.of(2026, 12, 24, 23, 58).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            MaterialTheme { RingLogHead(AuditLogEntity(atMillis = at, action = "MISS", detail = "", instanceId = "ev:k:b0", title = "会議")) }
        }
        compose.waitForIdle()
        assertEquals(1, layoutOf(compose.onNodeWithText("12/24 23:58")).lineCount)
        // 札の中の余白 8
        val label = compose.onNodeWithText(activity.getString(R.string.settings_ring_log_missed)).getUnclippedBoundsInRoot()
        assertEquals(88f + 8f, label.left.value, 0.5f)
    }

    @Test
    @Config(qualifiers = "en-rUS-w320dp-h740dp-mdpi", fontScale = 2f)
    fun `鳴動ログは12時間表記と大きい文字で日時を上の段に出し、札と題が読める`() {
        val at = java.time.LocalDateTime.of(2026, 12, 24, 22, 58).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        Settings.System.putString(activity.contentResolver, Settings.System.TIME_12_24, "12")
        activity.setContent {
            MaterialTheme {
                Column(Modifier.width(252.dp)) {
                    RingLogHead(AuditLogEntity(atMillis = at, action = "DISMISS", detail = "", instanceId = "ev:k:b0", title = "Weekly team meeting"))
                }
            }
        }
        compose.waitForIdle()
        val label = compose.onNodeWithText(activity.getString(R.string.settings_ring_log_dismissed))
        assertEquals(1, layoutOf(label).lineCount)
        val time = compose.onNodeWithText("12/24", substring = true)
        assertTrue("札が日時の下に無い", label.getUnclippedBoundsInRoot().top >= time.getUnclippedBoundsInRoot().bottom)
        val title = compose.onNodeWithText("Weekly team meeting").getUnclippedBoundsInRoot()
        assertTrue("題の幅 ${title.right - title.left}", title.right - title.left >= 48.dp)
    }

    private fun layoutOf(node: SemanticsNodeInteraction): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.single()
    }

    private fun assertNotClipped(node: SemanticsNodeInteraction): TextLayoutResult {
        val layout = layoutOf(node)
        val right = (0 until layout.lineCount).maxOf { layout.getLineRight(it) }
        assertFalse(
            "${layout.layoutInput.text.text} の末尾が切れる (${layout.size} 右端 $right)",
            layout.didOverflowHeight || right > layout.size.width + 1f,
        )
        return layout
    }

    // NOTE: hasVisualOverflow は幅が余る1行でも真になるので使わず、高さと行の右端で見る
    /** 単語の途中で折れず、末尾まで描かれている */
    private fun assertReadable(node: SemanticsNodeInteraction) {
        val layout = assertNotClipped(node)
        val text = layout.layoutInput.text.text
        val brokenLines = (0 until layout.lineCount - 1).map { layout.getLineEnd(it) }.filter { !text[it - 1].isWhitespace() }
        assertTrue("$text が単語の途中で折れる (${layout.size} ${layout.lineCount}行)", brokenLines.isEmpty())
    }

    private fun assertEnglishSettingsReadable() {
        assertSectionReadable(
            SettingsSection.RING_TIMES,
            "For an event at 9:00 AM", "8:55 AM", "Google", "9:00 AM", "App, Event", "At start", "15 min before", "Calendar times only",
        )
        assertSectionReadable(
            SettingsSection.SNOOZE, "Rings at 6:30 AM, then snooze", "Again at 6:40 AM", "5 min", "10 min", "15 min",
        )
    }

    private fun assertSectionReadable(section: SettingsSection, vararg texts: String) {
        val controller = showSection(section)
        compose.waitUntil(timeoutMillis = 5_000) {
            texts.all { compose.onAllNodesWithText(it, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        }
        texts.forEach { text ->
            val nodes = compose.onAllNodesWithText(text, useUnmergedTree = true)
            repeat(nodes.fetchSemanticsNodes().size) { assertReadable(nodes[it]) }
        }
        controller.pause().stop().destroy()
    }

    @Test
    @Config(qualifiers = "en-w320dp-h9000dp-mdpi", fontScale = 2f)
    fun `英語の例の行とスヌーズの長さは幅320の200パーセントでも読める`() = assertEnglishSettingsReadable()

    @Test
    @Config(qualifiers = "en-w360dp-h9000dp-mdpi", fontScale = 2f)
    fun `英語の例の行とスヌーズの長さは幅360の200パーセントでも読める`() = assertEnglishSettingsReadable()

    private fun assertAllDayTimeShown() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            MaterialTheme {
                Column(Modifier.fillMaxWidth().padding(horizontal = 30.dp)) {
                    CalendarRow(
                        CalendarSource(id = "1", name = "Work", accountName = "a@example.com", color = 0),
                        pref = null, defaultMinutes = 10, onChange = { _, _, _, _, _ -> },
                    )
                }
            }
        }
        compose.waitForIdle()
        val layout = layoutOf(compose.onNodeWithText("All day: 9:00", substring = true, useUnmergedTree = true))
        assertFalse("終日の時刻が切れる (${layout.lineCount}行)", layout.didOverflowHeight)
    }

    @Test
    @Config(qualifiers = "en-w360dp-h800dp-mdpi", fontScale = 1f)
    fun `英語のカレンダーの行で終日の時刻まで見える`() = assertAllDayTimeShown()

    @Test
    @Config(qualifiers = "en-w320dp-h800dp-mdpi", fontScale = 2f)
    fun `英語のカレンダーの行は幅320の200パーセントでも終日の時刻まで見える`() = assertAllDayTimeShown()

    /** 開いたカレンダーの行の、4つの見出しと札の全部 (#224) */
    private fun assertCalendarRowReadable(fontScale: Float) {
        // WHY: @Config の fontScale = 1f は既定の値なので、クラスの 1.3 を上書きしない
        RuntimeEnvironment.setFontScale(fontScale)
        val calendar = CalendarSource(id = "1", name = "Work", accountName = "a@example.com", color = 0)
        val (res, right) = showInCard {
            CalendarRow(calendar, pref = null, defaultMinutes = 10, onChange = { _, _, _, _, _ -> })
        }
        compose.onNodeWithText("Work").performClick()
        compose.waitForIdle()
        val texts = listOf(
            R.string.settings_minutes_before_title, R.string.settings_calendar_all_day_title, R.string.action_label_start,
            R.string.action_label_reminder, R.string.action_alarm, R.string.action_notify, R.string.action_mute,
        ).map { res.getString(it) } + listOf(0, 5, 10, 15, 30).map { leadLabel(res, it) } +
            res.getString(R.string.settings_default_minutes_label, leadLabel(res, 10))
        assertAllShown(texts, right)
        // 終日・予定の開始・「○分前」の通知の3か所で同じ言葉を使う
        assertEquals(3, compose.onAllNodesWithText(res.getString(R.string.action_mute)).fetchSemanticsNodes().size)
    }

    @Test
    @Config(qualifiers = "ja-w360dp-h2000dp-mdpi")
    fun `カレンダーの行の見出しと3択は幅360で切れない`() = assertCalendarRowReadable(1f)

    @Test
    @Config(qualifiers = "ja-w360dp-h2000dp-mdpi")
    fun `カレンダーの行の見出しと3択は幅360の200パーセントでも切れない`() = assertCalendarRowReadable(2f)

    @Test
    @Config(qualifiers = "en-w360dp-h2000dp-mdpi")
    fun `英語のカレンダーの行の見出しと3択は幅360で切れない`() = assertCalendarRowReadable(1f)

    @Test
    @Config(qualifiers = "en-w360dp-h2000dp-mdpi")
    fun `英語のカレンダーの行の見出しと3択は幅360の200パーセントでも切れない`() = assertCalendarRowReadable(2f)

    @Test
    @Config(qualifiers = "en-w360dp-h2000dp-mdpi", fontScale = 2f)
    fun `英語のアカウントの何分前の札は幅360の200パーセントでも切れない`() {
        val (res, right) = showInCard {
            AccountHeader(
                "a@example.com", AccountSetting(), appDefaultMinutes = 10, calendarCount = 1, ringingCount = 1,
                expanded = true, onToggleExpanded = {}, onChange = {},
            )
        }
        assertAllShown(listOf(res.getString(R.string.settings_default_minutes_label, leadLabel(res, 10))), right)
    }
}
