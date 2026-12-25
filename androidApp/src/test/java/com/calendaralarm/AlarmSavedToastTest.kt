package com.calendaralarm

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.data.AlarmRepository
import com.calendaralarm.data.calendar.CalendarContractReader
import com.calendaralarm.data.db.AppDatabase
import com.calendaralarm.engine.AlarmScheduler
import com.calendaralarm.shared.model.AlarmInstance
import com.calendaralarm.shared.model.StandaloneAlarm
import com.calendaralarm.ui.AlarmEditScreen
import com.calendaralarm.ui.theme.CalendarAlarmTheme
import java.time.LocalDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.plus
import kotlinx.datetime.toKotlinLocalDate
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
    private fun savedToasts(
        alarm: StandaloneAlarm,
        repository: AlarmRepository = app.container.repository,
    ): List<String> {
        ShadowToast.reset()
        val id = runBlocking { repository.upsertStandaloneAlarm(alarm.copy(label = "試験")) }
        val toastsAtDone = mutableListOf<String>()
        var done = 0
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                CalendarAlarmTheme(darkTheme = false) {
                    AlarmEditScreen(repository, app.container.settings, id, onDone = {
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
        } finally {
            // WHY: 画面が記録を読んでいる途中で DB を閉じると、その読み取りが落ちる。確かめが落ちた時も先に片付ける
            controller.pause().stop().destroy()
        }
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

    // WHY: 1回のみは、次の日が例外日だとその先の回を作らない。日をまたいでも当たるよう今日と明日を外す
    @Test
    fun 鳴る日が例外日だけの時は鳴る日がないと知らせる() {
        val today = LocalDateTime.now().toLocalDate().toKotlinLocalDate()
        assertEquals(
            listOf("保存しました。この先に鳴る日がありません"),
            savedToasts(
                StandaloneAlarm(hour = passed.hour, minute = passed.minute, exceptions = setOf(today, today.plus(1, DateTimeUnit.DAY))),
            ),
        )
    }

    /** 保存は済んでいて鳴る回もあるので、「鳴る日がない」とは言わない */
    @Test
    fun 予約を断られた時はまだ予約できていないと知らせる() {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val denied = AlarmRepository(
            db = db,
            scheduler = object : AlarmScheduler(app) {
                override fun schedule(instance: AlarmInstance) = false
            },
            calendarReader = CalendarContractReader(app),
            settings = app.container.settings,
            hasCalendarPermission = { false },
            appScope = scope,
        )
        try {
            assertEquals(
                listOf("保存しました。まだ予約できていません"),
                savedToasts(StandaloneAlarm(hour = passed.hour, minute = passed.minute), denied),
            )
        } finally {
            runBlocking { scope.coroutineContext.job.cancelAndJoin() }
            db.close()
        }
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
