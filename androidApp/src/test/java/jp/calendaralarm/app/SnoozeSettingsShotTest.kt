package jp.calendaralarm.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import jp.calendaralarm.app.data.db.CalendarPrefEntity
import jp.calendaralarm.app.shared.logic.SnoozePresetChoices
import jp.calendaralarm.app.shared.model.CalendarSource
import jp.calendaralarm.app.ui.CalendarRow
import jp.calendaralarm.app.ui.DefaultSnoozeBlock
import jp.calendaralarm.app.ui.SnoozePresetBlock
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

/** スヌーズの2つの設定 (#217) とカレンダーの行の3択 (#224) の証跡。BOARD_SHOT_DIR がある時だけ PNG を書き出す */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h900dp-xhdpi")
class SnoozeSettingsShotTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private val calendar = CalendarSource(id = "1", name = "Work", accountName = "a@example.com", color = 0xFF3366CC.toInt())

    private fun shot(
        name: String,
        dark: Boolean,
        presets: List<Int>,
        largeButtons: Boolean = false,
        calendarRow: Boolean = false,
        pref: CalendarPrefEntity? = null,
        open: Boolean = true,
        expected: String? = null,
    ) {
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        activity.setContent {
            CalendarAlarmTheme(darkTheme = dark) {
                // NOTE: 設定のカードと同じ地の色にして、文字の色もそれに合わせる
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(Modifier.padding(horizontal = 30.dp)) {
                        if (calendarRow) {
                            CalendarRow(calendar, pref = pref, defaultMinutes = 10, onChange = { _, _, _, _, _ -> })
                        } else {
                            DefaultSnoozeBlock(10) {}
                            SnoozePresetBlock(presets, largeButtons) {}
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        if (calendarRow && open) {
            compose.onNodeWithText("Work").performClick()
            compose.waitForIdle()
        }
        // WHY: 画像を書くだけだと言葉が変わっても緑になる
        expected?.let { compose.onNodeWithText(it, substring = true).assertIsDisplayed() }
        BoardShot.save(activity, "$name-${if (dark) "dark" else "light"}")
        // WHY: 次の1枚で根が2つにならないよう、描き終えた Activity は壊す
        controller.pause().stop().destroy()
    }

    private fun shotAll(tag: String, allDayOffText: String) {
        for (dark in listOf(true, false)) {
            shot("snooze-$tag-six", dark, SnoozePresetChoices.defaults)
            shot("snooze-$tag-nine", dark, SnoozePresetChoices.all)
            shot("snooze-$tag-none-large", dark, emptyList(), largeButtons = true)
            shot("calendar-row-$tag", dark, emptyList(), calendarRow = true)
            // WHY: 終日を鳴らさない言葉は開いた行の札のほかに畳んだ行の2行目にも出る
            val allDayOff = CalendarPrefEntity(calendarId = "1", enabled = true, minutesBefore = null, allDayMinutes = -1)
            shot("calendar-row-folded-$tag", dark, emptyList(), calendarRow = true, pref = allDayOff, open = false, expected = allDayOffText)
        }
    }

    @Test
    fun `日本語`() = shotAll("ja", "終日は鳴らさない")

    @Test
    @Config(qualifiers = "en-w360dp-h900dp-xhdpi")
    fun `英語`() = shotAll("en", "All day: Don't ring")

    @Test
    @Config(qualifiers = "ja-w360dp-h1600dp-xhdpi", fontScale = 2f)
    fun `日本語の200パーセント`() = shotAll("ja-large-text", "終日は鳴らさない")

    @Test
    @Config(qualifiers = "en-w360dp-h1600dp-xhdpi", fontScale = 2f)
    fun `英語の200パーセント`() = shotAll("en-large-text", "All day: Don't ring")
}
