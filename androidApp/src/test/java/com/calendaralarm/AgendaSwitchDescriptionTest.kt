package com.calendaralarm

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.calendaralarm.data.AlarmRepository
import com.calendaralarm.shared.model.DailyForecast
import com.calendaralarm.shared.model.EventAction
import com.calendaralarm.ui.AgendaList
import com.calendaralarm.ui.EventWeatherCard
import com.calendaralarm.ui.theme.CalendarAlarmTheme
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 行のスイッチの読み上げが理由ごとに正しい文になり、天気カードに予報の場所と時刻が入る (#290) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-notnight-mdpi")
class AgendaSwitchDescriptionTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private fun show(content: @Composable () -> Unit) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { CalendarAlarmTheme(darkTheme = false) { content() } }
        compose.waitForIdle()
    }

    private val rings = AgendaBoardItems.gym
    private val silent = rings.copy(startAction = EventAction.MUTE, reminderAction = EventAction.MUTE)

    /** 5通りを1件ずつ別の予定にして並べ、画面の順に読み上げを返す */
    private fun descriptions(): List<String> {
        val items = listOf(
            silent.copy(calendarOff = true),
            silent.copy(accountOff = true),
            silent.copy(allDayOff = true),
            rings.copy(muteAll = true),
            rings,
        ).mapIndexed { i, item -> item.copy(event = item.event.copy(id = "e$i")) }
        show { AgendaList(items = items, onSelect = {}, onToggle = { _: AlarmRepository.AgendaItem, _: Boolean -> }) }
        return compose.onAllNodes(isToggleable()).fetchSemanticsNodes()
            .map { it.config[SemanticsProperties.ContentDescription].single() }
    }

    @Test
    fun スイッチの読み上げは理由ごとに違う() = assertEquals(
        listOf(
            "カレンダーが鳴らさない設定です。設定のカレンダー欄で変えられます",
            "このアカウントは鳴らさない設定です。設定のカレンダー欄のアカウントで変えられます",
            "このカレンダーは終日の予定を鳴らさない設定です。設定のカレンダー欄で変えられます",
            "アラームをすべてミュート中です。設定で解除できます",
            "ジムで鳴らす",
        ),
        descriptions(),
    )

    @Test
    @Config(qualifiers = "en-w360dp-h740dp-notnight-mdpi")
    fun スイッチの読み上げは英語でも理由ごとに違う() = assertEquals(
        listOf(
            "This calendar is set not to ring. Change it under Calendars in Settings",
            "This account is set not to ring. Change it under its account in Settings > Calendars",
            "This calendar doesn't ring for all-day events. Change it under Calendars in Settings",
            "All alarms are muted. You can turn this off in Settings",
            "Ring for ジム",
        ),
        descriptions(),
    )

    private fun showWeather() = show {
        EventWeatherCard(DailyForecast(AgendaBoardItems.DAY, 3, 20.0, 12.0, 40), "東京", AgendaBoardItems.at(8, 5))
    }

    @Test
    fun 天気カードに場所と予報の時刻が入る() {
        showWeather()
        compose.onNodeWithText("東京・08:05 の予報").assertExists()
    }

    @Test
    @Config(qualifiers = "en-w360dp-h740dp-notnight-mdpi")
    fun 英語の天気カードに場所と予報の時刻が入る() {
        showWeather()
        compose.onNodeWithText("東京 · forecast at 8:05 AM").assertExists()
    }
}
