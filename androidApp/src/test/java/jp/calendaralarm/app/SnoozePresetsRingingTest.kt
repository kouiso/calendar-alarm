package jp.calendaralarm.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.data.db.ScheduledInstanceEntity
import jp.calendaralarm.app.engine.AlarmService
import jp.calendaralarm.app.engine.RingingActivity
import jp.calendaralarm.app.engine.SNOOZE_CHOOSE_TAG
import jp.calendaralarm.app.shared.logic.SnoozePresetChoices
import jp.calendaralarm.app.shared.model.AlarmInstance
import jp.calendaralarm.app.shared.model.AlarmKind
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 設定で選んだ分数が鳴動画面に出る・出ない (#217) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja-w360dp-h900dp-mdpi")
class SnoozePresetsRingingTest {

    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private val app = ApplicationProvider.getApplicationContext<CalendarAlarmApp>()
    private var scenario: ActivityScenario<RingingActivity>? = null

    private fun launch(presets: List<Int>) {
        AlarmService.ringingInstanceId.value = null
        runBlocking {
            app.container.settings.setSnoozePresets(presets)
            app.container.db.scheduledInstances().upsert(
                listOf(ScheduledInstanceEntity.of(AlarmInstance(ID, System.currentTimeMillis(), TITLE, AlarmKind.TIMER))),
            )
        }
        scenario = ActivityScenario.launch(RingingActivity.intent(app, ID))
        compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodesWithText(TITLE).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    @After
    fun tearDown() {
        scenario?.close()
        AlarmService.ringingInstanceId.value = null
        runBlocking { app.container.settings.setSnoozePresets(SnoozePresetChoices.defaults) }
    }

    @Test
    fun `選択肢が空なら鳴動画面にスヌーズ時間を選ぶが出ない`() {
        // WHY: 設定は遅れて届く。届く前だけを見て通らないよう、一度出してから全部外す
        launch(SnoozePresetChoices.defaults)
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag(SNOOZE_CHOOSE_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        runBlocking { app.container.settings.setSnoozePresets(emptyList()) }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag(SNOOZE_CHOOSE_TAG).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun `9つ保存している人の鳴動画面には小さい方から6つ出る`() {
        launch(SnoozePresetChoices.all)
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag(SNOOZE_CHOOSE_TAG).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag(SNOOZE_CHOOSE_TAG).performClick()
        compose.waitForIdle()
        val shown = SnoozePresetChoices.all.filter {
            compose.onAllNodesWithText(app.getString(R.string.ring_snooze_chip, it)).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(listOf(1, 5, 10, 15, 20, 30), shown)
    }

    private companion object {
        const val ID = "tm:snooze-presets"
        const val TITLE = "SnoozePresetsTitle"
    }
}
