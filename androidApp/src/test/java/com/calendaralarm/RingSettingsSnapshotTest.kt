package com.calendaralarm

import android.app.AlarmManager
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.UserManager
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.data.AlarmRepository
import com.calendaralarm.data.DeviceStorage
import com.calendaralarm.data.RingSettingsSnapshot
import com.calendaralarm.data.RingSettingsSnapshot.Fields
import com.calendaralarm.data.SettingsRepository
import com.calendaralarm.data.SettingsRepository.Settings
import com.calendaralarm.data.calendar.CalendarContractReader
import com.calendaralarm.data.db.AppDatabase
import com.calendaralarm.data.db.ScheduledInstanceEntity
import com.calendaralarm.data.settingsDataStore
import com.calendaralarm.engine.AlarmScheduler
import com.calendaralarm.engine.AlarmService
import com.calendaralarm.shared.model.AlarmInstance
import com.calendaralarm.shared.model.AlarmKind
import com.calendaralarm.shared.model.AlarmState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * 最初のロック解除の前に鳴る時は、設定の写しを読む (#266)。
 * Robolectric はロック中でも通常の領域を読めてしまうので、どちらを読んだかを値の違いで見分ける。
 * アプリ本体の見張りが写しを書き換えないよう、素の Application で動かす
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RingSettingsSnapshotTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val settings = SettingsRepository(context)
    private val snapshot = RingSettingsSnapshot(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Before
    fun setUp() = clearSettings()

    @After
    fun tearDown() {
        scope.cancel()
        setUnlocked(true)
        clearSettings()
    }

    // NOTE: DataStore は同じ JVM の他の試験クラスと共有される
    private fun clearSettings() {
        runBlocking { context.settingsDataStore.edit { it.clear() } }
    }

    private fun setUnlocked(unlocked: Boolean) =
        shadowOf(context.getSystemService(UserManager::class.java)).setUserUnlocked(unlocked)

    private fun writeSnapshot(s: Settings) = assertTrue(snapshot.write(Fields.of(s)))

    /** 全部の欄が既定と違う設定 */
    private val custom = Settings(
        defaultSnoozeMinutes = 7, snoozePresets = listOf(3, 9), alarmVolumePercent = 30, volumeCrescendo = true,
        vibrateWhileRinging = false, ringDurationSec = 45, autoSnooze = true, autoSnoozeMax = 4, muteAll = true,
        defaultSoundUri = "content://sound/1", forceFullScreen = false, largeButtons = true, themeId = "ocean",
        weatherOnAlarmScreen = false, weatherLocation = "Tokyo", ignoreDnd = false, confirmAfterStop = false,
    )

    @Test
    fun `ロック中の forRing は写しを返す`() = runBlocking {
        writeSnapshot(Settings(vibrateWhileRinging = false, alarmVolumePercent = 30))
        settings.setVibrateWhileRinging(true)
        setUnlocked(false)
        assertFalse(settings.forRing().vibrateWhileRinging)
        assertEquals(30, settings.forRing().alarmVolumePercent)
    }

    @Test
    fun `ロック解除済みの forRing は DataStore を返す`() = runBlocking {
        writeSnapshot(Settings(vibrateWhileRinging = false, alarmVolumePercent = 30))
        settings.setVibrateWhileRinging(true)
        assertTrue(settings.forRing().vibrateWhileRinging)
        assertEquals(settings.flow.first(), settings.forRing())
    }

    @Test
    fun `写しが無いロック中の forRing は既定を返す`() = runBlocking {
        settings.setLargeButtons(true)
        setUnlocked(false)
        assertEquals(Settings(), settings.forRing())
    }

    @Test
    fun `watchRingSnapshot は最初の値と変更を写す`() = runBlocking {
        settings.setAlarmVolumePercent(40)
        settings.watchRingSnapshot(scope)
        withTimeout(10_000) { while (snapshot.read().alarmVolumePercent != 40) delay(20) }
        settings.setLargeButtons(true)
        withTimeout(10_000) { while (!snapshot.read().largeButtons) delay(20) }
    }

    @Test
    fun `ロック中の鳴動画面の天気は写しの地名で引く`() = runBlocking {
        writeSnapshot(Settings(weatherOnAlarmScreen = true, weatherLocation = "Tokyo"))
        setUnlocked(false)
        assertEquals("Tokyo", settings.forRing().weatherLocation)
        assertTrue(settings.forRing().weatherOnAlarmScreen)
    }

    @Test
    fun `写しは鳴動に要る欄を全部戻し、既定の音に戻したら前の音を残さない`() {
        writeSnapshot(custom)
        assertEquals(custom, RingSettingsSnapshot(context).read())
        writeSnapshot(custom.copy(defaultSoundUri = null))
        assertEquals(custom.copy(defaultSoundUri = null), RingSettingsSnapshot(context).read())
    }

    @Test
    fun `スヌーズの分数を全部外した事は、ロック中の写しでも空のまま`() {
        writeSnapshot(custom.copy(snoozePresets = emptyList()))
        assertEquals(emptyList<Int>(), RingSettingsSnapshot(context).read().snoozePresets)
    }

    @Test
    fun `写しは端末保護領域に置き、アカウントのメールアドレスを含まない`() {
        writeSnapshot(custom.copy(googleAccountEmails = setOf("someone@example.com")))
        val device = DeviceStorage.deviceContext(context).getSharedPreferences("ring_settings", Context.MODE_PRIVATE)
        assertEquals(17, device.all.size)
        assertFalse(device.all.toString().contains("someone@example.com"))
        assertTrue(context.getSharedPreferences("ring_settings", Context.MODE_PRIVATE).all.isEmpty())
    }

    @Test
    fun `ringFlow はロック中は写しを 1 回だけ流し、解除済みなら変更も流す`() = runBlocking {
        writeSnapshot(custom)
        setUnlocked(false)
        assertEquals(listOf(custom), withTimeout(10_000) { settings.ringFlow.toList() })
        setUnlocked(true)
        assertFalse(settings.ringFlow.first().largeButtons)
        // 鳴動画面は 1 回の購読を続ける。購読し直さずに変更が届くかを見る
        val seen = CopyOnWriteArrayList<Boolean>()
        scope.launch { settings.ringFlow.collect { seen += it.largeButtons } }
        withTimeout(10_000) { while (seen.isEmpty()) delay(20) }
        settings.setLargeButtons(true)
        withTimeout(10_000) { while (seen.last() != true) delay(20) }
        assertFalse(seen.first())
    }

    /** 写しの最初の [failures] 回の書き込みを、端末に書けなかった事にする Context */
    private fun contextFailingWrites(failures: Int): Context {
        val left = AtomicInteger(failures)
        fun failing(real: SharedPreferences.Editor): SharedPreferences.Editor = Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java),
        ) { proxy, method, args ->
            if (method.name == "commit" && left.getAndDecrement() > 0) return@newProxyInstance false
            val result = method.invoke(real, *args.orEmpty())
            if (result is SharedPreferences.Editor) proxy else result
        } as SharedPreferences.Editor
        return object : ContextWrapper(context) {
            override fun createDeviceProtectedStorageContext(): Context =
                object : ContextWrapper(super.createDeviceProtectedStorageContext()) {
                    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                        val real = super.getSharedPreferences(name, mode)
                        return object : SharedPreferences by real {
                            override fun edit(): SharedPreferences.Editor = failing(real.edit())
                        }
                    }
                }
        }
    }

    @Test
    fun `写しを書けなかったら、設定が変わらなくても書き直す`() = runBlocking {
        settings.setAlarmVolumePercent(40)
        SettingsRepository(contextFailingWrites(1)).watchRingSnapshot(scope)
        withTimeout(10_000) { while (snapshot.read().alarmVolumePercent != 40) delay(20) }
    }

    // ---------- 鳴動の経路がロック中に写しを読む ----------

    private fun withRepository(block: suspend (AlarmRepository, AppDatabase) -> Unit) = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            block(
                AlarmRepository(
                    db = db, scheduler = AlarmScheduler(context), calendarReader = CalendarContractReader(context),
                    settings = settings, hasCalendarPermission = { false }, appScope = scope,
                ),
                db,
            )
        } finally {
            db.close()
        }
    }

    private fun event(id: String, at: Long, state: AlarmState) = ScheduledInstanceEntity.of(
        AlarmInstance(
            id = id, triggerAtMillis = at, title = "t", kind = AlarmKind.EVENT,
            eventStartMillis = at + 5 * MINUTE, minutesBefore = 5,
        ),
        state,
    )

    @Test
    fun `ロック中の張り直しは、写しのすべてミュートに従う`() = withRepository { repository, db ->
        db.scheduledInstances().upsert(listOf(event("ev", System.currentTimeMillis() + 60 * MINUTE, AlarmState.PENDING)))
        writeSnapshot(Settings(muteAll = true))
        setUnlocked(false)
        assertEquals(0, repository.rearmPending("boot"))
        assertTrue(shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms.isEmpty())
    }

    @Test
    fun `ロック中の鳴らし直しは、写しのすべてミュートに従う`() = withRepository { repository, db ->
        AlarmService.ringingInstanceId.value = null
        db.scheduledInstances().upsert(listOf(event("ev", System.currentTimeMillis() - MINUTE, AlarmState.FIRED)))
        writeSnapshot(Settings(muteAll = true))
        setUnlocked(false)
        assertEquals(0, repository.rearmWaitingRings(null))
        assertEquals(AlarmState.CANCELLED.name, db.scheduledInstances().byId("ev")?.state)
    }

    @Test
    fun `ロック中に止めた時は、写しの止めた後の確認に従う`() = withRepository { repository, db ->
        db.scheduledInstances().upsert(listOf(event("ev", System.currentTimeMillis(), AlarmState.FIRED)))
        writeSnapshot(Settings(confirmAfterStop = false))
        setUnlocked(false)
        repository.onDismissed("ev")
        assertEquals(listOf("ev"), db.scheduledInstances().all().map { it.id })
    }

    private companion object {
        const val MINUTE = 60_000L
    }
}
