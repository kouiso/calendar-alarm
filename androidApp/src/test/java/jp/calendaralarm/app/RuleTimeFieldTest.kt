package jp.calendaralarm.app

import android.app.Application
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.data.SettingsRepository
import jp.calendaralarm.app.data.settingsDataStore
import jp.calendaralarm.app.shared.model.NotificationRuleSpec
import jp.calendaralarm.app.ui.DateTimeText
import jp.calendaralarm.app.ui.NotificationRulesCard
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 通知アラームのルールの時間帯を、端末の12/24時間の設定に従う時計で選ぶ (#293) */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// WHY: 地域の無い en だと、時計の部品の AM/PM が疑似言語 (en-XC) の文言になる
@Config(sdk = [34], qualifiers = "en-rUS-w360dp-h800dp-xxhdpi")
class RuleTimeFieldTest {
    private val scheduler = TestCoroutineScheduler()

    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher(scheduler))

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val settings = SettingsRepository(app)

    @Before
    @After
    fun clear() {
        runBlocking { app.settingsDataStore.edit { it.clear() } }
    }

    private fun pump() {
        repeat(3) {
            Snapshot.sendApplyNotifications()
            scheduler.advanceUntilIdle()
            shadowOf(Looper.getMainLooper()).idle()
            compose.mainClock.advanceTimeByFrame()
        }
        scheduler.advanceUntilIdle()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun openRule(hours: String) {
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, hours)
        // WHY: 前に走った試験が見た 12/24 時間が残っていると、開いたまま設定を変えても変化にならず描き直されない
        DateTimeText.refresh(app)
        runBlocking {
            settings.setNotificationRules(listOf(NotificationRuleSpec(name = "Work", startMinuteOfDay = 540, endMinuteOfDay = 1080)))
        }
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            MaterialTheme {
                val prefs by settings.flow.collectAsState(initial = null)
                prefs?.let { NotificationRulesCard(settings, it) }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Work").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Work").performClick()
        pump()
    }

    private fun description(n: SemanticsNode) =
        n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString()

    private fun click(name: String) {
        clickDialogNode(name) {
            (nodeText(it) == name || description(it) == name) && it.config.contains(SemanticsActions.OnClick)
        }
        pump()
    }

    private fun hasField(name: String) = dialogNodes().any { description(it) == name }

    private fun savedRule(ready: (NotificationRuleSpec) -> Boolean): NotificationRuleSpec {
        val deadline = System.currentTimeMillis() + 5_000
        while (true) {
            pump()
            val rule = runBlocking { settings.flow.first().notificationRules.single() }
            if (ready(rule) || System.currentTimeMillis() > deadline) return rule
            Thread.sleep(50)
        }
    }

    @Test
    fun twelveHourShowsAmPm() {
        openRule("12")
        assertTrue(hasField("End 6:00 PM"))
        click("Start 9:00 AM")
        assertTrue("時計に AM が無い", dialogNodes().any { nodeText(it) == "AM" })

        click("PM")
        click("OK")
        assertTrue(hasField("Start 9:00 PM"))
        click("Save")
        val saved = savedRule { it.startMinuteOfDay != 540 }
        assertEquals(21 * 60, saved.startMinuteOfDay)
        assertEquals(1080, saved.endMinuteOfDay)
    }

    @Test
    fun pickedWithoutChangeKeepsTheMinutes() {
        openRule("12")
        click("Start 9:00 AM")
        click("OK")
        click("End 6:00 PM")
        click("All day")
        assertTrue("空の欄は終日と読み上げる", hasField("End All day"))
        assertTrue("終日の文字は見せない", dialogNodes().none { nodeText(it) == "All day" })
        click("Save")
        val saved = savedRule { it.endMinuteOfDay == null }
        assertEquals(540, saved.startMinuteOfDay)
        assertEquals(null, saved.endMinuteOfDay)
    }

    @Test
    fun twentyFourHourHidesAmPm() {
        openRule("24")
        click("Start 09:00")
        assertTrue("時計に AM が出た", dialogNodes().none { nodeText(it) == "AM" })
        click("Cancel")
        assertTrue(hasField("Start 09:00"))
    }

    /** 時計を開いたまま端末の設定を変えて戻ると、時計の形だけが変わり、選んだ時刻は残る */
    @Test
    fun settingChangeSwitchesTheOpenClockAndKeepsTheTime() {
        openRule("12")
        click("Start 9:00 AM")
        click("PM")
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, "24")
        DateTimeText.refresh(app)
        pump()
        assertTrue("AM が残る", dialogNodes().none { nodeText(it) == "AM" })
        assertTrue("21時のまま", dialogNodes().any { nodeText(it) == "21" })
        click("OK")
        assertTrue(hasField("Start 21:00"))
    }
}
