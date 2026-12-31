package jp.calendaralarm.app

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.core.view.WindowCompat
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import jp.calendaralarm.app.ai.ShareImport
import jp.calendaralarm.app.data.firstOrNullOnFailure
import jp.calendaralarm.app.ui.AgendaScreen
import jp.calendaralarm.app.ui.AlarmEditScreen
import jp.calendaralarm.app.ui.AlarmsScreen
import jp.calendaralarm.app.ui.LocalAppSnackbar
import jp.calendaralarm.app.ui.ManualSyncSnackbarEffect
import jp.calendaralarm.app.ui.NightTabBar
import jp.calendaralarm.app.ui.NightTabItem
import jp.calendaralarm.app.ui.SettingsScreen
import jp.calendaralarm.app.ui.SettingsSection
import jp.calendaralarm.app.ui.SettingsSectionScreen
import jp.calendaralarm.app.ui.TAB_ROUTES
import jp.calendaralarm.app.ui.TimerScreen
import jp.calendaralarm.app.ui.showsTabBar
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val app get() = application as CalendarAlarmApp

    /** メール→予定の通知から来た抽出結果 (JSON)。null でダイアログ非表示。 */
    private val extractedJson = androidx.compose.runtime.mutableStateOf<String?>(null)

    /** 共有シートで受けた本文 (#102)。読み取りが終わると null に戻す。 */
    private val sharedText = androidx.compose.runtime.mutableStateOf<String?>(null)

    /** 共有の読み取りで予定にできなかった時の理由。取り込み画面に出す */
    private val extractedNote = androidx.compose.runtime.mutableStateOf<String?>(null)

    @androidx.annotation.VisibleForTesting
    internal val pendingSharedText: String? get() = sharedText.value

    @androidx.annotation.VisibleForTesting
    internal val pendingExtractedJson: String? get() = extractedJson.value

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_EXTRACTED_EVENT)?.let {
            extractedJson.value = it
            this.intent.removeExtra(EXTRA_EXTRACTED_EVENT)
        }
        takeSharedText(intent)
    }

    /** 共有の本文を一度だけ受け取る。同じプロセス内の作り直しで二度読み取らないよう intent から外す */
    private fun takeSharedText(intent: android.content.Intent?) {
        jp.calendaralarm.app.ai.ShareImport.textFrom(intent)?.let {
            sharedText.value = it
            intent?.action = null
            intent?.removeExtra(android.content.Intent.EXTRA_TEXT)
        }
    }

    override fun onResume() {
        super.onResume()
        jp.calendaralarm.app.ui.DateTimeText.refresh(this)
        // オンボーディングやアプリ設定で後からカレンダー権限が付いた場合に備え、
        // 画面に戻る度に Observer 登録を試す (登録済みなら即リターン)。
        app.ensureCalendarObserver()
        // 通知が届かなかった経路の抽出結果を拾う (通知権限なし端末)
        jp.calendaralarm.app.ai.MailPrintService.consumePending(this)?.let {
            extractedJson.value = it
        }
    }

    // 回転などで作り直されても、読み取り中・確認中の取り込みを失わないよう退避する。
    // 共有の intent は受け取った時点で外しているので、ここで持ち越さないと消える
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        sharedText.value?.let { outState.putString(STATE_SHARED_TEXT, it) }
        extractedJson.value?.let { outState.putString(STATE_EXTRACTED_JSON, it) }
        extractedNote.value?.let { outState.putString(STATE_EXTRACTED_NOTE, it) }
    }

    /**
     * WHY: テーマは上の印を暗い色に固定しているので、ダークでは黒い背景に重なって読めない (#501)。
     * 下の帯は下タブの面と同じ色に見せ、印をその色の上で読める明暗にする。
     * API 35 以上は帯が透明で下タブの面が後ろまで続くので、3ボタン操作の時に OS がかける明るい幕を外す。
     * API 34 以下は帯の後ろに画面が続かず、上はテーマの白、下は OS の黒になるので、色を渡す。
     * 渡さないと、上はダークの明るい印が白の上で、下はライトの暗い印が黒の上で読めない
     */
    private fun matchSystemBars(dark: Boolean, background: Int, surface: Int) {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            @Suppress("DEPRECATION") // API 35 からは効かないが、34 以下で帯の色を決める方法はこれだけ
            window.statusBarColor = background
            @Suppress("DEPRECATION")
            window.navigationBarColor = surface
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // WHY: 解除の知らせより先に画面が開くと、復元の門が閉じたままで再同期が進まない (#266)
        app.startUnlockedWork()
        savedInstanceState?.let { s ->
            sharedText.value = s.getString(STATE_SHARED_TEXT)
            extractedJson.value = s.getString(STATE_EXTRACTED_JSON)
            extractedNote.value = s.getString(STATE_EXTRACTED_NOTE)
        }
        // プロセスが落ちた後の作り直しや履歴からの再開では、外したはずの最初の intent が
        // そのまま戻る。読み取り直すと閉じた・追加済みの取り込みが再び出て予定が二重になるため、
        // 新しく開かれた時だけ intent を読む (続きは上の退避分から戻す)
        if (ShareImport.isFreshLaunch(savedInstanceState, intent)) {
            intent?.getStringExtra(EXTRA_EXTRACTED_EVENT)?.let {
                extractedJson.value = it
                intent?.removeExtra(EXTRA_EXTRACTED_EVENT)
            }
            takeSharedText(intent)
        }
        setContent {
            val dark = isSystemInDarkTheme()
            // recomposition 毎に Flow を作り直すと collectAsState が
            // リセットされるため remember で固定する
            val themeIdFlow = remember { app.container.settings.flow.map { it.themeId } }
            val themeId by themeIdFlow.collectAsState(initial = "default")
            CalendarAlarmTheme(themeId = themeId, darkTheme = dark) {
                val tabSurface = MaterialTheme.colorScheme.surfaceContainerLow.toArgb()
                val background = MaterialTheme.colorScheme.background.toArgb()
                SideEffect { matchSystemBars(dark, background, tabSurface) }
                val bgFlow = remember { app.container.settings.flow.map { it.backgroundImageUri } }
                val bgUri by bgFlow.collectAsState(initial = null)
                AppBackground(bgUri) {

                // 通知権限が無い等でフルスクリーン通知が出せない時でも、
                // アプリを開けば鳴動画面へ辿り着けるようにする (止める手段の確保)。
                androidx.compose.runtime.LaunchedEffect(Unit) {
                    jp.calendaralarm.app.engine.AlarmService.ringingInstanceId.collect { id ->
                        // 「フルスクリーンを強制」OFF なら、アプリを開いていても鳴動画面を勝手に出さない (#153)。
                        // 通知が出せない時だけは止める手段として出す (オーバーレイと同じ判定)
                        val prefs = app.container.settings.flow.firstOrNullOnFailure()
                        val force = prefs?.forceFullScreen ?: true
                        val notificationsOk = runCatching {
                            jp.calendaralarm.app.engine.StopUiPermissions.notificationsUsable(
                                this@MainActivity,
                                prefs?.vibrateWhileRinging ?: true,
                                prefs?.ignoreDnd ?: true,
                            )
                        }.getOrDefault(true)
                        id?.takeIf {
                            jp.calendaralarm.app.engine.StopUiPlan.autoShowStopScreen(force, notificationsOk)
                        }?.let {
                            startActivity(
                                jp.calendaralarm.app.engine.RingingActivity.intent(
                                    this@MainActivity, it,
                                ),
                            )
                        }
                    }
                }
                // 許可はメイン画面の条件にしない。無くてもタイマー・単発アラームは動く
                // (resync が部分動作する設計)。足りない許可は PermissionAsker が1つずつ頼む
                run {
                    // 強制終了→手動再開で AlarmManager の予約が消えるケースに備え、
                    // メイン画面に入る度に予約を再主張する (冪等)。
                    androidx.compose.runtime.LaunchedEffect(Unit) {
                        app.container.repository.resync("app start")
                    }
                    val snackbar = remember { SnackbarHostState() }
                    MainScaffold(app.container.repository, app.container.settings, snackbar)
                    jp.calendaralarm.app.ui.RemovedTitleWordsGate(
                        app.container.settings,
                        waits = sharedText.value != null || extractedJson.value != null,
                    ) {
                        jp.calendaralarm.app.ui.PermissionAsker(app.container.repository, snackbar) { granted ->
                            if (granted == jp.calendaralarm.app.ui.AppPermission.CALENDAR) {
                                app.ensureCalendarObserver()
                                lifecycleScope.launch { app.container.repository.resync("calendar granted") }
                            }
                        }
                    }
                    // 共有→予定 (#102): 本文を読み取ってから、印刷経路と同じ確認ダイアログへ進める
                    sharedText.value?.let { text ->
                        jp.calendaralarm.app.ui.SharedTextImportDialog(
                            text = text,
                            onResult = { ev, note ->
                                sharedText.value = null
                                extractedNote.value = note
                                extractedJson.value = kotlinx.serialization.json.Json.encodeToString(
                                    jp.calendaralarm.app.shared.model.ExtractedEvent.serializer(), ev,
                                )
                            },
                            onCancel = { sharedText.value = null },
                        )
                    }
                    // メール→予定: 抽出結果が届いていれば確認ダイアログを最前面に出す
                    extractedJson.value?.let { json ->
                        val ev = runCatching {
                            kotlinx.serialization.json.Json {
                                ignoreUnknownKeys = true
                            }.decodeFromString<jp.calendaralarm.app.shared.model.ExtractedEvent>(json)
                        }.getOrNull()
                        if (ev != null) {
                            jp.calendaralarm.app.ui.ExtractedEventDialog(
                                event = ev,
                                note = extractedNote.value,
                                onDismiss = {
                                    extractedJson.value = null
                                    extractedNote.value = null
                                },
                                onSaved = {
                                    extractedJson.value = null
                                    extractedNote.value = null
                                    // 新しい予定を即時取り込んでアラーム化する
                                    lifecycleScope.launch {
                                        app.container.repository.resync("event inserted")
                                    }
                                },
                            )
                        }
                    }
                }
                }
            }
        }
    }

    companion object {
        /** MailPrintService が結果を渡す extra キー (ExtractedEvent の JSON)。 */
        const val EXTRA_EXTRACTED_EVENT = "jp.calendaralarm.app.extra.EXTRACTED_EVENT"
        private const val STATE_SHARED_TEXT = "shared_text"
        private const val STATE_EXTRACTED_JSON = "extracted_json"
        private const val STATE_EXTRACTED_NOTE = "extracted_note"
    }
}

