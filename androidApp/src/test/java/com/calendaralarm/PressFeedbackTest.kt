package com.calendaralarm

import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.ActivityOptionsCompat
import com.calendaralarm.ui.AiRunLabel
import com.calendaralarm.ui.theme.CalendarAlarmTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 押しても見た目が変わらなかった操作の知らせ (#222) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// NOTE: 設定は LazyColumn なので、下の欄まで描かれるよう画面を高くする
@Config(sdk = [34], qualifiers = "ja-w360dp-h6000dp-mdpi")
class PressFeedbackTest : MainScaffoldTestBase() {
    private val location = hasText("天気の地点") and hasSetTextAction()

    private fun openSettings() {
        gate.complete(Unit)
        show()
        compose.onNodeWithText("設定").performClick()
        waitFor(location)
    }

    private fun saveLocation(text: String) {
        compose.onNode(location).performTextReplacement(text)
        compose.onNode(hasText("保存") and hasClickAction()).performClick()
    }

    @Test
    fun `天気の地点を保存すると知らせ、空にすると天気を出さない事を知らせる`() {
        openSettings()
        saveLocation("東京")
        waitFor(hasText("地点を保存しました"))
        assertEquals("東京", runBlocking { settings.flow.first().weatherLocation })
        compose.mainClock.advanceTimeBy(6_000)
        saveLocation(" ")
        waitFor(hasText("地点を消しました。天気は出しません。"))
    }

    @Test
    fun `背景の画像を読めない時は知らせる`() {
        // NOTE: 画像を選ぶ OS の画面の代わりに、読めない画像をすぐ返す
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?,
                ) {
                    dispatchResult(requestCode, Uri.parse("content://missing.provider/image"))
                }
            }
        }
        openSettings()
        activity.setContent {
            CalendarAlarmTheme(darkTheme = false) {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                    MainScaffold(repository, settings, remember { SnackbarHostState() })
                }
            }
        }
        compose.onNodeWithText("設定").performClick()
        waitFor(hasText("背景画像"))
        val label = compose.onNodeWithText("背景画像").fetchSemanticsNode().boundsInRoot
        val picks = compose.onAllNodes(hasText("選ぶ") and hasClickAction())
        val index = picks.fetchSemanticsNodes().indexOfFirst { label.center.y in it.boundsInRoot.top..it.boundsInRoot.bottom }
        picks[index].performClick()
        waitFor(hasText("画像を読み込めませんでした"))
        assertNull(runBlocking { settings.flow.first().backgroundImageUri })
    }

    @Test
    fun `点検し直すと、状態が同じでも知らせる`() {
        openSettings()
        compose.onNode(hasText("トラブルシューティング") and hasClickAction()).performClick()
        waitFor(hasContentDescription("再チェック"))
        compose.waitForIdle()
        assertEquals("開いただけでは出さない", 0, count(hasText("点検し直しました")))
        compose.onNodeWithTag("troubleshoot_refresh").performClick()
        waitFor(hasText("点検し直しました"))
    }

    @Test
    fun `AI が作っている間は、言葉の横に輪が出る`() {
        val ring = hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)
        gate.complete(Unit)
        show()
        activity.setContent { CalendarAlarmTheme(darkTheme = false) { AiRunLabel(working = true) } }
        waitFor(hasText("生成中…"))
        assertEquals(1, count(ring))
        activity.setContent { CalendarAlarmTheme(darkTheme = false) { AiRunLabel(working = false) } }
        waitFor(hasText("生成"))
        assertEquals(0, count(ring))
    }
}
