package jp.calendaralarm.app

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlarmManager

/** アプリの枠ごと出して、取り込み直しの印と結果の知らせが画面につながっている事を見る (#222) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-xhdpi")
class ManualSyncScreenTest : MainScaffoldTestBase() {
    private fun press() = compose.onNodeWithContentDescription(activity.getString(R.string.sync_now)).performClick()

    @Test
    fun `押すとすぐ走っている印に変わり、別のタブへ移っても結果が出る`() {
        show()
        press()
        waitFor(hasContentDescription("取り込み直しています"))
        compose.onNodeWithText("タイマー").performClick()
        gate.complete(Unit)
        val message = "取り込み直しました。アラームを更新しました。"
        waitFor(hasText(message))
        val spoken = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        assertEquals("読み上げに流れる", 1, count(spoken and (hasText(message) or hasAnyDescendant(hasText(message)))))
        compose.onNodeWithText("予定").performClick()
        waitFor(hasContentDescription("予定を取り込み直す"))
    }

    @Test
    fun `カレンダーを読めなかった時は、できたと言わず、もう一度を押すと走り直す`() {
        gate.complete(Unit)
        show()
        MeetingProvider.broken = true
        press()
        waitFor(hasText("カレンダーを読めませんでした。前の予約はそのままです。"))
        assertEquals(0, count(hasText("取り込み直しました", substring = true)))
        MeetingProvider.broken = false
        compose.onNodeWithText("もう一度").performClick()
        waitFor(hasText("取り込み直しました。アラームを更新しました。"))
    }

    @Test
    fun `許可が無い時は、直すから権限の画面へ行ける`() {
        permission = false
        gate.complete(Unit)
        show()
        press()
        waitFor(hasText("カレンダーの許可が無いので、予定を取り込めません。"))
        // NOTE: 許可の足りない帯にも同じ「直す」があるので、知らせの中の物 (後に描かれる方) を押す
        val fixes = compose.onAllNodes(hasText("直す") and hasClickAction())
        fixes[fixes.fetchSemanticsNodes().size - 1].performClick()
        waitFor(hasText(activity.getString(R.string.perm_screen_title)))
    }

    @Test
    fun `長引いている時は1回だけ知らせ、終わったら結果に替わる`() {
        show()
        press()
        waitFor(hasContentDescription("取り込み直しています"))
        compose.mainClock.advanceTimeBy(10_500)
        waitFor(hasText("取り込みに時間がかかっています。終わったら知らせます。"))
        gate.complete(Unit)
        waitFor(hasText("取り込み直しました。アラームを更新しました。"))
        assertEquals(0, count(hasText("取り込みに時間がかかっています。終わったら知らせます。")))
    }

    @Test
    fun `許可が無くて予約を断られた時は、できたとも変更が無いとも言わず、許可の画面へ行ける`() {
        refuseAlarms = true
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        gate.complete(Unit)
        show()
        press()
        waitFor(hasText("予約できなかったアラームがあります。許可を確かめてください。"))
        assertEquals(0, count(hasText("取り込み直しました", substring = true)))
        val fixes = compose.onAllNodes(hasText("直す") and hasClickAction())
        fixes[fixes.fetchSemanticsNodes().size - 1].performClick()
        waitFor(hasText(activity.getString(R.string.perm_screen_title)))
    }

    @Test
    fun `許可があるのに予約を断られた時は、許可の事を言わず、もう一度を出す`() {
        refuseAlarms = true
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        gate.complete(Unit)
        show()
        press()
        waitFor(hasText("予約できなかったアラームがあります。"))
        assertEquals(0, count(hasText("許可を確かめて", substring = true)))
        refuseAlarms = false
        compose.onNodeWithText("もう一度").performClick()
        waitFor(hasText("取り込み直しました。アラームを更新しました。"))
    }

    @Test
    fun `例外で終わった時は、前の予約がそのままとは言わない`() {
        gate.complete(Unit)
        show()
        repository.afterResyncReadForTest = { error("database is down") }
        press()
        waitFor(hasText("取り込み直せませんでした。もう一度押してください。"))
        assertEquals(0, count(hasText("前の予約はそのまま", substring = true)))
    }

    @Test
    fun `結果を見た後に画面を開き直しても、古い知らせは出ない`() {
        gate.complete(Unit)
        show()
        MeetingProvider.broken = true
        press()
        val failed = hasText("カレンダーを読めませんでした。前の予約はそのままです。")
        waitFor(failed)
        reopen()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals(0, count(failed))
        assertEquals(0, count(hasText("もう一度")))
    }

    @Test
    fun `知らせが出ている間に回転しても、同じ知らせが残る`() {
        gate.complete(Unit)
        show()
        MeetingProvider.broken = true
        press()
        val failed = hasText("カレンダーを読めませんでした。前の予約はそのままです。")
        waitFor(failed)
        reopen(rotated = true)
        waitFor(failed)
        compose.mainClock.advanceTimeBy(12_000)
        compose.waitForIdle()
        assertEquals("時間が来たら消える", 0, count(failed))
        reopen(rotated = true)
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals("消えた後の回転では出ない", 0, count(failed))
    }

    /** BOARD_SHOT_DIR がある時だけ PNG を書き出す */
    private fun shots(tag: String, dark: Boolean = false) {
        val mode = if (dark) "dark" else "light"
        fun result(name: String, message: Int) {
            press()
            waitFor(hasText(activity.getString(message)))
            // NOTE: 知らせは薄い所から現れるので、出切ってから写す
            compose.mainClock.advanceTimeBy(500)
            compose.waitForIdle()
            BoardShot.save(activity, "agenda-$tag-$name-$mode")
            compose.mainClock.advanceTimeBy(12_000)
            compose.waitForIdle()
        }
        show(dark)
        waitFor(isToggleable())
        BoardShot.save(activity, "agenda-$tag-idle-$mode")
        // WHY: 時計が自動で進む間は、試験の仕組みが終わらない動き (輪) を最初の1枚で止める
        compose.mainClock.autoAdvance = false
        press()
        compose.waitUntil(timeoutMillis = 15_000) {
            compose.mainClock.advanceTimeByFrame()
            count(hasContentDescription(activity.getString(R.string.sync_in_progress))) > 0
        }
        // NOTE: 輪は点から始まる。弧に伸びた所で写す
        compose.mainClock.advanceTimeBy(600)
        BoardShot.save(activity, "agenda-$tag-running-$mode")
        compose.mainClock.autoAdvance = true
        gate.complete(Unit)
        waitFor(hasText(activity.getString(R.string.sync_done_changed)))
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        BoardShot.save(activity, "agenda-$tag-done-$mode")
        compose.mainClock.advanceTimeBy(12_000)
        compose.waitForIdle()
        MeetingProvider.broken = true
        result("unreadable", R.string.sync_unreadable)
        MeetingProvider.broken = false
        permission = false
        result("no-permission", R.string.sync_no_permission)
        permission = true
        refuseAlarms = true
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        result("refused", R.string.sync_refused)
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        result("refused-permission", R.string.sync_refused_permission)
    }

    @Test
    fun `証跡 日本語 明`() = shots("ja")

    @Test
    fun `証跡 日本語 暗`() = shots("ja", dark = true)

    @Test
    @Config(qualifiers = "en-w360dp-h740dp-xhdpi")
    fun `証跡 英語 明`() = shots("en")

    @Test
    @Config(qualifiers = "en-w360dp-h740dp-xhdpi")
    fun `証跡 英語 暗`() = shots("en", dark = true)

    @Test
    @Config(fontScale = 2f)
    fun `証跡 日本語の200パーセント`() = shots("ja-large-text")

    @Test
    @Config(qualifiers = "en-w360dp-h740dp-xhdpi", fontScale = 2f)
    fun `証跡 英語の200パーセント`() = shots("en-large-text")
}
