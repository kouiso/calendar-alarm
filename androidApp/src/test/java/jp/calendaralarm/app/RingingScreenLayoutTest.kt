package jp.calendaralarm.app

import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.engine.SNOOZE_CHOOSE_TAG
import jp.calendaralarm.app.data.db.ScheduledInstanceEntity
import jp.calendaralarm.app.engine.AlarmService
import jp.calendaralarm.app.engine.RingingActivity
import jp.calendaralarm.app.engine.SNOOZE_CHOOSE_OPEN_ICON_TAG
import jp.calendaralarm.app.shared.model.AlarmInstance
import jp.calendaralarm.app.shared.model.AlarmKind
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 鳴動画面のレイアウト回帰テスト。
 * 小さい画面 (320x640dp) で時計リングや長いタイトルが縦を食うと、停止ボタンが
 * 画面外に押し出されて押せなくなる (エミュレータ E2E の locked_screen_on で実測)。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja-w320dp-h640dp-mdpi")
class RingingScreenLayoutTest {

    // 既定の UnconfinedTestDispatcher だと、Room/DataStore のスレッドから emit された
    // collectAsState の再開と Recomposer がそのスレッド上で走り、メインスレッドの初回合成と
    // 競合して CompositionImpl.addPendingInvalidationsLocked で NPE になることがある。
    // StandardTestDispatcher に積めば mainClock のフレーム進行時にメインスレッドで実行される。
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private companion object {
        const val STOP_SLIDER = "スライドして停止"
    }

    private lateinit var app: CalendarAlarmApp
    private var scenario: ActivityScenario<RingingActivity>? = null

    @Before
    fun setup() {
        app = ApplicationProvider.getApplicationContext()
        AlarmService.ringingInstanceId.value = null
    }

    @After
    fun tearDown() {
        scenario?.close()
        AlarmService.ringingInstanceId.value = null
        RuntimeEnvironment.setFontScale(1f)
    }

    private fun launch(id: String, title: String) {
        runBlocking {
            app.container.db.scheduledInstances().upsert(
                listOf(
                    ScheduledInstanceEntity.of(
                        AlarmInstance(id, System.currentTimeMillis(), title, AlarmKind.TIMER),
                    ),
                ),
            )
        }
        scenario = ActivityScenario.launch(RingingActivity.intent(app, id))
        compose.waitUntil(timeoutMillis = 5_000) {
            // WHY: 選べる分数は設定から非同期に届くので、「選ぶ」が出るまで待つ
            compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithTag(SNOOZE_CHOOSE_TAG).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun assertStopFullyOnScreen() {
        // 停止はスライド式 (トラック全体が contentDescription "スライドして停止")
        compose.onNodeWithContentDescription(STOP_SLIDER).assertIsDisplayed()
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val stop = compose.onNodeWithContentDescription(STOP_SLIDER).fetchSemanticsNode().boundsInRoot
        assertTrue("停止ボタンが画面下端からはみ出さないこと: stop=$stop root=$root", stop.bottom <= root.bottom)
        assertTrue("停止ボタンが押せる高さを保つこと: stop=$stop", stop.height >= 48f)
    }

    @Test
    fun `小さい画面でも停止ボタンが画面内に収まる`() {
        launch("tm:small", "EmuStop_locked_screen_on")
        assertStopFullyOnScreen()
    }

    @Test
    fun `スヌーズ時間を開いた状態でも停止ボタンが画面内に収まる`() {
        launch("tm:open", "EmuStop_presets_open")
        compose.onNodeWithText("スヌーズ時間を選ぶ").performClick()
        compose.waitForIdle()
        // 展開できていなければ閉じた状態と同じ配置で緑になってしまうので、開いたこととチップの存在を確かめる
        compose.onNodeWithTag(SNOOZE_CHOOSE_OPEN_ICON_TAG, useUnmergedTree = true).assertExists()
        assertTrue(
            "プリセットのチップが1つ以上出ること",
            compose.onAllNodesWithText("+", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertStopFullyOnScreen()
    }

    @Test
    fun `文字サイズ最大と2行タイトルでも停止ボタンが画面内に収まる`() {
        RuntimeEnvironment.setFontScale(2f)
        launch("tm:big", "とても長い会議のタイトルがここに入って二行に折り返される場合")
        assertStopFullyOnScreen()
    }
}
