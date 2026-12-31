package jp.calendaralarm.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import jp.calendaralarm.app.data.SettingsRepository.RemovedTitleWords
import jp.calendaralarm.app.ui.RemovedTitleWordsDialog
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

/** 消したタイトルコードの設定の知らせ (#203) の証跡。BOARD_SHOT_DIR がある時だけ PNG を書き出す */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h720dp-xhdpi")
class RemovedTitleWordsShotTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private fun shot(tag: String, words: RemovedTitleWords) {
        for (dark in listOf(false, true)) {
            RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
            val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            controller.get().setContent {
                CalendarAlarmTheme(darkTheme = dark) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        RemovedTitleWordsDialog(words) {}
                    }
                }
            }
            compose.waitForIdle()
            val shown = ShadowDialog.getLatestDialog()?.window?.decorView
            assertNotNull("知らせの窓が出ていない", shown)
            shown?.let { BoardShot.saveView(it, "title-words-$tag-${if (dark) "dark" else "light"}") }
            // WHY: 次の1枚で根が2つにならないよう、描き終えた Activity は壊す
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `日本語`() = shot("ja", RemovedTitleWords(listOf("面接", "-w"), listOf("ランチ")))

    @Test
    @Config(qualifiers = "en-w360dp-h720dp-xhdpi")
    fun `英語`() = shot("en", RemovedTitleWords(listOf("Interview", "-w"), listOf("Lunch")))

    /** 登録できた上限 (各15個・20文字) と 200% の文字でも、閉じるボタンが画面に残る */
    @Test
    @Config(qualifiers = "ja-w360dp-h720dp-xhdpi", fontScale = 2f)
    fun `上限まで登録した人の200パーセント`() {
        val words = List(15) { "とても長い名前の打ち合わせその${it + 1}" }
        shot("ja-large-text-max", RemovedTitleWords(words, words))
    }
}
