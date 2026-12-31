package jp.calendaralarm.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import jp.calendaralarm.app.ui.SOUND_FAILED_BANNER_TAG
import jp.calendaralarm.app.ui.SoundSelectionFailedBanner
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 続けて読めない音を選んだ時の赤いバナー (#416。板 p146.dc.html の列3) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-night-mdpi")
class SoundSelectionFailedBannerTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private val message = "音声への継続アクセスを取得できませんでした。端末に保存したファイルを選び直してください。"

    private fun show(dark: Boolean = true, content: @Composable () -> Unit) =
        Robolectric.buildActivity(ComponentActivity::class.java).setup().also {
            it.get().setContent { CalendarAlarmTheme(darkTheme = dark) { content() } }
            compose.waitForIdle()
        }

    @Test
    fun `読めなかった時は板の文言の赤いバナーが出る`() {
        show { SoundSelectionFailedBanner(true) }
        compose.onNodeWithTag(SOUND_FAILED_BANNER_TAG).assertHeightIsAtLeast(56.dp)
        compose.onNodeWithText(message).assertExists()
    }

    @Test
    fun `バナーにボタンが無い`() {
        show { SoundSelectionFailedBanner(true) }
        compose.onAllNodes(hasClickAction()).assertCountEquals(0)
    }

    @Test
    fun `文字は赤で13`() {
        show { SoundSelectionFailedBanner(true) }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(message).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        val style = layouts.single().layoutInput.style
        assertEquals(Color(0xFFFF8A80), style.color)
        assertEquals(13.sp, style.fontSize)
    }

    @Test
    fun `読めた時は出ない`() {
        show { SoundSelectionFailedBanner(false) }
        compose.onAllNodesWithTag(SOUND_FAILED_BANNER_TAG).assertCountEquals(0)
    }

    @Test
    fun `板の列の画像`() {
        for (dark in listOf(true, false)) {
            RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
            val controller = show(dark) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(16.dp)) {
                    Card(
                        Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(22.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    ) {
                        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                            Text("アラーム音: 標準", style = MaterialTheme.typography.bodyMedium)
                            SoundSelectionFailedBanner(true, Modifier.padding(top = 8.dp))
                        }
                    }
                }
            }
            compose.onNodeWithTag(SOUND_FAILED_BANNER_TAG).assertExists()
            BoardShot.save(controller.get(), "sound-failed-${if (dark) "dark" else "light"}")
            controller.pause().stop().destroy()
        }
    }
}
