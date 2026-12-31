package jp.calendaralarm.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Smartphone
import jp.calendaralarm.app.ui.ASK_BODY_TAG
import jp.calendaralarm.app.ui.ASK_CTA_TAG
import jp.calendaralarm.app.ui.ASK_ICON_TAG
import jp.calendaralarm.app.ui.ASK_LATER_TAG
import jp.calendaralarm.app.ui.ASK_READY_ICON
import jp.calendaralarm.app.ui.ASK_TITLE_TAG
import jp.calendaralarm.app.ui.AppPermission
import jp.calendaralarm.app.ui.AskIconTone
import jp.calendaralarm.app.ui.AskSheetBody
import jp.calendaralarm.app.ui.askIcon
import jp.calendaralarm.app.ui.askIconTone
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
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
 * #350: 許可を頼む面の中身 (印の二重の輪・ボタン・「あとで」) の形が板 d68/ask.dc.html の値になっている事を確かめる。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-mdpi")
class AskSheetShapeTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private fun show(onCta: () -> Unit = {}, onLater: () -> Unit = {}) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            CalendarAlarmTheme(darkTheme = true) {
                Box(Modifier.fillMaxSize()) {
                    AskSheetBody(
                        title = activity.getString(R.string.perm_calendar_ask_title),
                        body = activity.getString(R.string.perm_calendar_ask_body),
                        cta = activity.getString(R.string.ask_allow),
                        later = activity.getString(R.string.ask_later),
                        icon = AppPermission.CALENDAR.askIcon(),
                        tone = AskIconTone.ACCENT,
                        onCta = onCta,
                        onLater = onLater,
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun 印の輪とボタンとあとでの大きさ() {
        show()
        // 値が出るように、assert*Is* ではなく実測を自分で比べる
        val icon = compose.onNodeWithTag(ASK_ICON_TAG).getUnclippedBoundsInRoot()
        val cta = compose.onNodeWithTag(ASK_CTA_TAG).getUnclippedBoundsInRoot()
        val later = compose.onNodeWithTag(ASK_LATER_TAG).getUnclippedBoundsInRoot()
        assertEquals("印の輪の幅 (期待 81dp・実測 ${icon.width.value}dp)", 81f, icon.width.value, 0.01f)
        assertEquals("印の輪の高さ (期待 81dp・実測 ${icon.height.value}dp)", 81f, icon.height.value, 0.01f)
        assertEquals("ボタンの高さ (期待 52dp・実測 ${cta.height.value}dp)", 52f, cta.height.value, 0.01f)
        assertTrue("「あとで」の高さが 44dp 以上 (実測 ${later.height.value}dp)", later.height.value >= 44f)
    }

    @Test
    fun 部品の間は12() {
        show()
        val icon = compose.onNodeWithTag(ASK_ICON_TAG).getUnclippedBoundsInRoot()
        val title = compose.onNodeWithTag(ASK_TITLE_TAG).getUnclippedBoundsInRoot()
        val body = compose.onNodeWithTag(ASK_BODY_TAG).getUnclippedBoundsInRoot()
        val cta = compose.onNodeWithTag(ASK_CTA_TAG).getUnclippedBoundsInRoot()
        assertEquals(12f, (title.top - icon.bottom).value, 1f)
        assertEquals(12f, (cta.top - body.bottom).value, 1f)
    }

    @Test
    fun 頼み直しは赤い輪で準備OKは緑の輪() {
        assertEquals(AskIconTone.WARN, askIconTone(retry = true, ready = false))
        assertEquals(AskIconTone.OK, askIconTone(retry = false, ready = true))
        assertEquals(AskIconTone.ACCENT, askIconTone(retry = false, ready = false))
    }

    @Test
    fun 許可ごとの絵() {
        assertTrue(AppPermission.CALENDAR.askIcon() === Icons.Outlined.CalendarToday)
        assertTrue(AppPermission.NOTIFY.askIcon() === Icons.Outlined.Notifications)
        assertTrue(AppPermission.EXACT.askIcon() === Icons.Outlined.Schedule)
        assertTrue(AppPermission.FULL_SCREEN.askIcon() === Icons.Outlined.Smartphone)
        assertTrue(ASK_READY_ICON === Icons.Default.Check)
    }

    @Test
    fun ボタンを押すとonCta_あとでを押すとonLater() {
        var cta = 0
        var later = 0
        show(onCta = { cta++ }, onLater = { later++ })
        compose.onNodeWithTag(ASK_CTA_TAG).performClick()
        assertEquals(1, cta)
        assertEquals(0, later)
        compose.onNodeWithTag(ASK_LATER_TAG).performClick()
        assertEquals(1, later)
    }

    @Test
    fun `見出しが変わると、動かした本文の位置が先頭に戻る`() {
        val title = mutableStateOf("1つ目の許可")
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            CalendarAlarmTheme(darkTheme = true) {
                // 内容より低い入れ物に入れて、本文が縦に動く状態にする
                Box(Modifier.height(240.dp)) {
                    AskSheetBody(
                        title = title.value,
                        body = "長い説明。".repeat(80),
                        cta = "許可する", later = "あとで",
                        icon = AppPermission.CALENDAR.askIcon(),
                        tone = AskIconTone.ACCENT,
                        onCta = {}, onLater = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        fun scrollValue(): Float =
            compose.onNode(hasScrollAction()).fetchSemanticsNode()
                .config[SemanticsProperties.VerticalScrollAxisRange].value()
        compose.onNode(hasScrollAction()).performTouchInput { swipeUp() }
        compose.waitForIdle()
        assertTrue("動かした後は先頭でない (実測 ${scrollValue()})", scrollValue() > 0f)

        title.value = "2つ目の許可"
        compose.waitForIdle()

        assertEquals("見出しが変わったら先頭へ戻る", 0f, scrollValue(), 0.01f)
    }
}
