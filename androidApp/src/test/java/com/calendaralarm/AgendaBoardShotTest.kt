package com.calendaralarm

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.unit.dp
import com.calendaralarm.data.AlarmRepository
import com.calendaralarm.shared.logic.RingStatus
import com.calendaralarm.shared.model.DailyForecast
import com.calendaralarm.shared.model.EventAction
import com.calendaralarm.ui.AgendaEmptyState
import com.calendaralarm.ui.AgendaList
import com.calendaralarm.ui.DayTimelineView
import com.calendaralarm.ui.EventDetailSheet
import com.calendaralarm.ui.MonthView
import com.calendaralarm.ui.NextAlarmBanner
import com.calendaralarm.ui.NightSegment
import com.calendaralarm.ui.ThreeDayView
import com.calendaralarm.ui.theme.CalendarAlarmTheme
import com.calendaralarm.ui.theme.NightBanner
import com.calendaralarm.ui.theme.NightIconButton
import com.calendaralarm.ui.theme.NightPageTitle
import com.calendaralarm.ui.theme.NightSheetHandle
import com.calendaralarm.ui.theme.StatusColors
import kotlinx.coroutines.test.StandardTestDispatcher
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
 * #338: 予定の画面の板 11 列 (home 1〜4・views 1〜3・p151 列2・3・p142 列1・p153 列3) を見本の値で、
 * ダークとライトで描く (360x740dp)。BOARD_SHOT_DIR がある時だけ PNG を書き出す。
 * 本当の画面は端末のカレンダーを読み、下から出る面は別の窓に描かれるので、部品を画面と同じ順と余白で積む。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-notnight-mdpi")
class AgendaBoardShotTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private fun shoot(dark: Boolean, name: String, expect: String, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent {
            CalendarAlarmTheme(darkTheme = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() }
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(expect, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        BoardShot.save(controller.get(), "$name-${if (dark) "dark" else "light"}")
        controller.pause().stop().destroy()
    }

    @Composable
    private fun Frame(
        view: Int? = 0,
        next: String? = "定例ミーティング",
        status: String = "鳴る準備ができています",
        showEvent: Boolean = true,
        kind: RingStatus.Kind = RingStatus.Kind.READY,
        banners: List<Pair<String, String>> = emptyList(),
        content: @Composable ColumnScope.() -> Unit,
    ) {
        Column(Modifier.fillMaxSize()) {
            NightPageTitle("10月29日 (火)")
            Column(
                Modifier.weight(1f).padding(start = 16.dp, end = 16.dp, top = 6.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                NextAlarmBanner(next, next?.let { AgendaBoardItems.at(8, 50) }, status, showEvent, kind)
                banners.forEach { (message, action) ->
                    NightBanner(
                        message,
                        containerColor = StatusColors.warnBackground,
                        contentColor = StatusColors.warn,
                        modifier = Modifier.fillMaxWidth(),
                        action = action,
                        onAction = {},
                    )
                }
                if (view != null) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        NightSegment(listOf("一覧", "3日", "月", "時間軸"), view, {}, Modifier.weight(1f))
                        NightIconButton(Icons.Default.Search, "予定を検索", {})
                        NightIconButton(Icons.Default.Refresh, "予定を取り込み直す", {})
                    }
                }
                content()
            }
        }
    }

    @Composable
    private fun Items(items: List<AlarmRepository.AgendaItem> = AgendaBoardItems.all, weeks: Boolean = false) =
        AgendaList(items = items, onSelect = {}, onToggle = { _, _ -> }, showWeekNumbers = weeks)

    @Composable
    private fun Sheet(item: AlarmRepository.AgendaItem) {
        val forecast = DailyForecast(
            date = AgendaBoardItems.DAY, weatherCode = 0, tempMax = 18.0, tempMin = 9.0, precipitationProbability = 20,
        )
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Bottom) {
            Column(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                NightSheetHandle()
                EventDetailSheet(
                    item = item, weatherEnabled = true, onOverride = {}, onClearOverride = {},
                    weatherLoader = { listOf(forecast) },
                )
            }
        }
    }

    private fun columns(dark: Boolean) {
        val permission = "許可が1つ足りません。鳴らない・止められないことがあります" to "直す"
        val missed = "直近24時間に鳴らせなかったアラームが1件あります" to "原因を見る"
        val day = AgendaBoardItems.DAY
        val meeting = "定例ミーティング"

        shoot(dark, "agenda-home-1", "歯医者") { Frame { Items() } }
        shoot(dark, "agenda-home-2", permission.first) {
            Frame(status = "許可が1つ足りません。このままだと鳴らないことがあります", kind = RingStatus.Kind.MISSING_PERMISSION, banners = listOf(permission, missed)) { Items() }
        }
        shoot(dark, "agenda-home-3", "この先2週間の予定はありません") {
            Frame(next = null, status = "予約中のアラームはありません", kind = RingStatus.Kind.NO_ALARM) { AgendaEmptyState(searching = false) }
        }
        shoot(dark, "agenda-home-4", "会議室A・") {
            Sheet(AgendaBoardItems.meeting.let { it.copy(event = it.event.copy(location = "会議室A")) })
        }
        shoot(dark, "agenda-views-1", "30(水)") {
            Frame(view = 1) { ThreeDayView(day, AgendaBoardItems.all, onSelectDay = {}, onSelectEvent = {}) }
        }
        shoot(dark, "agenda-views-2", "10/29(火)") {
            Frame(view = 2) { MonthView(day, AgendaBoardItems.all, day, onSelectDay = {}, onSelectEvent = {}) }
        }
        shoot(dark, "agenda-views-3", "13:00") {
            Frame(view = 3) { DayTimelineView(day, AgendaBoardItems.all, onSelectEvent = {}) }
        }
        val nextWeek = AgendaBoardItems.timed("定例", AgendaBoardItems.at(9, day = LocalDate(2030, 11, 6)), 60)
        shoot(dark, "agenda-p151-2", "第44週") {
            Frame(view = null) { Items(listOf(AgendaBoardItems.meeting, nextWeek), weeks = true) }
        }
        shoot(dark, "agenda-p151-3", meeting) {
            Frame(view = null, showEvent = false) { Items(listOf(AgendaBoardItems.meeting, nextWeek)) }
        }
        shoot(dark, "agenda-p142-1", "歯医者") {
            Sheet(
                AgendaBoardItems.timed(
                    "歯医者", AgendaBoardItems.at(13, 30), 30, calendar = "プライベート", minutesBefore = 30,
                    action = EventAction.NOTIFY, hasOverride = true,
                ),
            )
        }
        shoot(dark, "agenda-p153-3", missed.first) { Frame(banners = listOf(missed)) { Items() } }
    }

    @Test
    fun 板の列をダークで描く() = columns(dark = true)

    @Test
    fun 板の列をライトで描く() = columns(dark = false)
}
