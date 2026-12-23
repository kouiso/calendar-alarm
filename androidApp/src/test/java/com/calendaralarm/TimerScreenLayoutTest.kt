package com.calendaralarm

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Timer
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height as dpHeight
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.data.db.ScheduledInstanceEntity
import com.calendaralarm.shared.model.AlarmInstance
import com.calendaralarm.shared.model.AlarmKind
import com.calendaralarm.ui.NIGHT_TAB_BAR_TAG
import com.calendaralarm.ui.NightTabBar
import com.calendaralarm.ui.NightTabItem
import com.calendaralarm.ui.TimerLayoutSpec
import com.calendaralarm.ui.TimerScreen
import com.calendaralarm.ui.theme.CalendarAlarmTheme
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #352: タイマーのタブの中身が下の帯に押されてつぶれない事を確かめる。
 * Robolectric はシステムの帯の余白を出さないので、ステータスバーと下の帯の高さは試験側で空ける。
 * 窓は一番高い画面が入る大きさにし、画面の高さは場合ごとに指定する。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h1000dp-mdpi")
class TimerScreenLayoutTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private companion object {
        const val STATUS_BAR = 24
        const val GESTURE_BAR = 24
        const val BUTTON_BAR = 48
        const val PHONE = 740
        const val SHORT_PHONE = 640
        const val TALL_PHONE = 900
    }

    // 一時の見張り (原因が分かったら消す)
    @get:Rule
    val testName = org.junit.rules.TestName()
    private var watchdog: Thread? = null

    @org.junit.Before
    fun startWatchdog() {
        val name = testName.methodName
        watchdog = kotlin.concurrent.thread(isDaemon = true) {
            try {
                Thread.sleep(30_000)
            } catch (e: InterruptedException) {
                return@thread
            }
            val out = java.io.File("/tmp/timer-dump.txt")
            repeat(4) { n ->
                out.appendText("=== dump $n $name\n")
                for ((t, stack) in Thread.getAllStackTraces()) {
                    out.appendText("--- ${t.name} ${t.state}\n" + stack.joinToString("") { "  at $it\n" })
                }
                Thread.sleep(1_500)
            }
            Runtime.getRuntime().halt(3)
        }
    }

    @org.junit.After
    fun stopWatchdog() {
        watchdog?.interrupt()
    }

    private val app: CalendarAlarmApp get() = ApplicationProvider.getApplicationContext()

    private fun show(screenHeight: Int, navBar: Int) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val tabs = listOf(NightTabItem("timer", R.string.tab_timer, Icons.Default.Timer))
        activity.setContent {
            CalendarAlarmTheme(darkTheme = true) {
                Column(Modifier.fillMaxWidth().height(screenHeight.dp)) {
                    Spacer(Modifier.height(STATUS_BAR.dp))
                    Box(Modifier.weight(1f)) {
                        TimerScreen(app.container.repository, app.container.settings)
                    }
                    NightTabBar(tabs, "timer", {})
                    Spacer(Modifier.height(navBar.dp))
                }
            }
        }
        compose.waitForIdle()
    }

    private fun waitForText(text: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun click(text: String) {
        compose.onNodeWithText(text).performClick()
        compose.waitForIdle()
    }

    /** 縦に送れる親があれば送ってから、高さが欠けず帯の上に全部ある事を確かめる */
    private fun assertFullyAboveBar(text: String, minHeight: Float) {
        val scrollable = compose
            .onAllNodes(hasScrollAction() and hasAnyDescendant(hasText(text, substring = true)))
            .fetchSemanticsNodes()
        if (scrollable.isNotEmpty()) {
            compose.onNodeWithText(text, substring = true).performScrollTo()
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
        }
        val node = compose.onNodeWithText(text, substring = true).getUnclippedBoundsInRoot()
        val bar = compose.onNodeWithTag(NIGHT_TAB_BAR_TAG).getUnclippedBoundsInRoot()
        val segment = compose.onNodeWithText("ストップウォッチ").getUnclippedBoundsInRoot()
        val values = "「$text」上端 ${node.top}・下端 ${node.bottom}・高さ ${node.dpHeight}・帯の上端 ${bar.top}・送れる親 ${scrollable.size}"
        assertTrue("高さが $minHeight dp 以上。$values", node.dpHeight.value >= minHeight - 0.5f)
        assertTrue("帯の上に全部ある。$values", node.bottom.value <= bar.top.value + 0.5f)
        assertTrue("切り替えの下にある。$values", node.top.value >= segment.bottom.value)
    }

    private fun assertStartButton(screenHeight: Int, navBar: Int) {
        show(screenHeight, navBar)
        waitForText("ゆで卵")
        assertFullyAboveBar("開始", 64f)
    }

    @Test
    fun ジェスチャー操作で開始ボタンが64dpで帯の上に見える() = assertStartButton(PHONE, GESTURE_BAR)

    @Test
    fun ボタン3つの操作で開始ボタンが64dpで帯の上に見える() = assertStartButton(PHONE, BUTTON_BAR)

    @Test
    fun 低い画面でも送れば開始ボタンが見える() = assertStartButton(SHORT_PHONE, BUTTON_BAR)

    @Test
    fun 余裕のある画面では輪が260dpで中身が中央に寄る() {
        show(TALL_PHONE, GESTURE_BAR)
        waitForText("ゆで卵")
        // 切り替えの項目の下は、内側の余白 4 と外側の余白 14
        val paneTop = compose.onNodeWithText("ストップウォッチ").getUnclippedBoundsInRoot().bottom.value + 4 + 14
        val paneBottom = compose.onNodeWithTag(NIGHT_TAB_BAR_TAG).getUnclippedBoundsInRoot().top.value
        val button = compose.onNodeWithText("開始").getUnclippedBoundsInRoot()
        // 輪 260 + 28 + チップ 44 + 28 + ボタン 64
        val content = 260 + 28 + 44 + 28 + 64
        assertEquals(
            "ボタンの下端 (面 $paneTop〜$paneBottom)",
            (paneTop + paneBottom) / 2 + content / 2f,
            button.bottom.value,
            1f,
        )
    }

    @Test
    fun 輪の直径は残りの高さで200から260まで() {
        val below = 164.dp
        assertEquals(260.dp, TimerLayoutSpec.ringDiameter(600.dp, below))
        assertEquals(220.dp, TimerLayoutSpec.ringDiameter(432.dp, below))
        assertEquals(200.dp, TimerLayoutSpec.ringDiameter(300.dp, below))
    }

    private fun assertFiveLaps(navBar: Int) {
        show(PHONE, navBar)
        click("ストップウォッチ")
        click("開始")
        repeat(5) { click("ラップ") }
        click("停止")
        for (i in 5 downTo 1) assertFullyAboveBar("ラップ $i:", 16f)
    }

    @Test
    fun ジェスチャー操作でラップ5件が帯に隠れない() = assertFiveLaps(GESTURE_BAR)

    @Test
    fun ボタン3つの操作でラップ5件が帯に隠れない() = assertFiveLaps(BUTTON_BAR)

    @Test
    fun 低い画面でも動作中タイマーの取り消しが見える() {
        runBlocking {
            app.container.db.scheduledInstances().upsert(
                listOf(
                    ScheduledInstanceEntity.of(
                        AlarmInstance("tm:run", System.currentTimeMillis() + 300_000, "タイマー", AlarmKind.TIMER),
                    ),
                ),
            )
        }
        show(SHORT_PHONE, BUTTON_BAR)
        waitForText("キャンセル")
        assertFullyAboveBar("キャンセル", 52f)
    }
}
