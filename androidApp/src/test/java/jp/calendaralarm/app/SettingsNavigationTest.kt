package jp.calendaralarm.app

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import jp.calendaralarm.app.ui.SETTINGS_ENTRIES_TAG
import jp.calendaralarm.app.ui.theme.NIGHT_TOP_BAR_BACK_TAG
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 設定のトップと下位画面の行き来 (#211) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja-w360dp-h4000dp-mdpi")
class SettingsNavigationTest : MainScaffoldTestBase() {
    private fun openSnooze() {
        waitFor(hasTestTag(SETTINGS_ENTRIES_TAG))
        compose.onNode(hasText("10分") and hasText("スヌーズ") and hasClickAction()).performClick()
        waitFor(hasText("いつものスヌーズ"))
    }

    private fun openSettings() {
        gate.complete(Unit)
        show()
        compose.onNodeWithText("設定").performClick()
    }

    @Test
    fun `下位画面から戻るの印と端末の戻るのどちらでもトップへ戻る`() {
        openSettings()
        openSnooze()
        assertEquals("下位画面に下タブが出ている", 0, count(hasText("設定")))
        compose.onNodeWithTag(NIGHT_TOP_BAR_BACK_TAG).performClick()
        openSnooze()
        compose.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
        waitFor(hasTestTag(SETTINGS_ENTRIES_TAG))
        compose.onNode(hasText("設定") and hasClickAction()).assertIsSelected()
    }

    @Test
    fun `下位画面で選んだ値がトップの入口に出る`() {
        openSettings()
        openSnooze()
        // 15分は「いつものスヌーズ」と「鳴動画面で選べるスヌーズ」の両方にある。先頭がいつもの方
        compose.onAllNodes(hasText("15分") and hasClickAction())[0].performClick()
        waitFor(hasText("6:45 にもう一度", substring = true))
        compose.onNodeWithTag(NIGHT_TOP_BAR_BACK_TAG).performClick()
        waitFor(hasText("スヌーズ") and hasText("15分") and hasClickAction())
    }

    @Test
    fun `画面を回しても開いていた下位画面のまま`() {
        openSettings()
        openSnooze()
        reopen(rotated = true, sign = hasText("いつものスヌーズ"))
        assertEquals("トップへ戻っている", 0, count(hasTestTag(SETTINGS_ENTRIES_TAG)))
    }
}
