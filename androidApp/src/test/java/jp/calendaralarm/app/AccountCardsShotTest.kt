package jp.calendaralarm.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import jp.calendaralarm.app.data.db.CalendarPrefEntity
import jp.calendaralarm.app.shared.logic.AccountRules
import jp.calendaralarm.app.shared.model.AccountSetting
import jp.calendaralarm.app.shared.model.CalendarSource
import jp.calendaralarm.app.ui.AccountCalendarCards
import jp.calendaralarm.app.ui.GoogleLinkRow
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** アカウントごとのカード (#205 #206) の証跡。BOARD_SHOT_DIR がある時だけ PNG を書き出す */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h1000dp-xhdpi")
class AccountCardsShotTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private val work = "work@example.com"
    private val me = "me@example.com"

    private fun shot(name: String, dark: Boolean, workSetting: AccountSetting, english: Boolean, foldMe: Boolean = false, linkBroken: Boolean = false) {
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        val calendars = listOf(
            CalendarSource("1", if (english) "Work" else "仕事", work, 0xFF8AB4F8.toInt(), isPrimary = true),
            CalendarSource("2", if (english) "Team" else "チーム共有", work, 0xFF86D2C7.toInt()),
            CalendarSource("3", if (english) "Private" else "プライベート", me, 0xFFF4A3B5.toInt(), isPrimary = true),
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent {
            CalendarAlarmTheme(darkTheme = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        AccountCalendarCards(
                            groups = AccountRules.groupByAccount(calendars),
                            accountSettings = mapOf(work to workSetting),
                            calPrefs = mapOf("2" to CalendarPrefEntity("2", enabled = false, minutesBefore = null)),
                            appDefaultMinutes = 10,
                            onAccountChange = { _, _ -> },
                            onCalendarChange = { _, _, _, _, _, _ -> },
                            googleLinkBroken = if (linkBroken) setOf(work) else emptySet(),
                        )
                        if (linkBroken) GoogleLinkRow(work, broken = true, onRelink = {}, onUnlink = {})
                    }
                }
            }
        }
        compose.waitForIdle()
        if (foldMe) {
            compose.onNodeWithText(me).performClick()
            compose.waitForIdle()
        }
        compose.onAllNodesWithText(work).onFirst().assertIsDisplayed()
        BoardShot.save(controller.get(), "$name-${if (dark) "dark" else "light"}")
        // WHY: 次の1枚で根が2つにならないよう、描き終えた Activity は壊す
        controller.pause().stop().destroy()
    }

    private fun shotAll(tag: String, english: Boolean) {
        for (dark in listOf(true, false)) {
            shot("accounts-$tag", dark, AccountSetting(), english)
            shot("accounts-stopped-folded-$tag", dark, AccountSetting(ring = false), english, foldMe = true)
            shot("accounts-link-broken-$tag", dark, AccountSetting(), english, foldMe = true, linkBroken = true)
            shot("accounts-unused-$tag", dark, AccountSetting(use = false), english)
        }
    }

    @Test
    fun `日本語`() = shotAll("ja", english = false)

    @Test
    @Config(qualifiers = "en-w360dp-h1000dp-xhdpi")
    fun `英語`() = shotAll("en", english = true)

    @Test
    @Config(qualifiers = "en-w360dp-h2200dp-xhdpi", fontScale = 2f)
    fun `英語の200パーセント`() = shotAll("en-large-text", english = true)
}
