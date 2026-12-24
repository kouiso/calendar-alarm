package com.calendaralarm

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.data.db.ScheduledInstanceEntity
import com.calendaralarm.engine.AlarmService
import com.calendaralarm.engine.RING_DATE_TAG
import com.calendaralarm.engine.RingingActivity
import com.calendaralarm.engine.RingingOverlay
import com.calendaralarm.engine.SNOOZE_CHOOSE_TAG
import com.calendaralarm.engine.StopUiPermissions
import com.calendaralarm.shared.model.AlarmInstance
import com.calendaralarm.shared.model.AlarmKind
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.ShadowSettings

/** 英語の端末で、題の無い鳴動の画面・重ねて出す停止画面・通知に日本語が出ないこと (#292) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w360dp-h740dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RingingEnglishTextTest {

    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private val app: CalendarAlarmApp = ApplicationProvider.getApplicationContext()
    private var scenario: ActivityScenario<RingingActivity>? = null
    private var controller: ServiceController<AlarmService>? = null

    // NOTE: 日付の「M月d日 (E)」は #293 で直すので、ここでは見ない
    private val japanese = Regex("[\\u3000-\\u30ff\\u4e00-\\u9fff\\uff00-\\uffef]")
    private val date = Regex("\\d+月\\d+日 \\(.\\)")

    private fun assertEnglish(texts: List<String>) {
        assertTrue("文字が 1 つも取れていない", texts.isNotEmpty())
        assertEquals(emptyList<String>(), texts.filter { japanese.containsMatchIn(it) && !date.matches(it) })
    }

    @Before
    fun setup() {
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(600_000, 0) }
        StopUiPermissions.probeOverride = { StopUiPermissions(true, true, true) }
        ShadowSettings.setCanDrawOverlays(true)
        AlarmService.ringingInstanceId.value = null
    }

    @After
    fun tearDown() {
        scenario?.close()
        runCatching { controller?.destroy() }
        RingingOverlay.hide(app)
        shadowOf(Looper.getMainLooper()).idle()
        StopUiPermissions.probeOverride = null
        AlarmService.ringingInstanceId.value = null
    }

    private fun seed(id: String, title: String) = runBlocking {
        app.container.db.scheduledInstances().upsert(
            listOf(ScheduledInstanceEntity.of(AlarmInstance(id, System.currentTimeMillis(), title, AlarmKind.TIMER))),
        )
    }

    private fun launchScreen(id: String) {
        seed(id, "")
        scenario = ActivityScenario.launch(RingingActivity.intent(app, id))
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag(RING_DATE_TAG, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag(SNOOZE_CHOOSE_TAG).performClick()
        compose.waitForIdle()
    }

    private fun screenTexts(): List<String> {
        fun walk(n: SemanticsNode): List<String> =
            n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                listOfNotNull(n.config.getOrNull(SemanticsActions.OnClick)?.label) +
                n.children.flatMap(::walk)
        return walk(compose.onRoot(useUnmergedTree = true).fetchSemanticsNode())
    }

    private fun viewTexts(v: View): List<String> =
        listOfNotNull((v as? TextView)?.text?.toString(), v.contentDescription?.toString()) +
            if (v is ViewGroup) (0 until v.childCount).flatMap { viewTexts(v.getChildAt(it)) } else emptyList()

    @Test
    fun `鳴動画面`() {
        launchScreen("tm:en-screen")
        assertEnglish(screenTexts())
    }

    @Test
    fun `鳴動画面のスヌーズの札は6つでも1行で出る`() {
        launchScreen("tm:en-chips")
        for (minutes in listOf(5, 10, 15, 30, 45, 60)) {
            val nodes = compose.onAllNodesWithText("+$minutes min", useUnmergedTree = true)
            assertEquals("+$minutes min の数", 1, nodes.fetchSemanticsNodes().size)
            val layouts = mutableListOf<TextLayoutResult>()
            nodes[0].fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
            assertEquals("+$minutes min の行数", 1, layouts.single().lineCount)
            assertTrue("+$minutes min が札からはみ出して切れる", !layouts.single().hasVisualOverflow)
        }
    }

    @Test
    fun `鳴動の通知と重ねて出す停止画面`() {
        seed("tm:en-service", "")
        controller = Robolectric.buildService(
            AlarmService::class.java,
            Intent(app, AlarmService::class.java).apply {
                action = AlarmService.ACTION_START
                putExtra(AlarmService.EXTRA_INSTANCE_ID, "tm:en-service")
            },
        ).create().also { it.startCommand(0, 1) }
        val end = System.currentTimeMillis() + 5_000
        while (!RingingOverlay.isShowing() && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertEnglish(viewTexts(RingingOverlay.shownViewForTest()!!))

        val manager = app.getSystemService(NotificationManager::class.java)
        val n = shadowOf(manager).allNotifications.single()
        assertEnglish(
            listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT).map { n.extras.getCharSequence(it).toString() } +
                n.actions.map { it.title.toString() },
        )
        assertEnglish(
            manager.notificationChannels.flatMap { listOf(it.name.toString(), it.description.orEmpty()) },
        )
    }
}