/**
 * カスタム背景画像。設定で選んだ画像を全画面の最背面に敷き、
 * 読みやすさ優先でスクリム (薄暗い/薄明るいレイヤ) を被せる。
 */
@Composable
private fun AppBackground(imageUri: String?, content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(initialValue = null, imageUri) {
        value = imageUri
            ?.removePrefix("file://")
            ?.let { path ->
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching {
                        android.graphics.BitmapFactory.decodeFile(path)?.asImageBitmap()
                    }.getOrNull()
                }
            }
    }
    Box(Modifier.fillMaxSize()) {
        bitmap?.let { bmp ->
            Image(
                bitmap = bmp,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
            // 文字を潰さないよう常時スクリムを敷く
            Box(
                Modifier.fillMaxSize().background(
                    if (dark) androidx.compose.ui.graphics.Color(0xD0101016)
                    else androidx.compose.ui.graphics.Color(0xE8F6F6FA),
                ),
            )
        }
        content()
    }
}

private val tabs = listOf(
    NightTabItem(TAB_ROUTES[0], R.string.tab_agenda, Icons.AutoMirrored.Filled.List),
    NightTabItem(TAB_ROUTES[1], R.string.tab_alarms, Icons.Default.Alarm),
    NightTabItem(TAB_ROUTES[2], R.string.tab_timer, Icons.Default.Timer),
    NightTabItem(TAB_ROUTES[3], R.string.tab_settings, Icons.Default.Settings),
)

