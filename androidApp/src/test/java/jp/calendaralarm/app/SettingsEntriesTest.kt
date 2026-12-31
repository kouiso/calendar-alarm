package jp.calendaralarm.app

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.shared.model.EventAction
import jp.calendaralarm.app.ui.SETTINGS_ENTRIES_TAG
import jp.calendaralarm.app.ui.SettingsEntriesCard
import jp.calendaralarm.app.ui.SettingsScreen
import jp.calendaralarm.app.ui.SettingsSection
import jp.calendaralarm.app.ui.SettingsSectionScreen
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
import jp.calendaralarm.app.ui.theme.NIGHT_TOP_BAR_BACK_TAG
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 設定のトップの入口と、押した先の画面 (板 ⑤ の列1, #211) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h4000dp-mdpi")
class SettingsEntriesTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private val container get() = ApplicationProvider.getApplicationContext<CalendarAlarmApp>().container
    private val entries = listOf("鳴らす時刻", "鳴らし方", "鳴らす予定", "カレンダー", "スヌーズ", "音", "見た目", "通知アラーム")

    private fun show(dark: Boolean = true, shot: String? = null, ready: () -> Boolean, content: @Composable () -> Unit, check: () -> Unit = {}) {
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent {
            CalendarAlarmTheme(darkTheme = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, content = content)
            }
        }
        compose.waitUntil(timeoutMillis = 5_000, condition = ready)
        compose.waitForIdle()
        check()
        shot?.let { BoardShot.save(controller.get(), "$it-${if (dark) "dark" else "light"}") }
        // WHY: 次の画面で根が2つにならないよう、見終えた Activity は壊す
        controller.pause().stop().destroy()
    }

    private fun count(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().size
    private fun entry(title: String) =
        compose.onNode(hasClickAction() and hasText(title) and hasAnyAncestor(hasTestTag(SETTINGS_ENTRIES_TAG)))

    private fun showTop(onOpen: (SettingsSection) -> Unit = {}, onTrouble: () -> Unit = {}, check: () -> Unit) = show(
        ready = { compose.onAllNodesWithText("鳴る時刻").fetchSemanticsNodes().isNotEmpty() },
        content = { SettingsScreen(container.repository, container.settings, onOpenTroubleshooting = onTrouble, onOpenSection = onOpen) },
        check = check,
    )

    private fun showSection(section: SettingsSection, sign: String, onBack: () -> Unit = {}, onOpenSection: (SettingsSection) -> Unit = {}, check: () -> Unit) = show(
        ready = { count(sign) > 0 },
        content = { SettingsSectionScreen(section, container.repository, container.settings, onBack, onOpenSection) },
        check = check,
    )

    @Test
    fun `トップには鳴る時刻と鳴動の状態と入口が板の順に並ぶ`() = showTop {
        val tops = listOf("鳴る時刻", "鳴動の状態").map { compose.onAllNodesWithText(it).fetchSemanticsNodes().first().boundsInRoot.top } +
            entries.map { entry(it).fetchSemanticsNode().boundsInRoot.top }
        assertEquals("上からの並び", tops.sorted(), tops)
        entries.forEach { assertTrue("$it が低い", entry(it).fetchSemanticsNode().boundsInRoot.height >= 56f) }
    }

    @Test
    fun `トップに下位画面の行は出ない`() = showTop {
        assertEquals(
            emptyList<String>(),
            listOf("背景画像", "鳴動持続時間", "バイブレーション", "いつものスヌーズ", "鳴らす予定の種類", "このアプリで足す時刻").filter { count(it) > 0 },
        )
    }

    @Test
    fun `入口とトラブルシューティングを押すと行き先が渡る`() {
        val opened = mutableListOf<SettingsSection>()
        var trouble = 0
        showTop(onOpen = { opened += it }, onTrouble = { trouble++ }) {
            entries.forEach { entry(it).performClick() }
            compose.onNode(hasClickAction() and hasText("トラブルシューティング")).performClick()
        }
        assertEquals(SettingsSection.entries.toList(), opened)
        assertEquals(1, trouble)
    }

    @Test
    fun `プライバシーポリシーを押すと公開のページをブラウザで開く`() = showTop {
        compose.onNode(hasClickAction() and hasText("プライバシーポリシー")).performClick()
        val opened = shadowOf(ApplicationProvider.getApplicationContext<CalendarAlarmApp>()).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, opened?.action)
        assertEquals("https://calendar-alarm.ritmo.co.jp/privacy/", opened?.dataString)
    }

    private fun assertSummaries(accountCount: Int, vararg values: String) = show(
        ready = { count("スヌーズ") > 0 },
        content = {
            val prefs = androidx.compose.runtime.remember { runBlocking { container.settings.flow.first() } }
            SettingsEntriesCard(prefs, accountCount) {}
        },
        check = {
            entries.zip(values.toList()).forEach { (title, value) ->
                compose.onNode(hasClickAction() and hasText(title) and hasText(value)).assertExists("$title に $value が出ない")
            }
        },
    )

    @Test
    fun `入口の右に今の値が出る`() {
        runBlocking {
            container.settings.setDefaultMinutesBefore(10)
            container.settings.setDefaultStartAction(EventAction.NOTIFY)
            container.settings.setDefaultSnoozeMinutes(15)
            container.settings.setThemeId("forest")
        }
        assertSummaries(2, "10分前", "通知のみ", "招待は出席だけ", "2アカウント", "15分", "標準の音", "森", "オフ")
        runBlocking { container.settings.setFollowCalendarReminders(true) }
        assertSummaries(0, "カレンダーの通知どおり", "通知のみ", "招待は出席だけ", "—", "15分", "標準の音", "森", "オフ")
    }

    @Test
    fun `押した先に題と元の行が全部ある`() {
        val rows = mapOf(
            SettingsSection.RING_TIMES to listOf("カレンダーの通知に従う", "このアプリで足す時刻", "鳴る時刻"),
            SettingsSection.RING_ACTIONS to listOf("予定の開始", "「○分前」の通知", "止めた後に予定を確認する"),
            SettingsSection.RING_TARGETS to listOf("どの返事の招待を鳴らすか", "鳴らす予定の種類", "連携"),
            SettingsSection.CALENDARS to listOf("端末にアカウントを追加", "今すぐ取り込み直す", "取り込みについて"),
            SettingsSection.SNOOZE to listOf("いつものスヌーズ", "鳴動画面で選べるスヌーズ", "放置したら自動でスヌーズ"),
            SettingsSection.SOUND to listOf("アラーム音: 標準", "音量を徐々に上げる", "バイブレーション", "鳴動持続時間", "すべてのアラームをミュート"),
            SettingsSection.APPEARANCE to listOf("鳴動画面を大きいボタンにする", "テーマ", "背景画像", "週の始まり"),
            SettingsSection.NOTIFICATION_ALARM to listOf("通知アラーム (要権限)"),
        )
        assertEquals(SettingsSection.entries.toSet(), rows.keys)
        SettingsSection.entries.zip(entries).forEach { (section, title) ->
            val expected = rows.getValue(section)
            showSection(section, expected.last()) {
                assertEquals("$title に無い行", emptyList<String>(), (expected + title).filter { count(it) == 0 })
            }
        }
    }

    @Test
    fun `鳴らし方の2つの3択に見出しと結果の説明が付く`() = showSection(SettingsSection.RING_ACTIONS, "止めた後に予定を確認する") {
        val expected = listOf(
            "予定の開始", "「○分前」の通知",
            "全画面で鳴らす", "通知だけ出す（全画面にはしない）", "何もしない",
            "カレンダーごとに変える", "予定ごとに変える",
        )
        assertEquals("出ていない言葉", emptyList<String>(), expected.filter { count(it) != 1 })
    }

    @Test
    fun `鳴らし方の3択は、押した側だけが変わる`() {
        showSection(SettingsSection.RING_ACTIONS, "止めた後に予定を確認する") {
            compose.onAllNodes(hasClickAction() and hasText("通知のみ"))[0].performClick()
            compose.onAllNodes(hasClickAction() and hasText("鳴らさない"))[1].performClick()
            fun saved() = runBlocking { container.settings.flow.first() }.let { it.defaultStartAction to it.defaultReminderAction }
            compose.waitUntil(timeoutMillis = 5_000) { saved() == EventAction.NOTIFY to EventAction.MUTE }
        }
    }

    private fun actionTops(): List<Float> {
        val tops = mutableListOf<Float>()
        val title = ApplicationProvider.getApplicationContext<CalendarAlarmApp>().getString(R.string.settings_actions_per_event_title)
        showSection(SettingsSection.RING_ACTIONS, title) {
            listOf("Alarm", "Notify only", "Don't ring").mapTo(tops) {
                compose.onAllNodes(hasClickAction() and hasText(it))[0].fetchSemanticsNode().boundsInRoot.top
            }
        }
        return tops
    }

    @Test
    @Config(qualifiers = "en-w360dp-h4000dp-xhdpi")
    fun `鳴らし方の3択は、入る時は横に並ぶ`() = assertEquals(1, actionTops().distinct().size)

    @Test
    @Config(qualifiers = "en-w320dp-h4000dp-xhdpi", fontScale = 2f)
    fun `鳴らし方の3択は、語が折れるほど大きい文字では縦に積む`() = assertEquals(3, actionTops().distinct().size)

    @Test
    fun `カレンダーごとに変えるを押すとカレンダーへ行く`() {
        val opened = mutableListOf<SettingsSection>()
        showSection(SettingsSection.RING_ACTIONS, "カレンダーごとに変える", onOpenSection = { opened += it }) {
            compose.onNodeWithText("カレンダーごとに変える").performClick()
        }
        assertEquals(listOf(SettingsSection.CALENDARS), opened)
    }

    @Test
    fun `戻るの印で戻る`() {
        var back = 0
        showSection(SettingsSection.SNOOZE, "いつものスヌーズ", onBack = { back++ }) {
            compose.onNodeWithTag(NIGHT_TOP_BAR_BACK_TAG).performClick()
        }
        assertEquals(1, back)
    }

    /** 証跡の画像。BOARD_SHOT_DIR がある時だけ書き出す */
    private fun shots(tag: String) {
        // WHY: 保存した設定は同じクラスのほかの試験から残るので、選択の見た目を既定に戻して撮る
        runBlocking {
            container.settings.setDefaultStartAction(EventAction.ALARM)
            container.settings.setDefaultReminderAction(EventAction.ALARM)
        }
        val res = ApplicationProvider.getApplicationContext<CalendarAlarmApp>()
        fun has(id: Int) = count(res.getString(id)) > 0
        // WHY: 題は設定を読む前から出る。中身の行が出るのを待たないと、空の画面が写る
        val signs = mapOf(
            SettingsSection.RING_TIMES to R.string.settings_ring_time_app,
            SettingsSection.RING_ACTIONS to R.string.settings_actions_per_event_title,
            SettingsSection.RING_TARGETS to R.string.settings_invite_filter_title,
            SettingsSection.CALENDARS to R.string.settings_calendar_about,
            SettingsSection.SNOOZE to R.string.settings_snooze_title,
            SettingsSection.SOUND to R.string.settings_ring_vibrate,
            SettingsSection.APPEARANCE to R.string.settings_theme_title,
            SettingsSection.NOTIFICATION_ALARM to R.string.rules_title_needs_permission,
        )
        for (dark in listOf(true, false)) {
            show(dark, "settings-top-$tag", { has(R.string.settings_ring_time_preview) }, {
                SettingsScreen(container.repository, container.settings)
            })
            SettingsSection.entries.forEach { section ->
                show(dark, "settings-${section.key}-$tag", { has(signs.getValue(section)) }, {
                    SettingsSectionScreen(section, container.repository, container.settings, onBack = {})
                })
            }
        }
    }

    @Test
    @Config(qualifiers = "ja-w360dp-h1700dp-xhdpi")
    fun `日本語で描ける`() = shots("ja")

    @Test
    @Config(qualifiers = "en-w360dp-h1700dp-xhdpi")
    fun `英語で描ける`() = shots("en")

    @Test
    @Config(qualifiers = "en-w320dp-h3000dp-xhdpi", fontScale = 2f)
    fun `幅320と文字200パーセントで描ける`() = shots("en-200")
}
