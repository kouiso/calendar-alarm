package jp.calendaralarm.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import java.time.LocalDateTime
import java.time.ZoneId
import jp.calendaralarm.app.shared.model.AlarmInstance
import jp.calendaralarm.app.shared.model.AlarmKind
import jp.calendaralarm.app.shared.model.StandaloneAlarm
import jp.calendaralarm.app.ui.AddAlarmButton
import jp.calendaralarm.app.ui.AlarmEditScreen
import jp.calendaralarm.app.ui.AlarmRow
import jp.calendaralarm.app.ui.NextAlarmStrip
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
import jp.calendaralarm.app.ui.theme.NightPageTitle
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #340: 板 d68/tabs.dc.html の列1 (一覧) と列2 (編集) を見本の値で、ダークとライトで描く (360x740dp)。
 * 時計の形は板と違い (#317 の決定) 縦に長いので、編集は上と下の2枚に分ける。
 * BOARD_SHOT_DIR がある時だけ PNG を書き出す。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-notnight-mdpi")
class AlarmsBoardShotTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private fun inBothThemes(content: @Composable () -> Unit, shoot: (activity: ComponentActivity, theme: String) -> Unit) {
        for (dark in listOf(true, false)) {
            RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
            val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            controller.get().setContent {
                CalendarAlarmTheme(darkTheme = dark) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() }
                }
            }
            compose.settle()
            shoot(controller.get(), if (dark) "dark" else "light")
            controller.pause().stop().destroy()
        }
    }

    private fun at(hour: Int, minute: Int): Long =
        LocalDateTime.of(2026, 10, 28, hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Composable
    private fun Row(alarm: StandaloneAlarm) = AlarmRow(
        alarm = alarm,
        nextInstance = AlarmInstance(
            id = "s${alarm.id}", triggerAtMillis = at(alarm.hour, alarm.minute), title = alarm.label,
            kind = AlarmKind.STANDALONE, standaloneAlarmId = alarm.id,
        ).takeIf { alarm.enabled },
        allMuted = false, nowMillis = System.currentTimeMillis(), onToggle = {}, onDelete = {}, onClick = {},
    )

    @Test
    fun 一覧() = inBothThemes(
        content = {
            Column(Modifier.fillMaxSize()) {
                NightPageTitle(stringResource(R.string.alarms_title)) { AddAlarmButton(onClick = {}) }
                Column(
                    Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    NextAlarmStrip(at(7, 0), "起床")
                    Row(StandaloneAlarm(id = 1, hour = 7, minute = 0, label = "起床", daysOfWeek = WEEKDAYS))
                    Row(garbage)
                    Row(StandaloneAlarm(id = 3, hour = 22, minute = 30, label = "薬", enabled = false))
                }
            }
        },
    ) { activity, theme ->
        compose.onNodeWithText("次のアラーム 10/28(水) 7:00 起床").assertExists()
        BoardShot.save(activity, "alarms-list-$theme")
    }

    @Test
    fun 編集() {
        val app = ApplicationProvider.getApplicationContext<CalendarAlarmApp>()
        runBlocking { app.container.repository.upsertStandaloneAlarm(garbage) }
        inBothThemes(
            content = { AlarmEditScreen(app.container.repository, app.container.settings, garbage.id, onDone = {}) },
        ) { activity, theme ->
            compose.waitUntil(5_000) { compose.onAllNodesWithText("11/3").fetchSemanticsNodes().isNotEmpty() }
            compose.settle()
            BoardShot.save(activity, "alarms-edit-$theme")
            compose.scrollIntoView(hasText("保存"))
            BoardShot.save(activity, "alarms-edit-bottom-$theme")
        }
    }

    private companion object {
        val WEEKDAYS = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
        val garbage = StandaloneAlarm(
            id = 2, hour = 8, minute = 30, label = "ゴミ出し",
            daysOfWeek = setOf(DayOfWeek.TUESDAY, DayOfWeek.FRIDAY), exceptions = setOf(LocalDate(2026, 11, 3)),
        )
    }
}
