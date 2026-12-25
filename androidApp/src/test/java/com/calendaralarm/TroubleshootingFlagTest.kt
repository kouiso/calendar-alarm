package com.calendaralarm

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assert
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.data.AlarmRepository
import com.calendaralarm.data.SettingsRepository
import com.calendaralarm.data.calendar.CalendarContractReader
import com.calendaralarm.data.db.AppDatabase
import com.calendaralarm.data.db.AuditLogEntity
import com.calendaralarm.engine.AlarmScheduler
import com.calendaralarm.ui.TroubleshootChecks
import com.calendaralarm.ui.TroubleshootingScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #153 の確かめ方「権限OFF → その行が要対応で出る → タップで設定画面へ飛ぶ」を、
 * TroubleshootingScreen を実際に描画して確かめる。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h800dp-xxhdpi")
class TroubleshootingFlagTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private val app: Application = ApplicationProvider.getApplicationContext()
    private var db: AppDatabase? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var controller: ActivityController<ComponentActivity>? = null

    @After
    fun tearDown() {
        // WHY: 画面が記録を読んでいる途中で DB を閉じると、その読み取りが落ちて、関係の無い試験が失敗する
        controller?.pause()?.stop()?.destroy()
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        db?.close()
    }

    private fun show(rowTag: String) {
        // 初回の DataStore 生成と検査パス (AlarmService 等) のクラス読み込みは重い。
        // 表示待ちの壁時計 (waitUntil) の内側で初回コストが走ると CI の共有ランナーで
        // 5s を超え得るため、計測前に先に温めておく
        runBlocking { SettingsRepository(app).flow.first() }
        TroubleshootChecks.collect(app, vibrate = true)

        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build()
        this.db = db
        val repository = AlarmRepository(
            db = db,
            scheduler = AlarmScheduler(app),
            calendarReader = CalendarContractReader(app),
            settings = SettingsRepository(app),
            hasCalendarPermission = { false },
            appScope = scope,
        )
        val shown = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller = shown
        shown.get().setContent {
            MaterialTheme { TroubleshootingScreen(repository, SettingsRepository(app), onBack = {}) }
        }
        // 行は設定の読み込み (DataStore) の後に出る。JVM の最初のテストは描画の準備だけで数秒かかり、
        // 混んだ CI では 5 秒を超えて時間切れになったことがある (#188 の CI)。待つ条件は変えず、上限だけ広げる
        compose.waitUntil(20_000) {
            compose.onAllNodesWithTag(rowTag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun batteryRowOpensTheOptimizationListNotTheDirectRequest() {
        // #212 子 B: 直接の除外の要求 (ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) は
        // 規約違反の候補なのでやめ、省電力の設定の一覧を開く。一覧はアプリ固有の URI を持たない。
        // 並びのデータだけでなく、描画した行を押した時に開く Intent まで確かめる
        val battery = TroubleshootChecks.collect(app, vibrate = true).first { it.key == "battery" }
        assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, battery.fix!!.action)
        assertNull(battery.fix!!.data)

        show("troubleshoot_battery")
        compose.scrollIntoView(hasTestTag("troubleshoot_battery"))
        compose.onNodeWithTag("troubleshoot_battery").performClick()
        compose.settle()

        val started: Intent = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, started.action)
        assertNull(started.data)
    }

    @Test
    fun calendarPermissionOffIsFlaggedAndTapOpensAppDetails() {
        shadowOf(app).denyPermissions(Manifest.permission.READ_CALENDAR)
        show("troubleshoot_calendar")

        compose.onNodeWithTag("troubleshoot_calendar")
            .assertHasClickAction()
            .assert(hasContentDescription("要対応"))
        assertEquals(1, compose.onAllNodesWithText("カレンダー権限がありません").fetchSemanticsNodes().size)

        compose.onNodeWithTag("troubleshoot_calendar").performClick()
        compose.settle()

        val started: Intent = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, started.action)
        assertEquals("package:${app.packageName}", started.dataString)
    }

    @Test
    fun calendarPermissionOnIsNotFlaggedAndTapDoesNothing() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALENDAR)
        show("troubleshoot_calendar")

        compose.onNodeWithTag("troubleshoot_calendar").assertHasNoClickAction()
        assertEquals(1, compose.onAllNodesWithText("カレンダー権限あり").fetchSemanticsNodes().size)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun notificationsOffIsFlaggedAndTapOpensAppNotificationSettings() {
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        show("troubleshoot_notifications")

        compose.onNodeWithTag("troubleshoot_notifications")
            .assertHasClickAction()
            .assert(hasContentDescription("要対応"))

        compose.onNodeWithTag("troubleshoot_notifications").performClick()
        compose.settle()

        val started: Intent = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, started.action)
        assertEquals(app.packageName, started.getStringExtra(Settings.EXTRA_APP_PACKAGE))
    }

    @Test
    fun userChosenDndOffDuringDndIsInfoAndNotClickable() {
        // 「おやすみモード中も鳴らす」を自分で OFF にした人がおやすみモード中に開いた時。開く先が無い参考の行は、
        // 押せる要素にしない (押しても何も起きない行を作らない)
        val settings = SettingsRepository(app)
        kotlinx.coroutines.runBlocking { settings.setIgnoreDnd(false) }
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALARMS)
        try {
            // 一覧は見えている行しか作らない。下の方の行は、先頭の行が出てからそこまで動かして確かめる
            show("troubleshoot_calendar")
            compose.scrollIntoView(hasTestTag("troubleshoot_dnd"))

            // 押せない行は子の読み上げをまとめないので、状態の印は子の要素として確かめる
            compose.onNodeWithTag("troubleshoot_dnd")
                .assertHasNoClickAction()
                .assert(hasAnyDescendant(hasContentDescription("参考")))
            assertEquals(
                1,
                compose.onAllNodesWithText("おやすみモード中なので鳴らさず、通知だけ残します").fetchSemanticsNodes().size,
            )
        } finally {
            nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            kotlinx.coroutines.runBlocking { settings.setIgnoreDnd(true) }
        }
    }


    /** #286 記録を共有: 行をタップ → 全文 (題は伏せる) が出る → 共有で選ぶ画面が開く / キャンセルで閉じる。 */
    @Test
    fun shareLogRowOpensDialogWithMaskedBodyAndShareStartsChooser() {
        show("troubleshoot_calendar")
        runBlocking {
            db!!.auditLog().insert(
                AuditLogEntity(atMillis = 1_000L, action = "ERROR", detail = "歯医者朝活 failed", title = "歯医者朝活"),
            )
        }

        compose.scrollIntoView(hasTestTag("share_log_row"))
        compose.onNodeWithTag("share_log_row").performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("share_log_body").fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNodeWithTag("share_log_body").assertTextContains("titles: hidden", substring = true)
        compose.onNodeWithTag("share_log_body").assert(hasText("歯医者朝活", substring = true).not())
        compose.onNodeWithTag("share_log_body").assertTextContains("[title]", substring = true)

        compose.onNodeWithText(app.getString(R.string.share_log_send)).performClick()
        compose.settle()

        val started: Intent = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, started.action)
        assertEquals(0, compose.onAllNodesWithTag("share_log_body").fetchSemanticsNodes().size)
    }

    @Test
    fun shareLogDialogCancelClosesWithoutSharing() {
        show("troubleshoot_calendar")

        compose.scrollIntoView(hasTestTag("share_log_row"))
        compose.onNodeWithTag("share_log_row").performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("share_log_body").fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNodeWithText(app.getString(R.string.common_cancel)).performClick()
        compose.settle()

        assertEquals(0, compose.onAllNodesWithTag("share_log_body").fetchSemanticsNodes().size)
        assertNull(shadowOf(app).nextStartedActivity)
    }

}
