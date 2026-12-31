package jp.calendaralarm.app

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.data.SettingsRepository
import jp.calendaralarm.app.data.settingsDataStore
import jp.calendaralarm.app.shared.logic.SnoozePresetChoices
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 鳴動画面で選べる分数の保存と読み直し (#217) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SnoozePresetsStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val key = stringPreferencesKey("snooze_presets")

    // NOTE: DataStore は同じ JVM の他の試験クラスと共有される
    private fun clear() {
        runBlocking { context.settingsDataStore.edit { it.clear() } }
    }

    @Before
    fun setUp() = clear()

    @After
    fun tearDown() = clear()

    private suspend fun reread() = SettingsRepository(context).flow.first().snoozePresets

    @Test
    fun `全部外した一覧は読み直しても空のまま`() = runBlocking {
        SettingsRepository(context).setSnoozePresets(emptyList())
        assertEquals(emptyList<Int>(), reread())
    }

    @Test
    fun `キーが無ければ既定の6つ`() = runBlocking {
        assertEquals(listOf(5, 10, 15, 30, 45, 60), reread())
    }

    @Test
    fun `上限を入れる前に9つ選んだ人の値は、読んでも書き換えない`() = runBlocking {
        val saved = "1,5,10,15,20,30,45,60,90"
        context.settingsDataStore.edit { it[key] = saved }
        assertEquals(SnoozePresetChoices.all, reread())
        assertEquals(saved, context.settingsDataStore.data.first()[key])
    }
}