@Composable
internal fun MainScaffold(
    repository: jp.calendaralarm.app.data.AlarmRepository,
    settings: jp.calendaralarm.app.data.SettingsRepository,
    // WHY: 画面ごとに置くと、タブを替えた時に結果の知らせが消える。許可を頼むシートも同じ所へ出す
    snackbar: SnackbarHostState,
) {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val current = backStack?.destination?.route
    val openPermissions = { nav.navigate("permissions") { launchSingleTop = true } }
    ManualSyncSnackbarEffect(repository, snackbar, onFixPermission = openPermissions)
    jp.calendaralarm.app.ui.EventSwitchSnackbarEffect(repository, snackbar, onFixPermission = openPermissions)

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (showsTabBar(current)) {
                // Night UI: 画面の下に付く帯 (板 .tab。高さ 72・上に hair の線)
                NightTabBar(tabs, current, onSelect = { route ->
                    nav.navigate(route) {
                        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                })
            }
        },
    ) { padding ->
        CompositionLocalProvider(LocalAppSnackbar provides snackbar) {
            NavHost(
                navController = nav,
                startDestination = "agenda",
                modifier = Modifier.padding(padding),
            ) {
                composable("agenda") {
                    AgendaScreen(
                        repository,
                        onOpenPermissions = { nav.navigate("permissions") },
                        onOpenTroubleshooting = { nav.navigate("troubleshoot") },
                    )
                }
                composable("alarms") {
                    AlarmsScreen(
                        repository = repository,
                        settings = settings,
                        onEdit = { id -> nav.navigate("alarm_edit?id=$id") },
                    )
                }
                composable("alarm_edit?id={id}") { entry ->
                    val id = entry.arguments?.getString("id")?.toLongOrNull() ?: 0L
                    AlarmEditScreen(
                        repository = repository,
                        settings = settings,
                        alarmId = id,
                        onDone = { nav.popBackStack() },
                    )
                }
                composable("timer") { TimerScreen(repository, settings) }
                composable("settings") {
                    SettingsScreen(
                        repository, settings,
                        onOpenPermissions = { nav.navigate("permissions") },
                        onOpenTroubleshooting = { nav.navigate("troubleshoot") },
                        // WHY: 続けて2回押すと同じ画面が重なり、戻るを2回押すことになる
                        onOpenSection = { nav.navigate(it.route) { launchSingleTop = true } },
                    )
                }
                composable(SettingsSection.ROUTE_PATTERN) { entry ->
                    val section = SettingsSection.fromKey(entry.arguments?.getString("section"))
                    if (section == null) {
                        LaunchedEffect(Unit) { nav.popBackStack() }
                    } else {
                        SettingsSectionScreen(
                            section,
                            repository,
                            settings,
                            onBack = { nav.popBackStack() },
                            onOpenSection = { nav.navigate(it.route) },
                        )
                    }
                }
                composable("permissions") {
                    val permScope = androidx.compose.runtime.rememberCoroutineScope()
                    jp.calendaralarm.app.ui.PermissionsScreen(
                        onBack = { nav.popBackStack() },
                        onGranted = { p ->
                            if (p == jp.calendaralarm.app.ui.AppPermission.CALENDAR) {
                                permScope.launch { repository.resync("calendar granted") }
                            }
                        },
                    )
                }
                composable("troubleshoot") {
                    jp.calendaralarm.app.ui.TroubleshootingScreen(repository, settings, onBack = { nav.popBackStack() })
                }
            }
        }
    }
}
