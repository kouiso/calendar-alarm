package com.calendaralarm

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.ActivityOptionsCompat
import androidx.datastore.preferences.core.edit
import com.calendaralarm.data.settingsDataStore
import com.calendaralarm.ui.AiRunLabel
import com.calendaralarm.ui.LocalAppSnackbar
import com.calendaralarm.ui.TroubleshootingScreen
import com.calendaralarm.ui.theme.CalendarAlarmTheme
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        waitFor(hasText("地点を消しました。この地点の天気は出しません。"))
    }

    @Test
    fun `天気の地点を保存している間に欄を書き替えても、押した時の地点を保存して知らせる`() {
        openSettings()
        val hold = CompletableDeferred<Unit>()
        val holding = CompletableDeferred<Unit>()
        // NOTE: 設定の書き込みは1つずつ進む。先の書き込みを止めて、保存を待たせる
        scope.launch {
            context.settingsDataStore.edit {
                holding.complete(Unit)
                hold.await()
            }
        }
        compose.waitUntil(5_000) { holding.isCompleted }
        saveLocation("東京")
        compose.waitForIdle()
        compose.onNode(location).performTextReplacement("")
        compose.waitForIdle()
        hold.complete(Unit)
        waitFor(hasText("地点を保存しました"))
        assertEquals("東京", runBlocking { settings.flow.first().weatherLocation })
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
        waitFor(hasText("見た目"))
        compose.onNodeWithText("見た目").performClick()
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

    /**
     * 点検の画面だけを出し、↻ と同じ動きを返す。[during] に入れた事は、次の点検の途中で1回だけ走る。
     * NOTE: 電池の設定は点検の中でだけ読む。設定の読み取りの速さに頼らずに、点検の途中へ割り込むために使う
     */
    private fun showChecks(during: AtomicReference<(() -> Unit)?>): () -> Unit {
        gate.complete(Unit)
        show()
        val probed = object : ContextWrapper(activity) {
            override fun getSystemService(name: String): Any? {
                if (name == Context.POWER_SERVICE) during.getAndSet(null)?.invoke()
                return super.getSystemService(name)
            }
        }
        activity.setContent {
            CalendarAlarmTheme(darkTheme = false) {
                val snackbar = remember { SnackbarHostState() }
                CompositionLocalProvider(LocalContext provides probed, LocalAppSnackbar provides snackbar) {
                    TroubleshootingScreen(repository, settings, onBack = {})
                    SnackbarHost(snackbar)
                }
            }
        }
        waitFor(hasTestTag("troubleshoot_battery"))
        compose.settle()
        assertEquals("開いただけでは出さない", 0, count(rechecked))
        val refresh = compose.onNodeWithTag("troubleshoot_refresh").fetchSemanticsNode().config[SemanticsActions.OnClick].action
        return { assertTrue(checkNotNull(refresh)()) }
    }

    private val rechecked = hasText("点検し直しました")

    /** WHY: 取り消された知らせも一瞬は出るので、出た後に残っているかまで見る */
    private fun assertRecheckedStays() {
        waitFor(rechecked)
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals(1, count(rechecked))
    }

    @Test
    fun `前の点検が終わる前に押しても、点検し直した事を知らせる`() {
        val during = AtomicReference<(() -> Unit)?>(null)
        val press = showChecks(during)
        during.set(press)
        leaveAndReturn()
        assertRecheckedStays()
        assertNull("点検の途中で押せていない", during.get())
    }

    @Test
    fun `押した点検が終わる前に画面へ戻り直しても、点検し直した事を知らせる`() {
        val during = AtomicReference<(() -> Unit)?>(null)
        val press = showChecks(during)
        during.set { leaveAndReturn() }
        press()
        assertRecheckedStays()
        assertNull("点検の途中で戻り直せていない", during.get())
    }

    @Test
    fun `点検し直した知らせは1回だけ出し、後で画面へ戻っても出さない`() {
        val during = AtomicReference<(() -> Unit)?>(null)
        val press = showChecks(during)
        press()
        assertRecheckedStays()
        compose.mainClock.advanceTimeBy(10_000)
        compose.waitUntil(15_000) { count(rechecked) == 0 }
        var checkedAgain = false
        during.set { checkedAgain = true }
        leaveAndReturn()
        compose.waitUntil(15_000) {
            compose.settle()
            checkedAgain
        }
        compose.settle()
        assertEquals(0, count(rechecked))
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
