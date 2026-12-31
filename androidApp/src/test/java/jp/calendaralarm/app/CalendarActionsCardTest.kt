package jp.calendaralarm.app

import android.accounts.AccountManager
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import jp.calendaralarm.app.ui.AboutImportDialog
import jp.calendaralarm.app.data.ManualSyncStatus
import jp.calendaralarm.app.data.ManualSyncStatus.Phase
import jp.calendaralarm.app.ui.CalendarActionsCard
import jp.calendaralarm.app.ui.addAccountIntent
import jp.calendaralarm.app.ui.openAddAccount
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** カレンダーの欄の最後の3つの操作が、印だけでなく言葉で出る (#218) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja-w360dp-h800dp-mdpi")
class CalendarActionsCardTest {

    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private val calls = mutableListOf<String>()

    private fun show(content: @Composable () -> Unit) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { MaterialTheme { content() } }
        compose.waitForIdle()
    }

    private fun showCard(phase: Phase = Phase.IDLE, finishedAtMillis: Long? = null, nowMillis: Long = 0L) = show {
        CalendarActionsCard(
            ManualSyncStatus(phase, finishedAtMillis), nowMillis,
            onAddAccount = { calls += "add" }, onResync = { calls += "resync" }, onAbout = { calls += "about" },
        )
    }

    private fun count(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size

    @Test
    fun `3つの操作が言葉で出て、押すとそれぞれが呼ばれる`() {
        showCard()
        listOf("端末にアカウントを追加", "今すぐ取り込み直す", "取り込みについて").forEach {
            compose.onNodeWithText(it)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .performClick()
        }
        assertEquals(listOf("add", "resync", "about"), calls)
        assertEquals("開く先の説明", 1, count("端末の設定が開きます。"))
        assertEquals("押す前は結果を出さない", 0, count("取り込み直しました"))
    }

    @Test
    fun `取り込み中は言葉が変わり、押しても呼ばれない`() {
        showCard(Phase.RUNNING, finishedAtMillis = 0L)
        compose.onNodeWithText("取り込み直しています…").assertIsNotEnabled().performClick()
        assertEquals(emptyList<String>(), calls)
        assertEquals("前の回の結果は出さない", 0, count("取り込み直しました"))
    }

    @Test
    fun `取り込みに失敗した時は行の下に1行出る`() {
        showCard(Phase.FAILED, finishedAtMillis = 0L)
        assertEquals(1, count("取り込み直せませんでした。もう一度押してください。"))
        assertEquals("前の回の成功と並べない", 0, count("取り込み直しました"))
    }

    @Test
    fun `取り込みが終わった時は行の下に時刻が出る`() {
        showCard(Phase.DONE, finishedAtMillis = 0L)
        assertEquals(1, count("取り込み直しました（"))
        assertEquals(0, count("取り込み直せませんでした"))
    }

    @Test
    fun `同じ日の回は、時刻だけ出る`() {
        val noon = 12 * 3_600_000L - java.util.TimeZone.getDefault().getOffset(0L)
        showCard(Phase.DONE, finishedAtMillis = noon, nowMillis = noon + 11 * 3_600_000L)
        assertEquals("同じ日", 0, count("1/1"))
        assertEquals(1, count("取り込み直しました（"))
    }

    @Test
    fun `日付が変わった後は、日付と時刻が出る`() {
        val noon = 12 * 3_600_000L - java.util.TimeZone.getDefault().getOffset(0L)
        showCard(Phase.DONE, finishedAtMillis = noon, nowMillis = noon + 13 * 3_600_000L)
        assertEquals(1, count("取り込み直しました（1/1 "))
    }

    @Test
    fun `許可が無い時は、押し直しを勧めず許可が無い事を出す`() {
        showCard(Phase.NO_CALENDAR_PERMISSION, finishedAtMillis = 0L)
        assertEquals(1, count("カレンダーの許可が無いので、予定を取り込めません。"))
        assertEquals(0, count("もう一度押してください"))
    }

    @Test
    fun `取り込みについての文に、自動の取り込みと押す場所と Microsoft の手順がある`() {
        var closed = 0
        show { AboutImportDialog { closed++ } }
        listOf("取り込みについて", "自動で取り込みます", "「今すぐ取り込み直す」を押してください", "「カレンダーと同期」をオン").forEach {
            assertEquals(it, 1, count(it))
        }
        compose.onNodeWithText("閉じる").performClick()
        assertEquals(1, closed)
    }

    @Test
    fun `addAccountIntent は Exchange と Google と Outlook に絞り、新しいタスクで開く`() {
        val intent = addAccountIntent()
        assertEquals(Settings.ACTION_ADD_ACCOUNT, intent.action)
        assertEquals(
            listOf(
                "com.microsoft.exchange", "com.android.exchange", "com.google.android.exchange", "com.google.android.gm.exchange",
                "com.exchange", "com.google", "com.microsoft.office.outlook.USER_ACCOUNT", "com.microsoft.office.outlook.account",
            ),
            intent.getStringArrayExtra(Settings.EXTRA_ACCOUNT_TYPES)?.toList(),
        )
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    /** 種類 [types] のアカウントを足せて、[screens] の画面だけがある端末で押し、開いた画面を返す */
    private fun openedOn(types: List<String>, screens: List<String>): String? {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val app = shadowOf(activity.application)
        app.checkActivities(true)
        types.forEach { shadowOf(AccountManager.get(activity)).addAuthenticator(it) }
        screens.forEachIndexed { i, action ->
            val screen = ComponentName("com.android.settings", "Screen$i")
            shadowOf(activity.packageManager).run {
                addActivityIfNotPresent(screen)
                addIntentFilterForActivity(screen, IntentFilter(action).apply { addCategory(Intent.CATEGORY_DEFAULT) })
            }
        }
        openAddAccount(activity)
        return app.nextStartedActivity?.action
    }

    private val both = listOf(Settings.ACTION_ADD_ACCOUNT, Settings.ACTION_SETTINGS)

    @Test
    fun `足せる種類がある端末では、アカウントを足す画面を開く`() {
        assertEquals(Settings.ACTION_ADD_ACCOUNT, openedOn(listOf("com.microsoft.office.outlook.USER_ACCOUNT"), both))
    }

    @Test
    fun `足せる種類が1つも無い端末では、空の画面ではなく端末の設定のトップを開く`() {
        assertEquals(Settings.ACTION_SETTINGS, openedOn(listOf("com.whatsapp"), both))
    }

    @Test
    fun `アカウントを足す画面が無い端末では、端末の設定のトップを開く`() {
        assertEquals(Settings.ACTION_SETTINGS, openedOn(listOf("com.google"), listOf(Settings.ACTION_SETTINGS)))
    }

    @Test
    fun `端末の設定も開けない時は、落ちずに何も開かない`() {
        assertNull(openedOn(listOf("com.google"), emptyList()))
    }
}
