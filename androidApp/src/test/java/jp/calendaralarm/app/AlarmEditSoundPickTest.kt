package jp.calendaralarm.app

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.shared.model.StandaloneAlarm
import jp.calendaralarm.app.ui.AlarmEditScreen
import jp.calendaralarm.app.ui.SOUND_FAILED_BANNER_TAG
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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

/** アラームの編集で、続けて読む許可を取れない音を選んだ時に落ちず、前の音を残して知らせる (#146) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h800dp-xhdpi")
class AlarmEditSoundPickTest {

    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private val app = ApplicationProvider.getApplicationContext<CalendarAlarmApp>()
    private val previous = "content://documents/audio/previous"
    private val picked = Uri.parse("content://documents/audio/picked")
    private val message = "音声への継続アクセスを取得できませんでした。端末に保存したファイルを選び直してください。"

    /** 許可を取りに来た時の答え。null なら許可する */
    private var refusal: RuntimeException? = null
    private val granted = mutableListOf<Uri>()
    @Volatile private var saved = false

    private inner class Resolver(context: Context) : ContentResolver(context) {
        override fun takePersistableUriPermission(uri: Uri, modeFlags: Int) {
            refusal?.let { throw it }
            granted += uri
        }
    }

    /** 選ぶ画面を開かず、すぐ [picked] を選んで戻る */
    private inner class PickerOwner : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?,
            ) {
                dispatchResult(requestCode, android.app.Activity.RESULT_OK, android.content.Intent().setData(picked))
            }
        }
    }

    private fun open(soundUri: String?): Long {
        val id = runBlocking {
            app.container.repository.upsertStandaloneAlarm(
                StandaloneAlarm(id = 0L, enabled = true, hour = 7, minute = 0, label = "起床", soundUri = soundUri),
            )
        }
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val resolver = Resolver(activity)
        val picker = PickerOwner()
        val context = object : ContextWrapper(activity) {
            override fun getContentResolver(): ContentResolver = resolver
        }
        activity.setContent {
            CompositionLocalProvider(
                LocalContext provides context,
                LocalActivityResultRegistryOwner provides picker,
            ) {
                CalendarAlarmTheme { AlarmEditScreen(app.container.repository, app.container.settings, alarmId = id, onDone = { saved = true }) }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("起床").fetchSemanticsNodes().isNotEmpty() }
        return id
    }

    private fun pick() {
        compose.onNodeWithContentDescription("音を選ぶ").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    private fun savedSound(id: Long): String? {
        compose.onNodeWithText("保存").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { saved }
        return runBlocking { app.container.repository.standaloneAlarmsFlow().first().single { it.id == id }.soundUri }
    }

    private fun assertRefused(e: RuntimeException) {
        refusal = e
        val id = open(previous)
        pick()
        compose.onNodeWithText(message).assertExists()
        assertEquals("前の音を残すこと", previous, savedSound(id))
    }

    @Test
    fun `許可を断られても落ちず、前の音を残して案内を出す`() = assertRefused(SecurityException("No persistable grant"))

    @Test
    fun `続けて読む許可に対応しない提供元でも落ちず、前の音を残して案内を出す`() = assertRefused(UnsupportedOperationException())

    @Test
    fun `標準の音の時に断られたら標準のまま`() {
        refusal = SecurityException("No persistable grant")
        open(null)
        pick()
        compose.onNodeWithText(message).assertExists()
        compose.onAllNodesWithContentDescription("標準に戻す").assertCountEquals(0)
    }

    @Test
    fun `許可が取れたら選んだ音に変わり、案内は出ない`() {
        val id = open(previous)
        pick()
        assertEquals(listOf(picked), granted)
        compose.onAllNodesWithTag(SOUND_FAILED_BANNER_TAG).assertCountEquals(0)
        assertEquals(picked.toString(), savedSound(id))
    }

    @Test
    fun `選び直しで許可が取れたら案内が消える`() {
        refusal = SecurityException("No persistable grant")
        open(previous)
        pick()
        compose.onNodeWithText(message).assertExists()
        refusal = null
        pick()
        compose.onAllNodesWithTag(SOUND_FAILED_BANNER_TAG).assertCountEquals(0)
    }

    @Test
    fun `標準に戻すと案内が消える`() {
        refusal = SecurityException("No persistable grant")
        open(previous)
        pick()
        compose.onNodeWithText(message).assertExists()
        compose.onNodeWithContentDescription("標準に戻す").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.onAllNodesWithTag(SOUND_FAILED_BANNER_TAG).assertCountEquals(0)
    }
}
