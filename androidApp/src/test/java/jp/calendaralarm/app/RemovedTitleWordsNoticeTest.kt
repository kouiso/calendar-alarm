package jp.calendaralarm.app

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.data.SettingsRepository
import jp.calendaralarm.app.data.settingsDataStore
import jp.calendaralarm.app.engine.AlarmService
import jp.calendaralarm.app.ui.RemovedTitleWordsGate
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** 消したタイトルコードの設定に言葉を登録していた人にだけ、1回だけ知らせる (#203) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h720dp-xhdpi")
class RemovedTitleWordsNoticeTest {
    private val scheduler = TestCoroutineScheduler()

    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher(scheduler))

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val settings = SettingsRepository(context)
    private var controller: ActivityController<out ComponentActivity>? = null

    /** 知らせの後に出る物 (本物では許可を頼むシート) が組まれたか */
    private var nextShown = false

    @Before
    fun clear() = runBlocking<Unit> { context.settingsDataStore.edit { it.clear() } }

    @After
    fun tearDown() {
        close()
        AlarmService.ringingInstanceId.value = null
        clear()
    }

    private fun close() {
        controller?.pause()?.stop()?.destroy()
        controller = null
    }

    private fun save(always: String? = null, never: String? = null, scope: Int? = null) = runBlocking<Unit> {
        context.settingsDataStore.edit { p ->
            always?.let { p[SettingsRepository.KEY_ALWAYS_CODES] = it }
            never?.let { p[SettingsRepository.KEY_NEVER_CODES] = it }
            scope?.let { p[SettingsRepository.KEY_CODE_SCOPE] = it }
        }
    }

    private fun open(waits: Boolean = false) {
        nextShown = false
        val shown = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller = shown
        shown.get().setContent {
            CalendarAlarmTheme {
                RemovedTitleWordsGate(settings, waits) {
                    nextShown = true
                    Text("次")
                }
            }
        }
    }

    private fun dialogText() = dialogNodes().joinToString("\n") { nodeText(it) }
    private fun noticeShown() = "鳴らし分けは無くなりました" in dialogText()
    /** NOTE: ダイアログが出ている間は waitForIdle が戻らないので、時計を手で進める (NotificationRuleEditTest と同じ) */
    private fun pump() {
        scheduler.advanceUntilIdle()
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeByFrame()
        Thread.sleep(20)
    }

    private fun waitUntil(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition() && System.currentTimeMillis() < end) pump()
        assertTrue("時限切れ。出ている窓: ${dialogText()}", condition())
    }

    /** 保存を読み終えるだけの間を置く。何も出ない事を確かめる時に使う */
    private fun settle() = repeat(20) { pump() }

    private fun closeNotice() = clickDialogNode("閉じる") { nodeText(it) == "閉じる" }

    @Test
    fun `言葉が無ければ何も出さず、次へ進む`() {
        open()
        waitUntil { nextShown }
        settle()
        assertFalse(noticeShown())
    }

    @Test
    fun `適用範囲だけ残っていて言葉が無い時も何も出さない`() {
        save(always = "", never = "", scope = 1)
        open()
        waitUntil { nextShown }
        settle()
        assertFalse(noticeShown())
    }

    @Test
    fun `登録していた言葉を出し、閉じると3つのキーだけが消えて二度と出ない`() {
        save(always = "面接,-w", never = "ランチ", scope = 2)
        runBlocking { settings.setDefaultSnoozeMinutes(5) }
        open()
        waitUntil { noticeShown() }
        val text = dialogText()
        assertTrue(text, "面接 / -w" in text && "ランチ" in text)
        assertFalse("知らせの間は、次の物を重ねない", nextShown)

        closeNotice()
        waitUntil { nextShown }
        val saved = runBlocking { context.settingsDataStore.data.first() }
        assertNull(saved[SettingsRepository.KEY_ALWAYS_CODES])
        assertNull(saved[SettingsRepository.KEY_NEVER_CODES])
        assertNull(saved[SettingsRepository.KEY_CODE_SCOPE])
        assertEquals(5, saved[SettingsRepository.KEY_SNOOZE])

        close()
        open()
        waitUntil { nextShown }
        settle()
        assertFalse(noticeShown())
    }

    @Test
    fun `読む前に戻るを押しても、知らせと言葉は残る`() {
        save(always = "面接")
        open()
        waitUntil { noticeShown() }
        (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed()
        settle()
        assertTrue(dialogText(), noticeShown())
        assertEquals("面接", runBlocking { context.settingsDataStore.data.first() }[SettingsRepository.KEY_ALWAYS_CODES])
    }

    @Test
    fun `片方の言葉だけなら、無い方の見出しは出さない`() {
        save(never = "ランチ")
        open()
        waitUntil { noticeShown() }
        assertTrue(dialogText(), "鳴らさない言葉: ランチ" in dialogText())
        assertFalse(dialogText(), "鳴らす言葉" in dialogText())
    }

    @Test
    fun `取り込みの確認が出ている間は待ち、許可も頼まない`() {
        save(never = "ランチ")
        open(waits = true)
        settle()
        assertFalse(noticeShown())
        assertFalse(nextShown)
    }

    @Test
    fun `鳴動中は待ち、止まったら出す`() {
        save(never = "ランチ")
        AlarmService.ringingInstanceId.value = "ev:1"
        open()
        settle()
        assertFalse(noticeShown())
        assertFalse(nextShown)
        AlarmService.ringingInstanceId.value = null
        waitUntil { noticeShown() }
    }

    @Test
    fun `アプリを開くと知らせが先に出て、閉じてから許可を頼む`() {
        save(never = "ランチ")
        val asking = context.getString(R.string.ask_later)
        val shown = Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN)).setup()
        controller = shown
        waitUntil { noticeShown() }
        assertFalse(dialogText(), asking in dialogText())
        closeNotice()
        waitUntil { asking in dialogText() }
        assertFalse(noticeShown())
    }
}
