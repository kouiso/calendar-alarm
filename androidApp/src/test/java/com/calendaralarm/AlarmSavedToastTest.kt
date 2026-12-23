package com.calendaralarm

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.shared.model.StandaloneAlarm
import com.calendaralarm.ui.AlarmEditScreen
import com.calendaralarm.ui.theme.CalendarAlarmTheme
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast

/** 編集の画面で保存すると、閉じる前に次に鳴る日時を1回だけ知らせる (#280) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-notnight-mdpi")
class AlarmSavedToastTest {
    // WHY: 既定のままだと保存の続きが IO のスレッドで動き、Toast を出せない。実機では画面のスレッドで動く
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private val app get() = ApplicationProvider.getApplicationContext<CalendarAlarmApp>()

    @After
    fun unmute() = runBlocking { app.container.settings.setMuteAll(false) }

    /** [alarm] を開いて保存し、画面が閉じる時までに出た知らせを返す */
    private fun savedToasts(alarm: StandaloneAlarm): List<String> {
        ShadowToast.reset()
        val id = runBlocking { app.container.repository.upsertStandaloneAlarm(alarm.copy(label = "試験")) }
        val toastsAtDone = mutableListOf<String>()
        var done = 0
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            CalendarAlarmTheme(darkTheme = false) {
                AlarmEditScreen(app.container.repository, app.container.settings, id, onDone = {
                    if (ShadowToast.shownToastCount() > 0) toastsAtDone += ShadowToast.getTextOfLatestToast()
                    done++
                })
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("試験").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("保存").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { done > 0 }
        assertEquals(1, done)
        assertEquals("知らせは1回", 1, ShadowToast.shownToastCount())
        return toastsAtDone
    }

    // WHY: 60分以内の過去は猶予で今すぐ鳴る回になるので、猶予より前の時刻を使う
    private val passed = LocalDateTime.now().minusHours(2)

    @Test
    fun 過ぎた時刻の1回のみは次の日時を知らせてから閉じる() {
        val next = passed.plusDays(1)
        fun expected(): List<String> {
            val day = if (next.toLocalDate() == LocalDateTime.now().toLocalDate()) "今日" else "明日"
            return listOf("$day %d:%02d に鳴ります".format(next.hour, next.minute))
        }
        // WHY: 保存の途中で日をまたぐと文が変わるので、前と後のどちらかに合えばよい
        val before = expected()
        val actual = savedToasts(StandaloneAlarm(hour = passed.hour, minute = passed.minute))
        assertTrue("$actual", actual == before || actual == expected())
    }

    @Test
    fun スイッチが切れている時はオフと知らせる() {
        assertEquals(
            listOf("保存しました。このアラームはオフです"),
            savedToasts(StandaloneAlarm(hour = passed.hour, minute = passed.minute, enabled = false)),
        )
    }

    @Test
    fun 全ミュート中は鳴らないと知らせる() {
        runBlocking { app.container.settings.setMuteAll(true) }
        assertEquals(
            listOf("保存しました。すべてのアラームをミュート中なので鳴りません"),
            savedToasts(StandaloneAlarm(hour = passed.hour, minute = passed.minute)),
        )
    }
}
