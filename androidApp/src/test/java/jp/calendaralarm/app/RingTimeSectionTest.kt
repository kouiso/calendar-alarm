package jp.calendaralarm.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.shared.model.EventAction
import jp.calendaralarm.app.ui.RING_TIME_LINE_TAG
import jp.calendaralarm.app.ui.RingTimePoint
import jp.calendaralarm.app.ui.RingTimeSection
import jp.calendaralarm.app.ui.RingTimeSource.APP
import jp.calendaralarm.app.ui.RingTimeSource.EVENT
import jp.calendaralarm.app.ui.RingTimeSource.GOOGLE
import jp.calendaralarm.app.ui.SettingsSection
import jp.calendaralarm.app.ui.SettingsSectionScreen
import jp.calendaralarm.app.ui.extraRingTimesText
import jp.calendaralarm.app.ui.ringSilenced
import jp.calendaralarm.app.ui.ringTimePoints
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val SILENCED_NOTE = "「鳴らさない」の設定やミュートで鳴らない時刻は、ここに出しません。"

/** 設定の「鳴らす時刻」の3枚のカード (#207) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja-w360dp-h1200dp-mdpi")
class RingTimeSectionTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private var follow by mutableStateOf(true)
    private var minutes by mutableStateOf(10)
    private var extras by mutableStateOf(emptyList<Int>())
    private var calendarOnly by mutableStateOf(false)
    private var startSilenced by mutableStateOf(false)
    private var reminderSilenced by mutableStateOf(false)
    private var addPressed = 0

    private fun show() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            CalendarAlarmTheme {
                RingTimeSection(
                    followCalendar = follow,
                    minutesBefore = minutes,
                    extraOffsets = extras,
                    onFollowCalendarChange = { follow = it },
                    onMinutesBeforeChange = { minutes = it; calendarOnly = false },
                    onRemoveExtra = { extras = extras - it },
                    onAddExtra = { addPressed++ },
                    calendarOnly = calendarOnly,
                    onCalendarOnly = { calendarOnly = true },
                    startSilenced = startSilenced,
                    reminderSilenced = reminderSilenced,
                )
            }
        }
        compose.waitForIdle()
    }

    private fun assertLine(text: String) {
        compose.waitForIdle()
        compose.onNodeWithTag(RING_TIME_LINE_TAG).assertContentDescriptionEquals(text)
    }

    private fun assertShown(vararg texts: String) = texts.forEach { compose.onNodeWithText(it).assertExists(it) }

    @Test
    fun `ringTimePoints は3つの時刻を早い順に返す`() = assertEquals(
        listOf(RingTimePoint(530, listOf(APP)), RingTimePoint(535, listOf(GOOGLE)), RingTimePoint(540, listOf(EVENT))),
        ringTimePoints(minutesBefore = 10, followCalendar = true),
    )

    @Test
    fun `同じ時刻のアプリと Google は1つの点になる`() = assertEquals(
        listOf(RingTimePoint(535, listOf(APP, GOOGLE)), RingTimePoint(540, listOf(EVENT))),
        ringTimePoints(minutesBefore = 5, followCalendar = true),
    )

    @Test
    fun `開始時のアプリは予定の点にまとまる`() = assertEquals(
        listOf(RingTimePoint(535, listOf(GOOGLE)), RingTimePoint(540, listOf(APP, EVENT))),
        ringTimePoints(minutesBefore = 0, followCalendar = true),
    )

    @Test
    fun `カレンダーに従うを切ると Google の点が無い`() = assertEquals(
        listOf(RingTimePoint(530, listOf(APP)), RingTimePoint(540, listOf(EVENT))),
        ringTimePoints(minutesBefore = 10, followCalendar = false),
    )

    @Test
    fun `カレンダーの通知どおりではアプリの点が無い`() = assertEquals(
        listOf(RingTimePoint(535, listOf(GOOGLE)), RingTimePoint(540, listOf(EVENT))),
        ringTimePoints(minutesBefore = null, followCalendar = true),
    )

    @Test
    fun `extraRingTimesText は1日前を前日の時刻で返す`() {
        val app = ApplicationProvider.getApplicationContext<CalendarAlarmApp>()
        assertEquals("前日 9:00", extraRingTimesText(app, listOf(1440)))
        assertEquals("8:40・2日前 9:00", extraRingTimesText(app, listOf(2880, 20)))
        assertNull(extraRingTimesText(app, emptyList()))
    }

    @Test
    fun `24時間より短くても日をまたぐ追加リマインダーは前日と書く`() {
        val app = ApplicationProvider.getApplicationContext<CalendarAlarmApp>()
        assertEquals("0:00・前日 23:00・2日前 23:40", extraRingTimesText(app, listOf(540, 600, 2000)))
    }

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h1200dp-mdpi")
    fun `英語では日を時刻の後に書く`() {
        val app = ApplicationProvider.getApplicationContext<CalendarAlarmApp>()
        assertEquals("9:00 AM the day before · 9:00 AM, 2 days before", extraRingTimesText(app, listOf(1440, 2880)))
    }

    @Test
    fun `スイッチと札が1つのまとまりに並ぶ`() {
        show()
        assertShown(
            "カレンダーの通知に従う", "予定ごとに1つ", "開始時", "5分前", "10分前", "15分前",
            "全部の予定に足す（いくつでも）", "追加", "鳴る時刻", "9:00 の予定なら", "同じ時刻なら1回だけ鳴ります。",
        )
        assertLine("8:50 に鳴る（アプリ）・8:55 に鳴る（Google）・9:00 の予定")
        compose.onNodeWithText(SILENCED_NOTE).assertDoesNotExist()
    }

    @Test
    fun `保存した分が札に無い時は5つ目の札が選択中で出る`() {
        minutes = 30
        show()
        compose.onNodeWithText("30分前").assertIsSelected()
        listOf("開始時", "5分前", "10分前", "15分前").forEach { compose.onNodeWithText(it).assertIsNotSelected() }
        assertLine("8:30 に鳴る（アプリ）・8:55 に鳴る（Google）・9:00 の予定")
    }

    @Test
    fun `札とスイッチを押すと線がその場で変わる`() {
        show()
        compose.onNodeWithText("5分前").performClick()
        assertLine("8:55 に鳴る（アプリ・Google）・9:00 の予定")
        val switch = compose.onNodeWithText("カレンダーの通知に従う")
        switch.assertIsOn().performClick()
        assertLine("8:55 に鳴る（アプリ）・9:00 の予定")
        switch.assertIsOff()
        compose.onNodeWithText("分数を読めない通知は", substring = true).assertDoesNotExist()
        assertEquals(Role.Switch, switch.fetchSemanticsNode().config[SemanticsProperties.Role])
    }

    @Test
    fun `カレンダーの通知どおりを選ぶと何分前の札は選択中でなくなる`() {
        show()
        compose.onNodeWithTag("ring_timing_follow_calendar").performClick()
        assertLine("8:55 に鳴る（Google）・9:00 の予定")
        compose.onNodeWithTag("ring_timing_follow_calendar").assertIsSelected()
        compose.onNodeWithText("10分前").assertIsNotSelected()
        assertShown("分数を読めない通知は、「10分前」として鳴ります。")
    }

    @Test
    fun `追加リマインダーは札に出て、押すと消える`() {
        extras = listOf(1440)
        show()
        assertShown("9:00 の予定なら（前日 9:00 にも鳴る）")
        compose.onNodeWithText("1日前").assertContentDescriptionEquals("削除").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("1日前").assertDoesNotExist()
        assertShown("9:00 の予定なら")
        compose.onNodeWithText("追加").performClick()
        assertEquals(1, addPressed)
        assertEquals("追加は選ぶ札ではない", false, isSelectable().matches(compose.onNodeWithText("追加").fetchSemanticsNode()))
    }

    @Test
    fun `開始時を鳴らさない設定なら、アプリの時刻を線に出さない`() {
        extras = listOf(1440)
        startSilenced = true
        show()
        assertLine("8:55 に鳴る（Google）・9:00 の予定")
        assertShown("9:00 の予定なら（前日 9:00 にも鳴る）", SILENCED_NOTE)
    }

    @Test
    fun `リマインダーを鳴らさない設定なら、Google と追加の時刻を出さない`() {
        extras = listOf(1440)
        reminderSilenced = true
        show()
        assertLine("8:50 に鳴る（アプリ）・9:00 の予定")
        assertShown("9:00 の予定なら", SILENCED_NOTE)
    }

    @Test
    fun `すべてミュートが止めるのはアラームだけ`() {
        assertEquals(listOf(true, false, false), ringSilencedFor(muteAll = false))
        assertEquals(listOf(true, true, false), ringSilencedFor(muteAll = true))
    }

    private fun ringSilencedFor(muteAll: Boolean) =
        listOf(EventAction.MUTE, EventAction.ALARM, EventAction.NOTIFY).map { ringSilenced(it, muteAll) }

    private val settings get() = ApplicationProvider.getApplicationContext<CalendarAlarmApp>().container.settings

    private fun assertSaved(follow: Boolean, import: Boolean, minutes: Int) = runBlocking {
        val now = settings.flow.first()
        assertEquals(
            Triple(follow, import, minutes),
            Triple(now.followCalendarReminders, now.importEventReminders, now.defaultMinutesBefore),
        )
    }

    // NOTE: 後の試験へ保存値を残さないよう、最後に既定へ戻す
    private fun withSettings(body: suspend () -> Unit) = runBlocking {
        try {
            body()
        } finally {
            settings.setDefaultMinutesBefore(0)
            settings.setUseCalendarNotifications(true)
        }
    }

    @Test
    fun `従うを切ると、カレンダーの通知どおりも外れて保存した何分前に戻る`() = withSettings {
        settings.setDefaultMinutesBefore(10)
        settings.setFollowCalendarReminders(true)
        settings.setUseCalendarNotifications(false)
        assertSaved(follow = false, import = false, minutes = 10)
    }

    @Test
    fun `通知どおりから何分前へ戻しても、カレンダーの通知で鳴るまま`() = withSettings {
        settings.setImportEventReminders(false)
        settings.setFollowCalendarReminders(true)
        settings.setDefaultMinutesBefore(5)
        assertSaved(follow = false, import = true, minutes = 5)
    }

    @Test
    @Config(qualifiers = "ja-w360dp-h9000dp-mdpi")
    fun `設定画面のスイッチと札が保存につながっている`() = withSettings {
        settings.setDefaultMinutesBefore(10)
        settings.setFollowCalendarReminders(true)
        val container = ApplicationProvider.getApplicationContext<CalendarAlarmApp>().container
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { CalendarAlarmTheme { SettingsSectionScreen(SettingsSection.RING_TIMES, container.repository, settings, onBack = {}) } }
        val switch = compose.onNodeWithText("カレンダーの通知に従う")
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("カレンダーの通知に従う").fetchSemanticsNodes().isNotEmpty()
        }
        switch.assertIsOn().performClick()
        waitSaved(follow = false, import = false)
        // 保存が画面に届いてから次を押す
        compose.waitUntil(timeoutMillis = 5_000) { isOff().matches(switch.fetchSemanticsNode()) }
        compose.onNodeWithTag("ring_timing_follow_calendar").performClick()
        waitSaved(follow = true, import = true)
    }

    private fun waitSaved(follow: Boolean, import: Boolean) = compose.waitUntil(timeoutMillis = 5_000) {
        val now = runBlocking { settings.flow.first() }
        now.followCalendarReminders == follow && now.importEventReminders == import
    }

    @Test
    fun `通知どおりを選ぶと取り込みも入り、入れ直しただけでは通知どおりに戻らない`() = withSettings {
        settings.setDefaultMinutesBefore(10)
        settings.setUseCalendarNotifications(false)
        settings.setFollowCalendarReminders(true)
        assertSaved(follow = true, import = true, minutes = 10)
        settings.setUseCalendarNotifications(false)
        settings.setUseCalendarNotifications(true)
        assertSaved(follow = false, import = true, minutes = 10)
    }

    @Test
    fun `追加の時刻を続けて消しても、先に消した物は戻らない`() = withSettings {
        settings.setExtraReminderOffsets(listOf(20, 60, 1440))
        settings.removeExtraReminderOffset(20)
        settings.removeExtraReminderOffset(60)
        assertEquals(listOf(1440), settings.flow.first().extraReminderOffsets)
        settings.setExtraReminderOffsets(emptyList())
    }

    @Test
    fun `従うを切ってある時は、何分前を選んでも切ったまま`() = withSettings {
        settings.setUseCalendarNotifications(false)
        settings.setDefaultMinutesBefore(5)
        assertSaved(follow = false, import = false, minutes = 5)
    }
}
