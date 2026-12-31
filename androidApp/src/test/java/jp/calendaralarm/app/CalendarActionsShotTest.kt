package jp.calendaralarm.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import jp.calendaralarm.app.ui.AboutImportDialog
import jp.calendaralarm.app.data.ManualSyncStatus
import jp.calendaralarm.app.data.ManualSyncStatus.Phase
import jp.calendaralarm.app.ui.CalendarActionsCard
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** カレンダーの3つの操作の状態ごとの証跡 (#218)。BOARD_SHOT_DIR がある時だけ PNG を書き出す */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h320dp-xhdpi")
class CalendarActionsShotTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private fun shot(name: String, dark: Boolean, dialog: Boolean = false, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        // WHY: 時計が自動で進む間は、試験の仕組みが終わらない動き (取り込み中の輪) を最初の1枚の点で止める
        compose.mainClock.autoAdvance = false
        activity.setContent {
            CalendarAlarmTheme(darkTheme = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.padding(16.dp)) { content() }
                }
            }
        }
        compose.waitForIdle()
        // NOTE: 輪は点から始まる。弧に伸びた所で写す
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        val file = "$name-${if (dark) "dark" else "light"}"
        if (dialog) {
            val shown = ShadowDialog.getLatestDialog()?.window?.decorView
            assertNotNull("説明の窓が出ていない", shown)
            shown?.let { BoardShot.saveView(it, file) }
        } else {
            BoardShot.save(activity, file)
        }
        // WHY: 次の1枚で根が2つにならないよう、描き終えた Activity は壊す
        controller.pause().stop().destroy()
    }

    private fun shotStates(tag: String) {
        val noon = 12 * 3_600_000L - java.util.TimeZone.getDefault().getOffset(0L)
        for (dark in listOf(false, true)) {
            shot("actions-$tag-running", dark) { CalendarActionsCard(ManualSyncStatus(Phase.RUNNING), noon, {}, {}, {}) }
            shot("actions-$tag-done", dark) { CalendarActionsCard(ManualSyncStatus(Phase.DONE, noon), noon, {}, {}, {}) }
            shot("actions-$tag-done-yesterday", dark) { CalendarActionsCard(ManualSyncStatus(Phase.DONE, noon), noon + 86_400_000L, {}, {}, {}) }
            shot("actions-$tag-failed", dark) { CalendarActionsCard(ManualSyncStatus(Phase.FAILED, noon), noon, {}, {}, {}) }
            shot("actions-$tag-no-permission", dark) { CalendarActionsCard(ManualSyncStatus(Phase.NO_CALENDAR_PERMISSION, noon), noon, {}, {}, {}) }
        }
    }

    private fun shotAbout(tag: String) {
        for (dark in listOf(false, true)) shot("about-$tag", dark, dialog = true) { AboutImportDialog {} }
    }

    @Test
    fun `日本語の状態`() = shotStates("ja")

    @Test
    @Config(qualifiers = "en-w360dp-h320dp-xhdpi")
    fun `英語の状態`() = shotStates("en")

    @Test
    @Config(qualifiers = "ja-w360dp-h600dp-xhdpi", fontScale = 2f)
    fun `日本語の200パーセントの状態`() = shotStates("ja-large-text")

    @Test
    @Config(qualifiers = "en-w360dp-h600dp-xhdpi", fontScale = 2f)
    fun `英語の200パーセントの状態`() = shotStates("en-large-text")

    @Test
    @Config(qualifiers = "ja-w360dp-h720dp-xhdpi")
    fun `日本語の説明`() = shotAbout("ja")

    @Test
    @Config(qualifiers = "en-w360dp-h720dp-xhdpi")
    fun `英語の説明`() = shotAbout("en")

    @Test
    @Config(qualifiers = "ja-w360dp-h720dp-xhdpi", fontScale = 2f)
    fun `日本語の200パーセントの説明`() = shotAbout("ja-large-text")

    @Test
    @Config(qualifiers = "en-w360dp-h720dp-xhdpi", fontScale = 2f)
    fun `英語の200パーセントの説明`() = shotAbout("en-large-text")
}
