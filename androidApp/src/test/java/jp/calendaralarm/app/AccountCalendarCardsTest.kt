package jp.calendaralarm.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import jp.calendaralarm.app.data.db.CalendarPrefEntity
import jp.calendaralarm.app.shared.logic.AccountRules
import jp.calendaralarm.app.shared.model.AccountSetting
import jp.calendaralarm.app.shared.model.CalendarSource
import jp.calendaralarm.app.ui.AccountCalendarCards
import jp.calendaralarm.app.ui.GoogleLinkRow
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/** 設定のカレンダーの欄が、アカウントごとのカードに分かれる (#205)。見出しのスイッチで止める (#206) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja-w360dp-h2000dp-mdpi")
class AccountCalendarCardsTest {

    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private val calendars = listOf(
        CalendarSource(id = "1", name = "仕事", accountName = WORK, color = 0, isPrimary = true),
        CalendarSource(id = "2", name = "チーム共有", accountName = WORK, color = 0),
        CalendarSource(id = "3", name = "プライベート", accountName = ME, color = 0, isPrimary = true),
    )
    private val prefs = mapOf("2" to CalendarPrefEntity("2", enabled = false, minutesBefore = null))

    private var accounts by mutableStateOf(emptyMap<String, AccountSetting>())
    private val accountChanges = mutableListOf<Pair<String, AccountSetting>>()
    private val calendarChanges = mutableListOf<String>()

    @Composable
    private fun Cards(linkBroken: Set<String>) = MaterialTheme {
        AccountCalendarCards(
            groups = AccountRules.groupByAccount(calendars),
            accountSettings = accounts,
            calPrefs = prefs,
            appDefaultMinutes = 0,
            onAccountChange = { account, next -> accountChanges += account to next },
            onCalendarChange = { id, _, _, _, _, _ -> calendarChanges += id },
            googleLinkBroken = linkBroken,
        )
    }

    private fun show(work: AccountSetting = AccountSetting(), linkBroken: Set<String> = emptySet()): ActivityController<ComponentActivity> {
        accounts = mapOf(WORK to work)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        mount(controller, linkBroken)
        return controller
    }

    // NOTE: 保存した状態は setContent を呼ぶ場所に結び付く。作り直す時も同じ場所から呼ばないと戻らない
    private fun mount(controller: ActivityController<ComponentActivity>, linkBroken: Set<String> = emptySet()) {
        controller.get().setContent { Cards(linkBroken) }
        compose.waitForIdle()
    }

    /** 画面の回転と同じに、状態を保存して作り直す */
    private fun recreate(old: ActivityController<ComponentActivity>) {
        val saved = Bundle()
        old.pause().stop().saveInstanceState(saved).destroy()
        val next = Robolectric.buildActivity(ComponentActivity::class.java).create(saved).start().restoreInstanceState(saved).resume().visible()
        mount(next)
    }

    private fun count(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().size
    private fun top(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top
    // NOTE: 鳴らさないカレンダーの行も2行目にアカウント名だけを出すので、開閉の状態を持つ方を選ぶ
    private fun header(account: String) =
        compose.onNode(hasText(account) and SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription))
    private fun headerTop(account: String) = header(account).fetchSemanticsNode().boundsInRoot.top
    private fun ringSwitch(account: String) = compose.onNodeWithContentDescription("$account の予定で鳴らす")
    private fun state(text: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text)

    @Test
    fun `2つのアカウントは別々の見出しと数を持つ`() {
        show()
        assertEquals(1, count("2つのうち1つで鳴らす"))
        assertEquals(1, count("1つのうち1つで鳴らす"))
    }

    @Test
    fun `カレンダーは自分のアカウントの見出しの下に並ぶ`() {
        show()
        // 見出しはアカウント名の順 (me が先)
        assertTrue(headerTop(ME) < top("プライベート"))
        assertTrue(top("プライベート") < headerTop(WORK))
        assertTrue(headerTop(WORK) < top("仕事"))
        assertTrue(top("仕事") < top("チーム共有"))
    }

    @Test
    fun `使わないアカウントは数の代わりに今の文を出し、カレンダーを出さない`() {
        show(AccountSetting(use = false))
        assertEquals(1, count("このアプリでは使っていません（端末からは消していません）"))
        assertEquals(0, count("2つのうち1つで鳴らす"))
        assertEquals(0, count("仕事"))
        assertEquals(1, count("プライベート"))
    }

    @Test
    fun `止めたアカウントは文を出し、配下のカレンダーのスイッチを押せなくする`() {
        show(AccountSetting(ring = false))
        assertEquals(1, count("このアカウントは止めています"))
        assertEquals(1, count("戻すと、カレンダーごとの設定は前のまま戻ります。Google 側の通知やメールは変えません。"))
        assertEquals(0, count("2つのうち1つで鳴らす"))
        compose.onNodeWithContentDescription("仕事 で鳴らす（アカウントを止めている）").assertIsNotEnabled().assertIsOn()
        compose.onNodeWithContentDescription("チーム共有 で鳴らす（アカウントを止めている）").assertIsNotEnabled().assertIsOff()
        compose.onNodeWithText("仕事").performClick()
        compose.waitForIdle()
        assertEquals("止めている間は行を開けない", 0, count("予定の開始"))
        // もう片方のアカウントはそのまま
        ringSwitch(ME).assertIsEnabled().assertIsOn()
        assertEquals(1, count("1つのうち1つで鳴らす"))
    }

    @Test
    fun `見出しのスイッチは鳴らすだけを切り替える`() {
        show(AccountSetting(minutesBefore = 10))
        ringSwitch(WORK).assertIsOn().performClick()
        assertEquals(listOf(WORK to AccountSetting(use = true, ring = false, minutesBefore = 10)), accountChanges)
        assertEquals(emptyList<String>(), calendarChanges)
    }

    @Test
    fun `使うを切ると見出しのスイッチは押せず、カレンダーを出さない`() {
        show(AccountSetting(use = false))
        ringSwitch(WORK).assertIsNotEnabled().assertIsOn()
        assertEquals(0, count("仕事"))
        // カードは me・work の順
        compose.onAllNodesWithText("このアカウントを使う").onFirst().assertIsOn()
        compose.onAllNodesWithText("このアカウントを使う").onLast().assertIsOff().assertIsEnabled().performClick()
        assertEquals(listOf(WORK to AccountSetting(use = true)), accountChanges)
    }

    @Test
    fun `見出しを押すとそのアカウントのカレンダーだけ隠れる`() {
        show()
        header(WORK).assert(state("開いています")).performClick()
        compose.waitForIdle()
        header(WORK).assert(state("畳んでいます"))
        assertEquals(0, count("仕事") + count("チーム共有"))
        assertEquals("使うの行も隠れる", 1, count("このアカウントを使う"))
        assertEquals(1, count("プライベート"))
        assertEquals(1, count("2つのうち1つで鳴らす"))
        ringSwitch(WORK).assertIsEnabled()
        assertEquals("何分前の札は両方に残る", 2, count("何分前に鳴らすか"))
        header(WORK).performClick()
        compose.waitForIdle()
        assertEquals(1, count("仕事"))
    }

    @Test
    fun `畳んだ状態は作り直しても保つ`() {
        val controller = show()
        header(WORK).performClick()
        compose.waitForIdle()
        recreate(controller)
        assertEquals(0, count("仕事"))
        assertEquals(1, count("プライベート"))
    }

    @Test
    fun `開いたカレンダーの行は作り直しても開いたまま`() {
        val controller = show()
        compose.onNodeWithText("仕事").performClick()
        compose.waitForIdle()
        assertEquals(1, count("予定の開始"))
        recreate(controller)
        assertEquals(1, count("予定の開始"))
    }

    @Test
    fun `連携が切れたアカウントの見出しに1行出る`() {
        show(linkBroken = setOf("Work@example.com"))
        val note = "Google 連携が切れています。予定の種類はタイトルから推測しています。"
        assertEquals(1, count(note))
        assertTrue(headerTop(WORK) < top(note) && top(note) < top("仕事"))
        header(WORK).performClick()
        compose.waitForIdle()
        assertEquals("畳んでも残る", 1, count(note))
    }

    @Test
    fun `切れた連携の行から、連携し直すことも解除することもできる`() {
        val calls = mutableListOf<String>()
        var broken by mutableStateOf(true)
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            MaterialTheme { GoogleLinkRow(WORK, broken, onRelink = { calls += "relink" }, onUnlink = { calls += "unlink" }) }
        }
        compose.waitForIdle()
        assertEquals(1, count("連携が切れています: $WORK"))
        compose.onNodeWithText("連携し直す").performClick()
        compose.onNodeWithText("解除").performClick()
        assertEquals(listOf("relink", "unlink"), calls)
        broken = false
        compose.waitForIdle()
        assertEquals(1, count("連携中: $WORK"))
        assertEquals(0, count("連携し直す"))
    }

    private companion object {
        const val WORK = "work@example.com"
        const val ME = "me@example.com"
    }
}
