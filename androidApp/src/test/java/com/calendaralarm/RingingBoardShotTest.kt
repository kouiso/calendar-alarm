package com.calendaralarm

import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.data.db.ScheduledInstanceEntity
import com.calendaralarm.engine.AlarmService
import com.calendaralarm.engine.LARGE_STOP_TAG
import com.calendaralarm.engine.RingingActivity
import com.calendaralarm.engine.RingingOverlay
import com.calendaralarm.engine.RingingScreen
import com.calendaralarm.engine.SLIDE_TRACK_TAG
import com.calendaralarm.engine.SNOOZE_CHOOSE_TAG
import com.calendaralarm.shared.model.AlarmInstance
import com.calendaralarm.shared.model.AlarmKind
import com.calendaralarm.shared.model.CurrentWeather
import com.calendaralarm.ui.theme.CalendarAlarmTheme
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Calendar

/**
 * #346: 板 d68/ring.dc.html の列1・列2、p152.dc.html の列1、p154.dc.html の列1・列2 と見比べる画像を描く (360x740dp)。
 * 鳴動画面は常にダークなので、端末がライトの時の画像もダークの色で写る。
 * BOARD_SHOT_DIR がある時だけ PNG を書き出す。
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class RingingBoardShotTest(private val lang: String, private val night: String) {

    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private lateinit var app: CalendarAlarmApp
    private var scenario: ActivityScenario<RingingActivity>? = null

    // 板の「10月27日 (火) 8:50」と同じ字になる先の日時。過ぎた日時だと、起動時の点検が見逃しにして画面を閉じうる
    private val triggerAt = Calendar.getInstance().apply { clear(); set(2037, Calendar.OCTOBER, 27, 8, 50) }.timeInMillis
    private val title get() = if (lang == "ja") "定例ミーティング" else "Weekly sync"

    companion object {
        private const val ID = "tm:board-shot"
        private val PRESETS = listOf(5, 10, 15, 30, 45, 60)

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun params() = listOf("ja", "en").flatMap { l -> listOf("night", "notnight").map { arrayOf<Any>(l, it) } }
    }

    private fun prepare() {
        RuntimeEnvironment.setQualifiers("$lang-w360dp-h740dp-$night-xhdpi")
        app = ApplicationProvider.getApplicationContext()
        AlarmService.ringingInstanceId.value = null
    }

    @After
    fun tearDown() {
        scenario?.close()
        AlarmService.ringingInstanceId.value = null
        runBlocking { app.container.settings.setLargeButtons(false) }
    }

    private fun name(form: String) = "ring-$form-$lang-${if (night == "night") "dark" else "light"}"

    private fun eventStart() = System.currentTimeMillis() + 10 * 60_000L

    private fun launchActivity(large: Boolean) {
        runBlocking {
            app.container.settings.setLargeButtons(large)
            app.container.db.scheduledInstances().upsert(
                listOf(
                    ScheduledInstanceEntity.of(
                        AlarmInstance(ID, triggerAt, title, AlarmKind.EVENT, eventStartMillis = eventStart(), snoozeMinutes = 5),
                    ),
                ),
            )
        }
        scenario = ActivityScenario.launch(RingingActivity.intent(app, ID))
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithTag(if (large) LARGE_STOP_TAG else SNOOZE_CHOOSE_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
    }

    private fun saveActivity(form: String) {
        scenario!!.onActivity { BoardShot.save(it, name(form)) }
    }

    @Test
    fun `鳴動画面の閉じた形と開いた形`() {
        prepare()
        launchActivity(large = false)
        saveActivity("col1")
        compose.onNodeWithTag(SNOOZE_CHOOSE_TAG).performClick()
        compose.waitForIdle()
        saveActivity("col2")
    }

    @Test
    fun `大きいボタン`() {
        prepare()
        launchActivity(large = true)
        saveActivity("large")
    }

    @Test
    fun `天気あり`() {
        prepare()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent {
            CalendarAlarmTheme(themeId = "default", darkTheme = true) {
                RingingScreen(
                    title = title,
                    triggerAtMillis = triggerAt,
                    eventStartMillis = eventStart(),
                    snoozeMinutes = 5,
                    snoozePresets = PRESETS,
                    weather = CurrentWeather(weatherCode = 1, temperature = 18.0, isDay = true),
                    onDismiss = {},
                    onSnooze = {},
                    onSnoozeAt = {},
                )
            }
        }
        compose.waitForIdle()
        BoardShot.save(controller.get(), name("weather"))
        controller.pause().stop().destroy()
    }

    @Test
    fun `重ねて出す停止画面`() {
        prepare()
        for (large in listOf(false, true)) {
            val root = RingingOverlay.buildView(
                app, ID, title, 5, PRESETS,
                largeButtons = large,
                triggerAtMillis = triggerAt,
                eventStartMillis = eventStart(),
            )
            layout(root)
            BoardShot.saveView(root, name(if (large) "overlay-large" else "overlay-col1"))
            if (!large) {
                root.findViewWithTag<View>(SNOOZE_CHOOSE_TAG).performClick()
                layout(root)
                BoardShot.saveView(root, name("overlay-col2"))
            }
        }
    }

    private fun layout(root: View) {
        // 窓に載せない View は端末の左右の向きを受け取れず、「選ぶ」の印の置き場が決まらないので、ここで渡す
        root.layoutDirection = app.resources.configuration.layoutDirection
        val density = app.resources.displayMetrics.density
        val width = (360 * density).toInt()
        val height = (740 * density).toInt()
        root.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, width, height)
    }
}
