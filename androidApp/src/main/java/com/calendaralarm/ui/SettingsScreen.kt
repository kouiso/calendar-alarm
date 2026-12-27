package com.calendaralarm.ui

import androidx.annotation.StringRes
import android.accounts.AccountManager
import android.app.Activity
import android.content.Context
import android.util.Log
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Snooze
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.calendaralarm.R
import com.calendaralarm.data.AlarmRepository
import com.calendaralarm.data.SettingsRepository
import com.calendaralarm.data.db.CalendarPrefEntity
import com.calendaralarm.data.db.AuditLogEntity
import com.calendaralarm.engine.alarmTitle
import com.calendaralarm.shared.logic.AccountRules
import com.calendaralarm.shared.logic.DefaultTitle
import com.calendaralarm.shared.logic.NoticeCheck
import com.calendaralarm.shared.logic.RingRecord
import com.calendaralarm.shared.logic.SettingsPreview
import com.calendaralarm.shared.logic.SnoozePresetChoices
import com.calendaralarm.shared.logic.WeekCalendar
import com.calendaralarm.shared.model.AccountSetting
import com.calendaralarm.shared.model.CalendarSource
import com.calendaralarm.shared.model.EventAction
import com.calendaralarm.shared.model.EventType
import com.calendaralarm.shared.model.InviteFilter
import com.calendaralarm.shared.model.InviteStatus
import com.calendaralarm.ui.theme.AppPalette
import com.calendaralarm.ui.theme.NightBanner
import com.calendaralarm.ui.theme.NightDivider
import com.calendaralarm.ui.theme.NightListCard
import com.calendaralarm.ui.theme.NightShapes
import com.calendaralarm.ui.theme.NightSwitch
import com.calendaralarm.ui.theme.NightTokens
import com.calendaralarm.ui.theme.NightType
import com.calendaralarm.ui.theme.StatusColors
import com.google.android.gms.auth.api.identity.Identity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.isoDayNumber

/**
 * 設定のトップ (板 ⑤ の列1, #211)。鳴る時刻・鳴動の状態・名前の付いた入口・天気・鳴動ログ。
 * 選ぶ行は [SettingsSectionScreen] の下位画面に置く。
 */
@Composable
fun SettingsScreen(
    repository: AlarmRepository,
    settings: SettingsRepository,
    onOpenPermissions: () -> Unit = {},
    onOpenTroubleshooting: () -> Unit = {},
    onOpenSection: (SettingsSection) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val prefs by settings.flow.collectAsState(initial = null)
    val calendars = rememberCalendarList(repository, rememberResumeTick())

    LazyColumn(Modifier.fillMaxSize().padding(16.dp)) {
        // ---- 先頭: 鳴る時刻 (決定8, #121)。選ぶのは「鳴らす時刻」の画面で、ここは結果だけ ----
        item { Spacer(Modifier.height(8.dp)) }
        item { prefs?.let { p -> RingTimePreviewCard(p) } }
        // ---- 鳴動の状態 (前の権限カード) と最近の鳴動記録 (#51 PR3)。#121 の完了条件で先頭は鳴る時刻なので、その直下に置く ----
        item { Spacer(Modifier.height(8.dp)) }
        item {
            RingStatusCard(context, repository, onOpenPermissions, onOpenTroubleshooting, muteAll = prefs?.muteAll == true)
        }
        // ---- 気づきやすさの点検 (#482): 鳴っても気づきにくい設定がある時だけ出す ----
        item { prefs?.let { p -> NoticeCard(context, p, settings, scope) } }
        // ---- 名前の付いた入口と今の値 (板 ⑤ の列1, #211) ----
        item { Spacer(Modifier.height(12.dp)) }
        item { SettingsEntriesCard(prefs, accountCount = calendars.accountCount, onOpen = onOpenSection) }
        item { Spacer(Modifier.height(12.dp)) }
        item { WeatherCard(prefs, settings, scope) }
        // ---- 監査ログ ----
        item { Spacer(Modifier.height(12.dp)) }
        item { AuditLogCard(repository) }
        item { Spacer(Modifier.height(32.dp)) }
    }
}

/** 設定の1枚のカード。行の余白は行が持つ */
@Composable
internal fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), content = content)
    }
}

/** 端末のカレンダーと、カレンダーごとの設定 */
internal class CalendarList {
    var sources by mutableStateOf<List<CalendarSource>>(emptyList())
        private set
    var prefs by mutableStateOf<Map<String, CalendarPrefEntity>>(emptyMap())
        private set
    val accountCount: Int get() = AccountRules.groupByAccount(sources).size

    suspend fun reload(repository: AlarmRepository) {
        sources = repository.calendarSources()
        reloadPrefs(repository)
    }

    suspend fun reloadPrefs(repository: AlarmRepository) {
        prefs = repository.calendarPrefsFlowList().associateBy { it.calendarId }
    }
}

/** 端末の設定でアカウントを足して戻った時も新しいカレンダーが並ぶよう、[resumeTick] が進むたびに読み直す */
@Composable
internal fun rememberCalendarList(repository: AlarmRepository, resumeTick: Int): CalendarList {
    val list = remember { CalendarList() }
    val manualSync by repository.manualSync.collectAsState()
    // 取り込み直しが終わった時も、増えたカレンダーが並ぶよう読み直す
    androidx.compose.runtime.LaunchedEffect(resumeTick, manualSync.finishedAtMillis) {
        try {
            list.reload(repository)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // WHY: 読めずに終わった取り込み直しの後にもここへ来る。投げると画面ごと落ちて、失敗の知らせが見えない
            Log.w("SettingsScreen", "カレンダーを読み直せない: ${e.javaClass.simpleName}")
        }
    }
    return list
}

/** 「鳴らす時刻」の中身 (板 ⑤ の列2, #207) */
@Composable
internal fun RingTimesSettings(p: SettingsRepository.Settings, settings: SettingsRepository) {
    val scope = rememberCoroutineScope()
    var showAddReminder by rememberSaveable { mutableStateOf(false) }
    if (showAddReminder) {
        ExtraReminderDialog(
            existing = p.extraReminderOffsets,
            onDismiss = { showAddReminder = false },
            onAdd = { minutes ->
                scope.launch { settings.setExtraReminderOffsets(p.extraReminderOffsets + minutes) }
                showAddReminder = false
            },
        )
    }
    RingTimeSection(
        // 「カレンダーの通知どおり」の間は、取り込みの保存値に関わらずカレンダーの通知で鳴る
        followCalendar = p.importEventReminders || p.followCalendarReminders,
        minutesBefore = p.defaultMinutesBefore,
        extraOffsets = p.extraReminderOffsets,
        onFollowCalendarChange = { scope.launch { settings.setUseCalendarNotifications(it) } },
        onMinutesBeforeChange = { scope.launch { settings.setDefaultMinutesBefore(it) } },
        onRemoveExtra = { scope.launch { settings.removeExtraReminderOffset(it) } },
        onAddExtra = { showAddReminder = true },
        calendarOnly = p.followCalendarReminders,
        onCalendarOnly = { scope.launch { settings.setFollowCalendarReminders(true) } },
        startSilenced = ringSilenced(p.defaultStartAction, p.muteAll),
        reminderSilenced = ringSilenced(p.defaultReminderAction, p.muteAll),
    )
}

/** 「カレンダー」の中身 */
@Composable
internal fun CalendarSettings(
    prefs: SettingsRepository.Settings?,
    settings: SettingsRepository,
    repository: AlarmRepository,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val resumeTick = rememberResumeTick()
    val calendars = rememberCalendarList(repository, resumeTick)
    val manualSync by repository.manualSync.collectAsState()
    var showAboutImport by rememberSaveable { mutableStateOf(false) }
    if (showAboutImport) AboutImportDialog { showAboutImport = false }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // WHY: 一覧が空の時は中身の無いカードだけが残るので出さない
        if (calendars.sources.isNotEmpty()) {
            AccountCalendarCards(
                groups = AccountRules.groupByAccount(calendars.sources),
                accountSettings = prefs?.accountSettings.orEmpty(),
                calPrefs = calendars.prefs,
                appDefaultMinutes = prefs?.defaultMinutesBefore ?: 0,
                onAccountChange = { account, next -> scope.launch { settings.setAccountSetting(account, next) } },
                onCalendarChange = { calendarId, enabled, minutes, allDay, startA, reminderA ->
                    scope.launch {
                        repository.setCalendarPref(
                            calendarId, enabled, minutes,
                            allDayMinutes = allDay,
                            startAction = startA,
                            reminderAction = reminderA,
                        )
                        calendars.reloadPrefs(repository)
                    }
                },
                googleLinkBroken = prefs?.googleLinkBrokenEmails.orEmpty(),
                followCalendarReminders = prefs?.followCalendarReminders == true,
                defaultStartAction = prefs?.defaultStartAction ?: EventAction.ALARM,
                defaultReminderAction = prefs?.defaultReminderAction ?: EventAction.ALARM,
            )
        }
        CalendarActionsCard(
            status = manualSync,
            nowMillis = remember(resumeTick, manualSync) { System.currentTimeMillis() },
            onAddAccount = { openAddAccount(context) },
            onResync = withPressHaptic { repository.requestManualSync() },
            onAbout = { showAboutImport = true },
        )
    }
}

/** 天気 (設定のトップに置く。板の入口の一覧に無く、行き先の画面が無い) */
@Composable
private fun WeatherCard(
    prefs: SettingsRepository.Settings?,
    settings: SettingsRepository,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val snackbar = LocalAppSnackbar.current
    SettingsCard {
        // 天気。スイッチだけだと何の設定か分からないので名前を付ける (#482)
        IconSettingRow(Icons.Default.WbSunny) {
            Text(stringResource(R.string.settings_weather_title), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.weight(1f))
            NightSwitch(
                checked = prefs?.weatherEnabled ?: true,
                onCheckedChange = { scope.launch { settings.setWeatherEnabled(it) } },
                modifier = Modifier.minimumInteractiveComponentSize(),
            )
        }
        // 天気の地点 (空ならヘッダー/鳴動の天気を出さない)
        IconSettingRow(Icons.Default.WbSunny) {
            var loc by remember(prefs?.weatherLocation) {
                mutableStateOf(prefs?.weatherLocation.orEmpty())
            }
            OutlinedTextField(
                value = loc,
                onValueChange = { loc = it },
                label = { Text(stringResource(R.string.settings_weather_location_title)) },
                placeholder = { Text(stringResource(R.string.settings_weather_location_hint)) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = {
                    // WHY: 保存を待つ間も欄は書き替えられる。後で読むと、保存した物と違う言葉を出す
                    val saved = loc
                    scope.launch {
                        settings.setWeatherLocation(saved)
                        snackbar?.showSnackbar(
                            resources.getString(
                                if (saved.isBlank()) R.string.settings_weather_cleared else R.string.settings_weather_saved,
                            ),
                        )
                    }
                },
            ) { Text(stringResource(R.string.common_save)) }
        }
        // ヘッダー予報。何が変わるかを一行で添える (#482)
        IconSettingRow(Icons.Default.WbSunny) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(stringResource(R.string.settings_weather_header), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(R.string.settings_weather_header_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            NightSwitch(
                checked = prefs?.weatherHeaderEnabled ?: true,
                onCheckedChange = { scope.launch { settings.setWeatherHeaderEnabled(it) } },
                modifier = Modifier.minimumInteractiveComponentSize(),
            )
        }
        // 鳴動画面の天気
        IconSettingRow(Icons.Default.WbSunny) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(stringResource(R.string.settings_weather_ringing_screen), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(R.string.settings_weather_alarm_screen_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            NightSwitch(
                checked = prefs?.weatherOnAlarmScreen ?: true,
                onCheckedChange = { scope.launch { settings.setWeatherOnAlarmScreen(it) } },
                modifier = Modifier.minimumInteractiveComponentSize(),
            )
        }
        // Open-Meteo の利用条件（CC-BY 4.0）が求める出典の表示。天気を切っていても出す（#448）
        Text(
            stringResource(R.string.weather_attribution),
            style = MaterialTheme.typography.bodySmall.copy(
                textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline,
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(top = 4.dp)
                .testTag("weather_attribution")
                // CC-BY 4.0 の出典は提供元へのリンクを要求するのでタップで開けるようにする
                .clickable {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse("https://open-meteo.com/")),
                    )
                },
        )
    }
}

@Composable
private fun AuditLogCard(repository: AlarmRepository) {
    val audit by repository.auditFlow(50).collectAsState(initial = emptyList())
    var logExpanded by remember { mutableStateOf(false) }
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { logExpanded = !logExpanded }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Default.List,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    stringResource(R.string.settings_ring_log_title),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    if (audit.isEmpty()) {
                        stringResource(R.string.settings_summary_none)
                    } else {
                        pluralStringResource(R.plurals.settings_ring_log_count, audit.size, audit.size)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Icon(
                    if (logExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = stringResource(if (logExpanded) R.string.common_collapse else R.string.common_expand),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (logExpanded) {
                Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 8.dp)) {
                    audit.forEach { log -> AuditRow(log) }
                }
            }
        }
    }
}

/** 先頭に小さなアイコン、その右に操作を並べる行。ラベル文は置かない。 */
@Composable
// 設定画面内で共有するアイコン付き行 (通知ルールカードからも使う)
internal fun IconSettingRow(icon: ImageVector, content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) { content() }
    }
}

/**
 * 設定の先頭「鳴動の状態」(#51 PR3)。前の権限カードをここへ移して名前を変えた。
 * 予定画面と同じ1行の状態、足りない許可と端末の設定、テストで鳴らす、最近の鳴動3件を1枚に置く。
 * 足りない物がある時だけ項目の一覧を開いておく。テストで鳴らすは全部 OK の時も押せる。
 */
@Composable
private fun RingStatusCard(
    context: Context,
    repository: AlarmRepository,
    onOpenPermissions: () -> Unit,
    onOpenTroubleshooting: () -> Unit,
    muteAll: Boolean = false,
) {
    val activity = context as? Activity
    val tick = rememberResumeTick()
    val perms = remember(tick) { probePermissions(context) }
    // 許可ではないが「鳴ったはずが無音」「止められて鳴らない」の多い原因なので同じ一覧で見せる
    val volumeOk = remember(tick) { alarmVolumeOk(context) }
    val batteryOk = remember(tick) {
        context.getSystemService(PowerManager::class.java)
            ?.isIgnoringBatteryOptimizations(context.packageName) ?: true
    }
    val pendingFlow = remember { repository.pendingFlow() }
    val pending by pendingFlow.collectAsState(initial = emptyList())
    // 予定画面と同じ数え方 (鳴動ログの「鳴らず」を鳴動時刻の24時間で数える)
    val missedFlow = remember(tick) { repository.recentMissedFlow() }
    val recentMissed by missedFlow.collectAsState(initial = 0)
    val status = com.calendaralarm.shared.logic.RingStatus.summarize(
        missingPermissions = perms.count { !it.value },
        recentMissed = recentMissed,
        hasNextAlarm = pending.isNotEmpty(),
        alarmMuted = !volumeOk,
        allMuted = muteAll,
    )
    val ngCount = perms.count { !it.value } + listOf(volumeOk, batteryOk).count { !it }
    var expanded by remember(ngCount > 0) { mutableStateOf(ngCount > 0) }
    // 停止・スヌーズ・鳴らずだけを、種類で絞ってから3件取る
    val recentFlow = remember { repository.recentRingLogFlow(3) }
    val recent by recentFlow.collectAsState(initial = emptyList())
    // 各行に止め方と秒数を添えるための鳴動の終わりの記録 (#481)
    val ringEndFlow = remember { repository.recentRingEndFlow() }
    val ringEnds by ringEndFlow.collectAsState(initial = emptyList())
    var showAll by remember { mutableStateOf(false) }
    val statusColor = when (status.kind) {
        com.calendaralarm.shared.logic.RingStatus.Kind.READY -> StatusColors.ok
        com.calendaralarm.shared.logic.RingStatus.Kind.NO_ALARM -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> StatusColors.warn
    }

    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Default.VerifiedUser,
                    contentDescription = null,
                    tint = statusColor,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_health_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(ringStatusLine(status), style = MaterialTheme.typography.bodyMedium, color = statusColor)
                }
                Icon(
                    if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = stringResource(if (expanded) R.string.settings_health_collapse else R.string.settings_health_expand),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (expanded) {
                Column(Modifier.padding(start = 14.dp, end = 14.dp)) {
                    perms.forEach { (p, ok) ->
                        HealthRow(stringResource(p.label), ok) {
                            val pkg = Uri.parse("package:${context.packageName}")
                            when (p) {
                                AppPermission.NOTIFY -> activity?.startActivity(
                                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                                )
                                AppPermission.EXACT -> if (Build.VERSION.SDK_INT >= 31) {
                                    activity?.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg))
                                }
                                AppPermission.FULL_SCREEN -> if (Build.VERSION.SDK_INT >= 34) {
                                    activity?.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkg))
                                }
                                // カレンダーは OS のダイアログで頼むので、頼む流れのある権限画面へ
                                AppPermission.CALENDAR -> onOpenPermissions()
                            }
                        }
                    }
                    HealthRow(stringResource(R.string.settings_health_alarm_volume), volumeOk) {
                        activity?.startActivity(Intent(Settings.ACTION_SOUND_SETTINGS))
                    }
                    HealthRow(stringResource(R.string.settings_health_battery), batteryOk) {
                        openBatteryOptimizationList(activity)
                    }
                    if (!batteryOk) {
                        Text(
                            stringResource(R.string.settings_health_oem_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
            // 断った許可を後から直す入口。全部許可と項目ごとのスイッチは権限画面に置く
            TextButton(
                onClick = onOpenPermissions,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
            ) { Text(stringResource(R.string.settings_health_open_permissions)) }
            TextButton(
                onClick = onOpenTroubleshooting,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
            ) { Text(stringResource(R.string.trouble_title)) }
            // 鳴らない時の最終確認: 実際に10秒後に鳴らして経路全体を確かめる。全部 OK の時も出す
            val testScope = rememberCoroutineScope()
            val snackbar = LocalAppSnackbar.current
            val screen = LocalLifecycleOwner.current
            TestRingButton(
                onRing = { onRefused ->
                    testScope.launch { scheduleTestRing(repository, context, snackbar, screen, onRefused) }
                },
                modifier = Modifier.padding(horizontal = 6.dp),
            )
            Row(
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.settings_ring_log_recent),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { showAll = true }) { Text(stringResource(R.string.settings_ring_log_see_all)) }
            }
            Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp)) {
                if (recent.isEmpty()) {
                    Text(
                        stringResource(R.string.settings_ring_log_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                recent.forEach { RingLogRow(it, ringEndFor(it, ringEnds)) }
            }
        }
    }
    if (showAll) RingLogDialog(repository, onDismiss = { showAll = false })
}

/**
 * 最近の鳴動の行に対応する鳴動の終わりの記録 (#481)。同じ予約の id で、行の前後
 * [RING_END_MATCH_MS] 以内に書かれた中で一番近い物。鳴り始める前に止めた行などは無い (null)
 */
internal fun ringEndFor(log: AuditLogEntity, ringEnds: List<AuditLogEntity>): RingRecord.Parsed? {
    val id = log.instanceId ?: return null
    return ringEnds
        .filter { it.instanceId == id && kotlin.math.abs(it.atMillis - log.atMillis) <= RING_END_MATCH_MS }
        // 同じ id で時刻だけ変えた予約 (通知アラームの出し直し) の前の回と結ばないよう、鳴動時刻もそろえる。
        // 予約の行が消えて時刻を持たない終わりの記録は id と時刻の近さだけで結ぶ
        .filter { it.triggerAtMillis == null || it.triggerAtMillis == log.triggerAtMillis }
        .minByOrNull { kotlin.math.abs(it.atMillis - log.atMillis) }
        ?.let { RingRecord.parse(it.detail) }
}

/** 停止の行と鳴動の終わりの記録を結ぶ時刻の幅。どちらも停止の直後に書くので1分あれば足りる */
private const val RING_END_MATCH_MS = 60_000L

/** 止め方の1行 (例: 「2秒で通知を払って停止・ロック中・気づいていないかも」) */
@Composable
private fun ringEndText(end: RingRecord.Parsed): String {
    val how = stringResource(
        when (end.how) {
            RingRecord.How.SCREEN -> R.string.ring_end_how_screen
            RingRecord.How.OPEN_SOURCE -> R.string.ring_end_how_open_source
            RingRecord.How.OVERLAY -> R.string.ring_end_how_overlay
            RingRecord.How.NOTIF_BUTTON -> R.string.ring_end_how_notif_button
            RingRecord.How.NOTIF_SWIPE -> R.string.ring_end_how_notif_swipe
            RingRecord.How.SNOOZE_SCREEN -> R.string.ring_end_how_snooze_screen
            RingRecord.How.SNOOZE_OVERLAY -> R.string.ring_end_how_snooze_overlay
            RingRecord.How.AUTO_SNOOZE -> R.string.ring_end_how_auto_snooze
            RingRecord.How.TIMEOUT -> R.string.ring_end_how_timeout
            RingRecord.How.OTHER -> R.string.ring_end_how_other
        },
    )
    val sec = end.sec.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    val head = if (end.how.byItself) {
        stringResource(R.string.ring_end_by_itself, sec, how)
    } else {
        stringResource(R.string.ring_end_after_sec, sec, how)
    }
    val parts = listOfNotNull(
        head,
        stringResource(R.string.ring_end_locked).takeIf { end.lockedEnd && !end.how.byItself },
        when (end.noticed) {
            RingRecord.Noticed.NO -> stringResource(R.string.ring_end_noticed_no)
            RingRecord.Noticed.LIKELY_NO -> stringResource(R.string.ring_end_noticed_likely_no)
            RingRecord.Noticed.YES -> null
        },
    )
    return parts.joinToString(stringResource(R.string.ring_end_sep))
}

/** 最近の鳴動1行: 鳴るはずだった時刻 + 色付きラベル + 予定名。止め方の記録があれば下に添える (#481) */
@Composable
private fun RingLogRow(log: AuditLogEntity, end: RingRecord.Parsed? = null) {
    Column(Modifier.fillMaxWidth()) {
        RingLogHead(log)
        if (end != null) {
            Text(
                ringEndText(end),
                style = MaterialTheme.typography.bodySmall,
                color = if (end.noticed == RingRecord.Noticed.YES) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    StatusColors.warn
                },
                modifier = Modifier.padding(start = 88.dp, bottom = 2.dp),
            )
        }
    }
}

@Composable
internal fun RingLogHead(log: AuditLogEntity) {
    val (label, fg, bg) = when (log.action) {
        "DISMISS" -> Triple(stringResource(R.string.settings_ring_log_dismissed), StatusColors.ok, StatusColors.ok.copy(alpha = 0.14f))
        "MISS" -> Triple(stringResource(R.string.settings_ring_log_missed), StatusColors.warn, StatusColors.warnBackground)
        else -> Triple(stringResource(R.string.settings_ring_log_snoozed), MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.surfaceVariant)
    }
    val time = DateTimeText.dateTime(LocalContext.current, DatePattern.SHORT_DATE, log.triggerAtMillis ?: log.atMillis)
    val timeText = @Composable {
        Text(
            time,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            // WHY: 12時間表記の「12/16 10:44 PM」は 88 に入らない
            modifier = Modifier.widthIn(min = 88.dp).padding(end = 4.dp),
        )
    }
    val labelAndTitle = @Composable {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            modifier = Modifier
                .background(bg, RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 2.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            // WHY: null は題が分からない行。題の無い鳴動 (空) と違い、既定の題を出すと嘘になる
            log.title?.let { alarmTitle(it, DefaultTitle.kindOfInstanceId(log.instanceId)) }.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
    }
    val timeWidth = widestText(listOf(time), MaterialTheme.typography.bodySmall)
    val labelWidth = widestText(listOf(label), MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold))
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        // WHY: 大きい文字では日時だけで行が埋まり、札が1文字ずつ折れて題が消える。題に 48 残らない時は日時を上の段に出す
        val stacked = maxOf(88.dp, timeWidth + 4.dp) + labelWidth + 24.dp + 48.dp > maxWidth
        if (stacked) {
            Column {
                timeText()
                Row(verticalAlignment = Alignment.CenterVertically) { labelAndTitle() }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                timeText()
                labelAndTitle()
            }
        }
    }
}

/** 「すべて見る」: 鳴動ログに残っている (30日分) 停止・スヌーズ・鳴らずを新しい順に全部 */
@Composable
private fun RingLogDialog(repository: AlarmRepository, onDismiss: () -> Unit) {
    val allFlow = remember { repository.recentRingLogFlow(Int.MAX_VALUE) }
    val all by allFlow.collectAsState(initial = emptyList())
    val ringEndFlow = remember { repository.recentRingEndFlow(Int.MAX_VALUE) }
    val ringEnds by ringEndFlow.collectAsState(initial = emptyList())
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) } },
        title = { Text(stringResource(R.string.settings_ring_history_title)) },
        text = {
            LazyColumn {
                if (all.isEmpty()) item { Text(stringResource(R.string.settings_ring_log_empty)) }
                items(all.size) { RingLogRow(all[it], ringEndFor(all[it], ringEnds)) }
            }
        },
    )
}

@Composable
private fun HealthRow(label: String, ok: Boolean, onFix: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        if (ok) {
            Text("OK", color = StatusColors.ok, fontWeight = FontWeight.Bold)
        } else {
            Text(
                stringResource(R.string.common_open_settings),
                color = StatusColors.warn,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.clickable(onClick = onFix),
            )
        }
    }
}

/**
 * カレンダー1行。既定は折り畳み (色・名前・サマリ・スイッチのみ)。
 * タップで鳴動タイミング/終日時刻のチップ群が展開する。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CalendarRow(
    cal: CalendarSource,
    pref: CalendarPrefEntity?,
    defaultMinutes: Int,
    onChange: (enabled: Boolean, minutesBefore: Int?, allDayMinutes: Int?,
               startAction: EventAction?, reminderAction: EventAction?) -> Unit,
    /** 何分前を選んでいない時に「カレンダーの通知どおり」で鳴るか */
    defaultFollowsCalendar: Boolean = false,
    /** このカレンダーで選んでいない時に効く、アプリ全体の鳴らし方 */
    defaultStartAction: EventAction = EventAction.ALARM,
    defaultReminderAction: EventAction = EventAction.ALARM,
    /** アカウントごと止めている間は、保存した状態を見せるだけで変えさせない */
    accountStopped: Boolean = false,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val enabled = pref?.enabled ?: true
    // 鳴らし方の3択の言葉は予定の詳細と両 OS でそろえる (#224)
    val actionLabels = listOf(
        EventAction.ALARM to stringResource(R.string.action_alarm),
        EventAction.NOTIFY to stringResource(R.string.action_notify),
        EventAction.MUTE to stringResource(R.string.action_mute),
    )
    val muteLabel = stringResource(R.string.action_mute)
    // 保存するのはこのカレンダーで選んだ値だけ (null = 既定に従う)。表示は既定で埋めた値を出す。
    // 埋めた値を保存すると、スイッチを触っただけでアカウントの既定が効かなくなる (#74)
    val chosenMinutes = pref?.minutesBefore
    val minutes = chosenMinutes ?: defaultMinutes
    val allDay = pref?.allDayMinutes ?: 540
    val startAction = pref?.startAction.toActionOr(defaultStartAction)
    val reminderAction = pref?.reminderAction.toActionOr(defaultReminderAction)

    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(
            if (accountStopped) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // NOTE: スイッチは押せない時に自分で薄くなる。行ごと薄くすると二重に掛かり、ON か OFF かが見えなくなる
            val dim = if (accountStopped) 0.5f else 1f
            Box(
                Modifier.size(10.dp).alpha(dim)
                    .background(Color(cal.color), CircleShape),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f).padding(end = 8.dp).alpha(dim)) {
                Text(cal.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                Text(
                    buildString {
                        append(cal.accountName)
                        if (enabled) {
                            append("  ·  ")
                            append(leadLabel(minutes))
                            append(" · ")
                            append(
                                stringResource(
                                    R.string.settings_calendar_row_all_day,
                                    if (allDay < 0) muteLabel else DateTimeText.clock(LocalContext.current, allDay),
                                ),
                            )
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            NightSwitch(
                checked = enabled,
                onCheckedChange = { onChange(it, chosenMinutes, null, null, null) },
                modifier = if (accountStopped) {
                    val stoppedLabel = stringResource(R.string.settings_calendar_switch_stopped, cal.name)
                    Modifier.minimumInteractiveComponentSize().semantics { contentDescription = stoppedLabel }
                } else {
                    Modifier.minimumInteractiveComponentSize()
                },
                enabled = !accountStopped,
            )
            if (!accountStopped) {
                Icon(
                    if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = stringResource(if (expanded) R.string.common_collapse else R.string.common_expand),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        AnimatedVisibility(enabled && expanded && !accountStopped) {
            Column(Modifier.padding(start = 20.dp, top = 6.dp)) {
                FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically) {
                    MinutesBeforeLabel()
                    // 「既定」はアカウントの既定 (無ければアプリの既定) に戻す
                    FilterChip(
                        selected = chosenMinutes == null,
                        onClick = { onChange(true, null, null, null, null) },
                        label = {
                            // WHY: 英語と大きい文字では1行に入らない。行数を止めると「何分前」が切れるので折り返す
                            Text(stringResource(R.string.settings_default_minutes_label, leadLabel(defaultMinutes)))
                        },
                        modifier = Modifier.padding(end = 4.dp),
                    )
                    listOf(0, 5, 10, 15, 30).forEach { m ->
                        FilterChip(
                            selected = chosenMinutes == m,
                            onClick = { onChange(true, m, null, null, null) },
                            label = { Text(leadLabel(m), maxLines = 1) },
                            modifier = Modifier.padding(end = 4.dp),
                        )
                    }
                }
                FlowRow(Modifier.padding(top = 4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.settings_calendar_all_day_title),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                    listOf(-1, 480, 540, 720).forEach { v ->
                        FilterChip(
                            selected = allDay == v,
                            onClick = { onChange(true, chosenMinutes, v, null, null) },
                            label = { Text(if (v < 0) muteLabel else DateTimeText.clock(LocalContext.current, v), maxLines = 1) },
                            modifier = Modifier.padding(end = 4.dp),
                        )
                    }
                }
                // NOTE: 「カレンダーの通知どおり」の時、通知の無い予定は終日の時刻そのものに鳴る
                val previewLead = if (chosenMinutes == null && defaultFollowsCalendar) 0 else minutes
                if (startAction != EventAction.MUTE) AllDayPreview(allDay, previewLead, Modifier.padding(top = 8.dp))
                // 開始時 / リマインダーそれぞれの既定アクション。見出しは役割が分かる名前にする (#224)
                FlowRow(Modifier.padding(top = 4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.action_label_start),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                    actionLabels.forEach { (a, label) ->
                        FilterChip(
                            selected = startAction == a,
                            onClick = { onChange(true, chosenMinutes, null, a, null) },
                            label = { Text(label, maxLines = 1) },
                            modifier = Modifier.padding(end = 4.dp),
                        )
                    }
                }
                FlowRow(Modifier.padding(top = 4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.action_label_reminder),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                    actionLabels.forEach { (a, label) ->
                        FilterChip(
                            selected = reminderAction == a,
                            onClick = { onChange(true, chosenMinutes, null, null, a) },
                            label = { Text(label, maxLines = 1) },
                            modifier = Modifier.padding(end = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun String?.toActionOr(fallback: EventAction): EventAction =
    this?.let { runCatching { EventAction.valueOf(it) }.getOrNull() } ?: fallback

/** 「鳴らし方」の中身。予定の開始と「○分前」の通知の既定と、止めた後の確認 (#483) */
@Composable
internal fun RingActionSettings(
    p: SettingsRepository.Settings,
    settings: SettingsRepository,
    onOpenCalendars: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // 鳴らし方の3択の言葉は予定の詳細と両 OS でそろえる (#224)
    val actionLabels = listOf(
        EventAction.ALARM to stringResource(R.string.action_alarm),
        EventAction.NOTIFY to stringResource(R.string.action_notify),
        EventAction.MUTE to stringResource(R.string.action_mute),
    )
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsCard {
            Column(
                Modifier.padding(horizontal = 2.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ActionChoice(
                    title = stringResource(R.string.action_label_start),
                    actions = actionLabels,
                    selected = p.defaultStartAction,
                    onSelect = { scope.launch { settings.setDefaultStartAction(it) } },
                )
                ActionChoice(
                    title = stringResource(R.string.action_label_reminder),
                    actions = actionLabels,
                    selected = p.defaultReminderAction,
                    onSelect = { scope.launch { settings.setDefaultReminderAction(it) } },
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
        ActionLegend()
        ActionOverrideCard(onOpenCalendars)
        SettingsCard {
            // 予定のアラームを止めた後の確認と鳴り直し (#483)
            ConfirmAfterStopRow(
                checked = p.confirmAfterStop,
                onChange = { on ->
                    // 画面を閉じても保存と取り消しが途中で止まらないよう、アプリ寿命のスコープで行う
                    val container = (context.applicationContext as? com.calendaralarm.CalendarAlarmApp)?.container
                    (container?.appScope ?: scope).launch {
                        settings.setConfirmAfterStop(on)
                        // 切ったら、前に予約した鳴り直しも鳴らさない
                        if (!on) container?.repository?.cancelStopConfirms()
                    }
                },
            )
        }
    }
}

/** 鳴らし方の3択と、どの時刻に効くかの見出し */
@Composable
private fun ActionChoice(
    title: String,
    actions: List<Pair<EventAction, String>>,
    selected: EventAction,
    onSelect: (EventAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            title,
            style = NightType.rowTitle,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        NightSegment(
            labels = actions.map { it.second },
            selected = actions.indexOfFirst { it.first == selected },
            onSelect = { onSelect(actions[it].first) },
            modifier = Modifier.fillMaxWidth(),
            stackWhenTight = true,
        )
    }
}

/** 3つの鳴らし方で何が起きるか (板 ⑤ の列3 の .prev) */
@Composable
private fun ActionLegend() {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .clip(NightShapes.banner)
            .background(NightTokens.raised)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LegendRow(R.string.action_alarm, R.string.settings_actions_legend_alarm, scheme.primary)
        LegendRow(R.string.action_notify, R.string.settings_actions_legend_notify, NightTokens.google)
        LegendRow(R.string.action_mute, R.string.settings_actions_legend_mute, scheme.onSurfaceVariant)
    }
}

@Composable
private fun LegendRow(@StringRes name: Int, @StringRes result: Int, color: Color) {
    FlowRow(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(name), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = color)
        Text(stringResource(result), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** ここで選んだ鳴らし方を、カレンダーや予定ごとに変える場所の案内 */
@Composable
private fun ActionOverrideCard(onOpenCalendars: () -> Unit) {
    NightListCard {
        OverrideRow(
            R.string.settings_actions_per_calendar_title,
            R.string.settings_actions_per_calendar_note,
            Modifier.clickable(role = Role.Button, onClick = onOpenCalendars),
        ) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        NightDivider()
        OverrideRow(R.string.settings_actions_per_event_title, R.string.settings_actions_per_event_note)
    }
}

@Composable
private fun OverrideRow(
    @StringRes title: Int,
    @StringRes note: Int,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), style = NightType.rowTitle, color = MaterialTheme.colorScheme.onSurface)
            Text(stringResource(note), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing()
    }
}

/** 「鳴らす予定」の中身。招待の返事・予定の種類・Google 連携 */
@Composable
internal fun RingTargetSettings(
    prefs: SettingsRepository.Settings,
    settings: SettingsRepository,
    repository: AlarmRepository,
) {
    val scope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsCard {
            // 招待予定フィルタ
            SettingHeading(stringResource(R.string.settings_invite_filter_title))
            SettingHint(stringResource(R.string.settings_invite_filter_hint))
            InviteFilterRow(prefs.inviteFilter) { s ->
                scope.launch { settings.toggleInviteStatus(s) }
            }
        }
        SettingsCard {
            // 鳴らす予定の種類と「予定なし」を一か所でまとめて切り替える (#79)
            EventTypeRingSwitches(
                filter = prefs.eventTypeFilter,
                // Google 連携が無い時、種類は予定のタイトルから推定するしかない (OS のカレンダーに種類の列が無い)
                guessedFromTitle = prefs.googleAccountEmails.isEmpty(),
                onToggleType = { t -> scope.launch { settings.toggleEventType(t) } },
                onToggleFree = { v -> scope.launch { settings.setRingFree(v) } },
            )
            // Googleカレンダー連携 (eventType を API の正本から取得)。
            // OS の画面でアカウントを選び、そのアカウントにイベント読取の同意を求めてから登録する
            val googleContext = LocalContext.current
            var pendingGoogleEmail by rememberSaveable { mutableStateOf<String?>(null) }
            val linkGoogleAccount: (String) -> Unit = { email ->
                scope.launch {
                    settings.addGoogleAccount(email)
                    repository.resync("google-link")
                }
            }
            val googleConsentLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.StartIntentSenderForResult()
            ) { res ->
                val email = pendingGoogleEmail
                pendingGoogleEmail = null
                // 同意画面で戻る・拒否した時は登録しない (トークンが取れないアカウントを連携中に見せないため)
                val granted = res.resultCode == Activity.RESULT_OK && runCatching {
                    Identity.getAuthorizationClient(googleContext).getAuthorizationResultFromIntent(res.data)
                }.isSuccess
                if (granted && email != null) linkGoogleAccount(email)
            }
            val googleChooserLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.StartActivityForResult()
            ) { res ->
                res.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)?.let { email ->
                    Identity.getAuthorizationClient(googleContext)
                        .authorize(com.calendaralarm.data.calendar.GoogleCalendarTypes.authorizationRequest(email))
                        .addOnSuccessListener { result ->
                            val consent = result.pendingIntent
                            if (result.hasResolution() && consent != null) {
                                pendingGoogleEmail = email
                                googleConsentLauncher.launch(IntentSenderRequest.Builder(consent.intentSender).build())
                            } else {
                                // 以前に同意済みなら同意画面は出ないので、そのまま登録する
                                linkGoogleAccount(email)
                            }
                        }
                }
            }
            // 連携は複数アカウント持てる (#74)。アカウントごとに解除できる
            prefs.googleAccountEmails.sorted().forEach { email ->
                GoogleLinkRow(
                    email = email,
                    broken = email.isIn(prefs.googleLinkBrokenEmails),
                    onRelink = {
                        googleChooserLauncher.launch(com.calendaralarm.data.calendar.GoogleCalendarTypes.accountChooserIntent())
                    },
                    onUnlink = { scope.launch { settings.removeGoogleAccount(email) } },
                )
            }
            IconSettingRow(Icons.Default.AccountCircle) {
                Text(
                    stringResource(if (prefs.googleAccountEmails.isEmpty()) R.string.settings_google_not_linked else R.string.settings_google_link_another),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = {
                    // OS の選択画面は毎回アカウントを選ばせるので、別アカウントもここから足せる
                    googleChooserLauncher.launch(com.calendaralarm.data.calendar.GoogleCalendarTypes.accountChooserIntent())
                }) { Text(stringResource(R.string.settings_google_link)) }
            }
        }
    }
}

@Composable
private fun AuditRow(log: AuditLogEntity) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            DateTimeText.dateTime(LocalContext.current, DatePattern.SHORT_DATE, log.atMillis, DatePattern.TIME_SECONDS),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 8.dp),
        )
        Text(
            log.action,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(end = 8.dp),
        )
        Text(
            log.detail,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

internal const val SOUND_FAILED_BANNER_TAG = "sound-failed-banner"

/** 続けて読む許可を取れない音のファイルを選んだ時の知らせ (p146.dc.html 列3)。visible が false なら何も描かない */
@Composable
internal fun SoundSelectionFailedBanner(visible: Boolean, modifier: Modifier = Modifier) {
    if (!visible) return
    NightBanner(
        message = stringResource(R.string.settings_sound_access_lost),
        containerColor = StatusColors.warnBackground,
        contentColor = StatusColors.warn,
        modifier = modifier.fillMaxWidth().testTag(SOUND_FAILED_BANNER_TAG),
    )
}

/** 「音」の中身。音量・音・徐々に上げる・バイブ・持続時間・おやすみモード・一括ミュート */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SoundSettings(p: SettingsRepository.Settings, settings: SettingsRepository) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // 通知ポリシーへのアクセス許可は設定アプリで変わるので、画面に戻った時に読み直す
    val policyTick = rememberResumeTick()
    val policyGranted = remember(policyTick) { com.calendaralarm.engine.readPolicyAccessGranted(context) }
    var soundSelectionFailed by remember { mutableStateOf(false) }
    val soundPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                soundSelectionFailed = !settings.selectDefaultSound(uri)
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsCard {
            // アラーム音量 (0 = 端末のアラーム音量に従う)
            IconSettingRow(Icons.Default.VolumeUp) {
                Text(
                    if (p.alarmVolumePercent <= 0) stringResource(R.string.settings_sound_volume_system)
                    else stringResource(R.string.settings_sound_volume_percent, p.alarmVolumePercent),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Slider(
                value = p.alarmVolumePercent.coerceIn(0, 100) / 100f,
                onValueChange = { v ->
                    scope.launch { settings.setAlarmVolumePercent((v * 100).toInt()) }
                },
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            // 360dp でも「選ぶ」が押し出されないよう、表示と操作を行で分けて操作は折り返す
            IconSettingRow(Icons.Default.Notifications) {
                Text(
                    stringResource(if (p.defaultSoundUri == null) R.string.settings_sound_default else R.string.settings_sound_custom),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FlowRow(
                Modifier.fillMaxWidth().padding(start = 32.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = p.defaultSoundUri != null,
                    onClick = { soundPicker.launch(arrayOf("audio/*")) },
                    label = { Text(stringResource(R.string.settings_sound_pick), maxLines = 1) },
                )
                if (p.defaultSoundUri != null) {
                    FilterChip(
                        selected = false,
                        onClick = {
                            scope.launch { settings.setDefaultSoundUri(null) }
                            soundSelectionFailed = false
                        },
                        label = { Text(stringResource(R.string.alarm_edit_sound_reset), maxLines = 1) },
                    )
                }
            }
            SoundSelectionFailedBanner(soundSelectionFailed, Modifier.padding(top = 8.dp))
            IconSettingRow(Icons.Default.TrendingUp) {
                Text(
                    stringResource(R.string.settings_ring_crescendo),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                NightSwitch(
                    checked = p.volumeCrescendo,
                    onCheckedChange = { scope.launch { settings.setVolumeCrescendo(it) } },
                    modifier = Modifier.minimumInteractiveComponentSize(),
                )
            }
            IconSettingRow(Icons.Default.Vibration) {
                Text(
                    stringResource(R.string.settings_ring_vibrate),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                NightSwitch(
                    checked = p.vibrateWhileRinging,
                    onCheckedChange = { scope.launch { settings.setVibrateWhileRinging(it) } },
                    modifier = Modifier.minimumInteractiveComponentSize(),
                )
            }
            // 鳴動持続時間 (競合の Alarm Duration, #148)。時間切れで自動停止し
            // 「鳴らせなかった」扱いにする。制限なしは従来どおり10分の安全上限
            IconSettingRow(Icons.Default.Timer) {
                // 秒数のチップだけでは何の設定か伝わらないので、見出しを付ける (読み上げもチップの前に読む)
                Column {
                Text(
                    stringResource(R.string.settings_ring_duration),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow {
                    listOf(5, 10, 30, 60, 120, 300, 0).forEach { sec ->
                        FilterChip(
                            selected = p.ringDurationSec == sec,
                            onClick = { scope.launch { settings.setRingDurationSec(sec) } },
                            label = {
                                Text(
                                    when {
                                        sec == 0 -> stringResource(R.string.settings_ring_duration_unlimited)
                                        sec < 60 -> stringResource(R.string.settings_ring_duration_seconds, sec)
                                        else -> stringResource(R.string.unit_minutes_value, sec / 60)
                                    },
                                    maxLines = 1,
                                )
                            },
                            modifier = Modifier.padding(end = 4.dp),
                        )
                    }
                }
                }
            }
            // ON は通知チャンネルの bypassDnd。効くには通知ポリシーへのアクセス許可が要る。無い間はスイッチを押せなくして許可への道を下に置く (#149)
            IgnoreDndRow(
                checked = p.ignoreDnd,
                policyGranted = policyGranted,
                onCheckedChange = { scope.launch { settings.setIgnoreDnd(it) } },
                onOpenPermission = {
                    context.openSafely(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                },
            )
        }
        SettingsCard {
            // 全アラーム一括ミュート (通知・タイマーは止めない)
            IconSettingRow(Icons.Default.VolumeOff) {
                Text(
                    stringResource(R.string.settings_mute_all),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                NightSwitch(
                    checked = p.muteAll,
                    onCheckedChange = { scope.launch { settings.setMuteAll(it) } },
                    modifier = Modifier.minimumInteractiveComponentSize(),
                )
            }
        }
    }
}

/** 「スヌーズ」の中身。いつもの分数・鳴動画面の選択肢・放置した時 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SnoozeSettings(p: SettingsRepository.Settings, settings: SettingsRepository) {
    val scope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsCard {
            DefaultSnoozeBlock(p.defaultSnoozeMinutes) { m ->
                scope.launch { settings.setDefaultSnoozeMinutes(m) }
            }
        }
        SettingsCard {
            SnoozePresetBlock(p.snoozePresets, p.largeButtons) { next ->
                scope.launch { settings.setSnoozePresets(next) }
            }
        }
        SettingsCard {
            // 自動スヌーズ (競合の Auto-snooze, #145)。放置で鳴動上限に達した時、
            // ON なら既定分数で鳴り直し、OFF なら従来どおり「鳴らせなかった」扱い
            IconSettingRow(Icons.Default.Snooze) {
                Text(
                    stringResource(R.string.settings_auto_snooze),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                NightSwitch(
                    checked = p.autoSnooze,
                    onCheckedChange = { scope.launch { settings.setAutoSnooze(it) } },
                    modifier = Modifier.minimumInteractiveComponentSize(),
                )
            }
            // 自動スヌーズの回数上限。ON の時だけ出す。
            // 360dp で切れないよう、見出しと選択肢を行で分けて選択肢は折り返す
            if (p.autoSnooze) {
                IconSettingRow(Icons.Default.Repeat) {
                    Text(
                        stringResource(R.string.settings_auto_snooze_limit),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                FlowRow(
                    Modifier.fillMaxWidth().padding(start = 32.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(2, 3, 4).forEach { n ->
                        FilterChip(
                            selected = p.autoSnoozeMax == n,
                            onClick = { scope.launch { settings.setAutoSnoozeMax(n) } },
                            label = { Text(stringResource(R.string.settings_auto_snooze_count, n), maxLines = 1) },
                        )
                    }
                }
            }
        }
    }
}

/** 「見た目」の中身。大きいボタンは盤 p154 の 4 列目どおり、独立したカードで先頭に置く */
@Composable
internal fun AppearanceSettings(p: SettingsRepository.Settings, settings: SettingsRepository) {
    val scope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        LargeButtonsCard(p.largeButtons) { scope.launch { settings.setLargeButtons(it) } }
        AppearanceCard(p, settings, scope, LocalContext.current)
    }
}

/** テーマの丸のテスト用タグの接頭辞。末尾にパレット ID が付く。 */
internal const val THEME_SWATCH_TAG_PREFIX = "theme_swatch_"

/** 丸を塗る色。テーマを当てる側 (CalendarAlarmTheme) と同じく、今の外観がダークならダーク用の primary を使う。 */
internal fun swatchColor(palette: AppPalette, dark: Boolean): Color =
    if (dark) palette.dark.primary else palette.light.primary

/**
 * テーマ10種の丸の列。印は AppPalette.byId(themeId) で決める (テーマを当てる側と同じ関数なので、
 * "default" や知らない ID は琥珀に印が付く)。保存値は書き換えない。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ThemeSwatchRow(
    themeId: String,
    onSelect: (AppPalette) -> Unit,
    dark: Boolean = isSystemInDarkTheme(),
) {
    val current = AppPalette.byId(themeId)
    FlowRow(Modifier.fillMaxWidth().padding(vertical = 8.dp), maxItemsInEachRow = 5) {
        AppPalette.entries.forEach { palette ->
            val selected = palette == current
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .selectable(selected = selected, role = Role.RadioButton, onClick = { onSelect(palette) })
                    .padding(6.dp),
            ) {
                Box(
                    Modifier
                        .size(38.dp)
                        .testTag(THEME_SWATCH_TAG_PREFIX + palette.id)
                        .background(color = swatchColor(palette, dark), shape = CircleShape),
                ) {
                    if (selected) {
                        Icon(
                            Icons.Default.VerifiedUser,
                            contentDescription = stringResource(R.string.settings_theme_selected),
                            tint = Color.White,
                            modifier = Modifier.align(Alignment.Center).size(16.dp),
                        )
                    }
                }
                Text(
                    palette.label,
                    style = NightType.caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

internal const val TEST_RING_DELAY_MS = 10_000L

/**
 * 「テストで鳴らす」。押してから鳴るまでの10秒は押せず、待っている事を言葉で出す (#222)。
 * [onRing] へ渡す関数は、断られた時に呼ぶ。次の回を押した後で、知らせると紛らわしい時は false を返す
 */
@Composable
internal fun TestRingButton(onRing: (onRefused: () -> Boolean) -> Unit, modifier: Modifier = Modifier) {
    // WHY: 設定は流せる一覧なので、remember だと行が外れて戻った時に、待っている間でも押せてしまう
    var ringAtMillis by rememberSaveable { mutableStateOf(0L) }
    // WHY: 待ち終わった印は 0 に戻るので、それだけでは遅れて断られた回が最後の回か分からない
    var latestRingAtMillis by rememberSaveable { mutableStateOf(0L) }
    androidx.compose.runtime.LaunchedEffect(ringAtMillis) {
        // WHY: 端末の時計を戻された時に、10秒より長く押せないままにしない
        delay((ringAtMillis - System.currentTimeMillis()).coerceAtMost(TEST_RING_DELAY_MS))
        ringAtMillis = 0L
    }
    val waiting = ringAtMillis != 0L
    TextButton(
        onClick = {
            val mine = System.currentTimeMillis() + TEST_RING_DELAY_MS
            ringAtMillis = mine
            latestRingAtMillis = mine
            // WHY: 予約を断られたまま「10秒後に鳴ります」と出し続けると、鳴らない理由を探せない。
            // 遅れて断られた前の回は、押し直した後の回の待ちを消さず、失敗したようにも見せない
            onRing {
                val latest = latestRingAtMillis == mine
                if (latest) ringAtMillis = 0L
                latest
            }
        },
        enabled = !waiting,
        // WHY: 待っている間の「10秒後に鳴ります」は読ませたい知らせなので、押せない時の薄い色にしない
        colors = ButtonDefaults.textButtonColors(disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant),
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Icon(Icons.Default.Alarm, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(if (waiting) R.string.settings_test_ring_pending else R.string.settings_health_test_ring))
    }
}

/** テーマ10種 + カスタム背景画像。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppearanceCard(
    p: SettingsRepository.Settings,
    settings: SettingsRepository,
    scope: kotlinx.coroutines.CoroutineScope,
    context: Context,
) {
    val snackbar = LocalAppSnackbar.current
    // 画像はアプリ領域にコピーして file:// で保持する (URI権限の寿命問題を避ける)
    val pickImage = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val dest = java.io.File(context.filesDir, "custom_background.jpg")
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            dest.outputStream().use { input.copyTo(it) }
                            true
                        } ?: false
                    }.getOrDefault(false)
                }
                if (ok) {
                    settings.setBackgroundImageUri("file://${dest.absolutePath}")
                } else {
                    snackbar?.showSnackbar(context.getString(R.string.settings_background_failed))
                }
            }
        }
    }

    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
            SettingHeading(stringResource(R.string.settings_theme_title))
            // テーマスウォッチ (10種): 各パレットの primary を今の外観 (ライト/ダーク) の色で丸表示
            ThemeSwatchRow(
                themeId = p.themeId,
                onSelect = { scope.launch { settings.setThemeId(it.id) } },
            )
            ThemePreview()
            // カスタム背景
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(if (p.backgroundImageUri != null) R.string.settings_background_set else R.string.settings_background_image),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = {
                    pickImage.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                    )
                }) { Text(stringResource(R.string.settings_sound_pick)) }
                if (p.backgroundImageUri != null) {
                    TextButton(onClick = {
                        scope.launch { settings.setBackgroundImageUri(null) }
                    }) { Text(stringResource(R.string.common_delete)) }
                }
            }
            WeekDisplaySettings(
                showWeekNumbers = p.showWeekNumbers,
                firstWeekday = p.firstWeekday,
                showNextEvent = p.showNextEvent,
                onShowWeekNumbers = { scope.launch { settings.setShowWeekNumbers(it) } },
                onFirstWeekday = { scope.launch { settings.setFirstWeekday(it) } },
                onShowNextEvent = { scope.launch { settings.setShowNextEvent(it) } },
            )
        }
    }
}

/** 週番号と週の始まり (旧版の「Show Calendar Week」「First day of week」, #106)。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WeekDisplaySettings(
    showWeekNumbers: Boolean,
    firstWeekday: Int,
    showNextEvent: Boolean,
    onShowWeekNumbers: (Boolean) -> Unit,
    onFirstWeekday: (Int) -> Unit,
    onShowNextEvent: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.settings_show_week_numbers),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        NightSwitch(checked = showWeekNumbers, onCheckedChange = onShowWeekNumbers, modifier = Modifier.minimumInteractiveComponentSize())
    }
    // 競合の「Show upcoming event」相当 (#151)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.settings_show_next_alarm),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        NightSwitch(checked = showNextEvent, onCheckedChange = onShowNextEvent, modifier = Modifier.minimumInteractiveComponentSize())
    }
    Text(
        stringResource(R.string.settings_first_weekday),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )
    FlowRow(Modifier.fillMaxWidth()) {
        WeekCalendar.weekdayOrder(1).forEach { day ->
            FilterChip(
                selected = WeekCalendar.normalize(firstWeekday) == day.isoDayNumber,
                onClick = { onFirstWeekday(day.isoDayNumber) },
                label = { Text(weekdayShort(day), maxLines = 1) },
                modifier = Modifier.padding(end = 4.dp),
            )
        }
    }
    // 見た目のプレビュー (決定5): 月表示の曜日の並びをそのまま見せる
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        WeekCalendar.weekdayOrder(firstWeekday).forEach { day ->
            Text(
                weekdayShort(day),
                Modifier.weight(1f),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 「おやすみモード中も鳴らす」の行 (#149、盤 p149)。許可が無い間は、保存値に関係なくスイッチを OFF で押せない表示にし、
 * 見出し・説明・アイコンを薄くして、下に案内 (普通の文字色) と塗りつぶしの「許可を開く」を置く。
 * 許可が無い ON は、鳴動側では OS のおやすみモード設定に任せて鳴らす ([com.calendaralarm.engine.AlarmService.silencedByDnd])。
 * 鳴らさなくなるのは、利用者が OFF にしている時だけ (OFF の保存値は、後で許可を外しても効く)
 */
@Composable
internal fun IgnoreDndRow(
    checked: Boolean,
    policyGranted: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onOpenPermission: () -> Unit,
) {
    val title = stringResource(R.string.settings_ignore_dnd_title)
    val dim = if (policyGranted) 1f else 0.6f
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val iconTint = if (policyGranted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        Icon(
            CrescentMoonIcon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(20.dp).testTag(IGNORE_DND_ICON_TAG),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).alpha(dim)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                stringResource(R.string.settings_ignore_dnd_hint_on),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        val label = if (policyGranted) title else stringResource(R.string.settings_ignore_dnd_switch_needs_permission)
        NightSwitch(
            checked = checked && policyGranted,
            onCheckedChange = onCheckedChange,
            enabled = policyGranted,
            modifier = Modifier.minimumInteractiveComponentSize().semantics { contentDescription = label },
        )
    }
    if (!policyGranted) {
        Column(
            Modifier.fillMaxWidth().padding(start = 32.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.settings_ignore_dnd_policy_missing),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            // 盤の .btn: 塗りつぶしのアクセント (--ac / --onac)、高さ 52、角丸 26、幅いっぱい
            val container = MaterialTheme.colorScheme.primary
            Button(
                onClick = onOpenPermission,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag(IGNORE_DND_OPEN_PERMISSION_TAG),
                shape = RoundedCornerShape(26.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = container,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                Text(stringResource(R.string.settings_ignore_dnd_open_permission), fontWeight = FontWeight.SemiBold)
            }
        }
    } else {
        // 盤 1. のカードの下の .prev 箱。許可がある間だけ、スイッチの ON/OFF に関わらず「オフにすると」を見せる
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 4.dp, bottom = 8.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .padding(horizontal = 14.dp, vertical = 12.dp)
                .testTag(IGNORE_DND_PREVIEW_TAG),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                stringResource(R.string.settings_ignore_dnd_preview_lead),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                stringResource(R.string.settings_ignore_dnd_hint_off),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/**
 * 大ボタンモード (競合の Large Button Mode, #154)。鳴動画面をスヌーズも停止も大きいボタンに変える。
 * 盤 p154 の 4 列目 `card ls` (角丸20・左右16・上下4) の独立したカード
 */
@Composable
internal fun LargeButtonsCard(checked: Boolean, onChange: (Boolean) -> Unit) {
    Card(
        Modifier.fillMaxWidth().testTag(LARGE_BUTTONS_CARD_TAG),
        shape = RoundedCornerShape(20.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            LargeButtonsRow(checked, onChange)
        }
    }
}

internal const val IGNORE_DND_ICON_TAG = "ignore_dnd_icon"
internal const val IGNORE_DND_OPEN_PERMISSION_TAG = "ignore_dnd_open_permission"
internal const val IGNORE_DND_PREVIEW_TAG = "ignore_dnd_preview"

internal const val LARGE_BUTTONS_CARD_TAG = "large-buttons-card"

/**
 * 「鳴動画面を大きいボタンにする」の行 (#154)。行全体を切り替えの対象にして、読み上げでは見出しとスイッチの状態を 1 つとして読む
 * (スイッチだけが別の部品だと、何のスイッチか読み上げられない)
 */
@Composable
internal fun LargeButtonsRow(checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.settings_large_stop_button),
            // 盤の見出し .t (15px・太さ500・主の文字色)
            style = MaterialTheme.typography.bodyMedium,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        // 切り替えは行が受ける。スイッチは状態を見せるだけ。
        // onCheckedChange が null だとスイッチは最小の押せる大きさ (48dp) を取らず行が低くなるので、明示して元の高さを保つ
        NightSwitch(checked = checked, onCheckedChange = null, modifier = Modifier.minimumInteractiveComponentSize())
    }
}

/** いつものスヌーズ。鳴動画面の大きいボタンと、新しいアラームの初期値になる1つを選ぶ */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DefaultSnoozeBlock(selected: Int, onSelect: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        SettingHeading(stringResource(R.string.settings_snooze_title))
        FlowRow {
            listOf(5, 10, 15).forEach { m ->
                FilterChip(
                    selected = selected == m,
                    onClick = { onSelect(m) },
                    label = { Text(stringResource(R.string.unit_minutes_value, m), maxLines = 1) },
                    modifier = Modifier.padding(end = 4.dp),
                )
            }
        }
        PreviewLine(
            stringResource(
                R.string.settings_preview_sample_snooze,
                DateTimeText.clock(LocalContext.current, SettingsPreview.SAMPLE_ALARM_MINUTE),
            ),
            stringResource(
                R.string.settings_preview_again_at,
                DateTimeText.clock(
                    LocalContext.current,
                    SettingsPreview.snoozeMinute(SettingsPreview.SAMPLE_ALARM_MINUTE, selected),
                ),
            ),
        )
    }
}

/** 鳴動画面で選べるスヌーズ (#217)。選んだ分数が鳴動画面に出ない時は、その理由を札の下に出す */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SnoozePresetBlock(selected: List<Int>, largeButtons: Boolean, onChange: (List<Int>) -> Unit) {
    val max = SnoozePresetChoices.MAX_ON_RINGING_SCREEN
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        SettingHeading(stringResource(R.string.settings_snooze_presets_title))
        SettingHint(stringResource(R.string.settings_snooze_presets_note, max))
        FlowRow {
            SnoozePresetChoices.all.forEach { m ->
                val on = m in selected
                FilterChip(
                    selected = on,
                    onClick = { onChange(SnoozePresetChoices.toggled(selected, m)) },
                    enabled = on || SnoozePresetChoices.canAdd(selected),
                    label = { Text(stringResource(R.string.unit_minutes_value, m), maxLines = 1) },
                    modifier = Modifier.padding(end = 4.dp),
                )
            }
        }
        if (selected.isEmpty()) SettingHint(stringResource(R.string.settings_snooze_presets_none))
        if (SnoozePresetChoices.isOverLimit(selected)) {
            SettingHint(stringResource(R.string.settings_snooze_presets_over, max))
        }
        if (largeButtons) SettingHint(stringResource(R.string.settings_snooze_presets_large))
    }
}

internal const val CONFIRM_AFTER_STOP_ROW_TAG = "confirm-after-stop-row"

/**
 * 「止めた後に予定を確認する」の行 (#483)。見出しの下に、何が起きるかを一文で書く。
 * 行全体を切り替えの対象にして、読み上げでは見出しとスイッチの状態を 1 つとして読む
 */
@Composable
internal fun ConfirmAfterStopRow(checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 4.dp)
            .testTag(CONFIRM_AFTER_STOP_ROW_TAG),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                stringResource(R.string.settings_confirm_after_stop_title),
                style = MaterialTheme.typography.bodyMedium,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                stringResource(R.string.settings_confirm_after_stop_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        NightSwitch(checked = checked, onCheckedChange = null, modifier = Modifier.minimumInteractiveComponentSize())
    }
}

/** 招待予定のどの返事を鳴らすか。4 枚のチップ (出席・未定・未回答・辞退) を並べる */
@Composable
internal fun InviteFilterRow(filter: InviteFilter, onToggle: (InviteStatus) -> Unit) {
    FlowRow(Modifier.fillMaxWidth().padding(bottom = 6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        listOf(
            InviteStatus.ACCEPTED to stringResource(R.string.settings_invite_accepted),
            InviteStatus.TENTATIVE to stringResource(R.string.settings_invite_tentative),
            InviteStatus.NEEDS_ACTION to stringResource(R.string.settings_invite_needs_action),
            InviteStatus.DECLINED to stringResource(R.string.settings_invite_declined),
        ).forEach { (s, label) ->
            FilterChip(
                selected = filter.allows(s),
                onClick = { onToggle(s) },
                label = { Text(label, maxLines = 1) },
                modifier = Modifier.padding(end = 4.dp),
            )
        }
    }
}

/** 鳴らす予定の種類 6 つと「予定なし」を、名前つきのスイッチで並べる (#79)。 */
@Composable
private fun EventTypeRingSwitches(
    filter: com.calendaralarm.shared.model.EventTypeFilter,
    guessedFromTitle: Boolean,
    onToggleType: (EventType) -> Unit,
    onToggleFree: (Boolean) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(stringResource(R.string.settings_event_types_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        if (guessedFromTitle) {
            Text(
                stringResource(R.string.settings_event_types_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        listOf(
            EventType.EVENT to stringResource(R.string.settings_event_type_event),
            EventType.TASK to stringResource(R.string.settings_event_type_task),
            EventType.ABSENCE to stringResource(R.string.settings_event_type_absence),
            EventType.FOCUS_TIME to stringResource(R.string.settings_event_type_focus_time),
            EventType.WORKPLACE to stringResource(R.string.settings_event_type_workplace),
            EventType.BIRTHDAY to stringResource(R.string.settings_event_type_birthday),
        ).forEach { (t, label) ->
            RingSwitchRow(label, filter.allows(t)) { onToggleType(t) }
        }
        RingSwitchRow(stringResource(R.string.settings_event_type_free), filter.free) { onToggleFree(!filter.free) }
    }
}

@Composable
private fun RingSwitchRow(label: String, on: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        NightSwitch(checked = on, onCheckedChange = { onToggle() }, modifier = Modifier.minimumInteractiveComponentSize())
    }
}

/**
 * 設定の選択肢の下に、選んだ結果を例の時刻で見せる1行 (局長決定 2026-10-17 の5)。
 * 「例 → 結果」の形にして、結果だけをテーマ色で強調する。
 */
/**
 * 気づきやすさの点検 (#482)。鳴っても気づきにくい設定 (音量が小さい・バイブなし・おやすみモードで鳴らない・
 * 止めた後の確認を切っている) がある時だけ出し、それぞれ直す場所を開くか、その場で直せるボタンを付ける。
 * 判定は [NoticeCheck] (shared)。全部よい時は何も出さない
 */
@Composable
private fun NoticeCard(
    context: Context,
    prefs: SettingsRepository.Settings,
    settings: SettingsRepository,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    val activity = context as? Activity
    val tick = rememberResumeTick()
    val issues = remember(tick, prefs) {
        val audio = context.getSystemService(android.media.AudioManager::class.java)
        NoticeCheck.issues(
            alarmVolume = runCatching { audio?.getStreamVolume(android.media.AudioManager.STREAM_ALARM) }.getOrNull(),
            alarmVolumeMax = runCatching { audio?.getStreamMaxVolume(android.media.AudioManager.STREAM_ALARM) }.getOrNull(),
            appVolumePercent = prefs.alarmVolumePercent,
            vibrate = prefs.vibrateWhileRinging,
            dndSilences = com.calendaralarm.engine.AlarmService.silencedByDnd(
                prefs.ignoreDnd, com.calendaralarm.engine.readInterruptionFilter(context),
            ),
            confirmAfterStop = prefs.confirmAfterStop,
        )
    }
    if (issues.isEmpty()) return
    Spacer(Modifier.height(8.dp))
    Card(
        Modifier.fillMaxWidth().testTag("notice_card"),
        shape = RoundedCornerShape(22.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = StatusColors.warnBackground),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(
                stringResource(R.string.notice_card_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = StatusColors.warn,
            )
            Text(
                stringResource(R.string.notice_card_lead),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp, bottom = 4.dp),
            )
            issues.forEach { issue ->
                val (label, fixLabel, fix) = when (issue) {
                    NoticeCheck.Issue.ALARM_VOLUME_OFF -> Triple(
                        R.string.notice_alarm_volume_off, R.string.notice_fix_open_sound,
                        { activity?.startActivity(Intent(Settings.ACTION_SOUND_SETTINGS)); Unit },
                    )
                    NoticeCheck.Issue.ALARM_VOLUME_LOW -> Triple(
                        R.string.notice_alarm_volume_low, R.string.notice_fix_open_sound,
                        { activity?.startActivity(Intent(Settings.ACTION_SOUND_SETTINGS)); Unit },
                    )
                    NoticeCheck.Issue.APP_VOLUME_LOW -> Triple(
                        R.string.notice_app_volume_low, R.string.notice_fix_follow_device_volume,
                        { scope.launch { settings.setAlarmVolumePercent(0) }; Unit },
                    )
                    NoticeCheck.Issue.VIBRATE_OFF -> Triple(
                        R.string.notice_vibrate_off, R.string.notice_fix_turn_on,
                        { scope.launch { settings.setVibrateWhileRinging(true) }; Unit },
                    )
                    NoticeCheck.Issue.DND_SILENCES -> Triple(
                        R.string.notice_dnd_silences, R.string.notice_fix_ring_in_dnd,
                        { scope.launch { settings.setIgnoreDnd(true) }; Unit },
                    )
                    NoticeCheck.Issue.CONFIRM_AFTER_STOP_OFF -> Triple(
                        R.string.notice_confirm_off, R.string.notice_fix_turn_on,
                        { scope.launch { settings.setConfirmAfterStop(true) }; Unit },
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(label), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = fix) { Text(stringResource(fixLabel)) }
                }
            }
        }
    }
}

/** 設定の行の見出し (#482)。チップだけの行が何の設定か分かるようにする */
@Composable
private fun SettingHeading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 8.dp),
    )
}

/** アカウントとカレンダーの「何分前」の札の先頭に置く名前 (#482)。終日などの行と同じ見た目にそろえる */
@Composable
private fun MinutesBeforeLabel() {
    Text(
        stringResource(R.string.settings_minutes_before_title),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(end = 8.dp),
    )
}

/** 設定の行に添える補足の一行 (#482) */
@Composable
private fun SettingHint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 6.dp),
    )
}

/** 例の1行。英語や大きい文字で入りきらない時は、文を潰さずに次の行へ折り返す (#288) */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PreviewLine(sample: String, result: String) {
    FlowRow(
        Modifier.fillMaxWidth().padding(bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(sample, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 6.dp).size(14.dp),
            )
            Text(
                result,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/**
 * テーマを選んだ結果の見え方。テーマ色は「鳴る/オン」の意味だけに使うので、
 * 次のアラームの時刻とオンのスイッチに色が付く様子を縮小して見せる。
 */
@Composable
private fun ThemePreview() {
    Card(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        shape = RoundedCornerShape(18.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_next_alarm_sample_label), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                Text(DateTimeText.clock(LocalContext.current, SettingsPreview.SAMPLE_ALARM_MINUTE), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    stringResource(
                        R.string.settings_next_alarm_sample_event,
                        DateTimeText.clock(LocalContext.current, SettingsPreview.SAMPLE_NEXT_EVENT_MINUTE),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            NightSwitch(checked = true, onCheckedChange = null)
        }
    }
}

/** 連携したアカウント1つの行。切れている時は、その事と連携し直すボタンを出す */
@Composable
internal fun GoogleLinkRow(email: String, broken: Boolean, onRelink: () -> Unit, onUnlink: () -> Unit) {
    IconSettingRow(Icons.Default.AccountCircle) {
        if (broken) {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    stringResource(R.string.settings_google_link_broken, email),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                // WHY: 端末から消したアカウントは連携し直せないので、解除も残す。横に3つ並べると幅 360 でアドレスが潰れる
                FlowRow {
                    TextButton(onClick = onRelink) { Text(stringResource(R.string.settings_google_relink)) }
                    TextButton(onClick = onUnlink) { Text(stringResource(R.string.settings_google_unlink)) }
                }
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.settings_google_linked, email),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onUnlink) { Text(stringResource(R.string.settings_google_unlink)) }
            }
        }
    }
}

private fun String.isIn(emails: Set<String>): Boolean = emails.any { it.equals(this, ignoreCase = true) }

/** アカウントごとに1枚のカードにまとめたカレンダーの一覧。[groups] は [AccountRules.groupByAccount] の戻り値 */
@Composable
internal fun AccountCalendarCards(
    groups: List<Pair<String, List<CalendarSource>>>,
    accountSettings: Map<String, AccountSetting>,
    calPrefs: Map<String, CalendarPrefEntity>,
    appDefaultMinutes: Int,
    onAccountChange: (account: String, next: AccountSetting) -> Unit,
    onCalendarChange: (calendarId: String, enabled: Boolean, minutesBefore: Int?, allDayMinutes: Int?,
                       startAction: EventAction?, reminderAction: EventAction?) -> Unit,
    googleLinkBroken: Set<String> = emptySet(),
    followCalendarReminders: Boolean = false,
    defaultStartAction: EventAction = EventAction.ALARM,
    defaultReminderAction: EventAction = EventAction.ALARM,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        groups.forEach { (account, cals) -> key(account) {
            val setting = accountSettings[account] ?: AccountSetting()
            var expanded by rememberSaveable { mutableStateOf(true) }
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = androidx.compose.material3.CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ),
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                    AccountHeader(
                        accountName = account,
                        setting = setting,
                        appDefaultMinutes = appDefaultMinutes,
                        calendarCount = cals.size,
                        ringingCount = cals.count { calPrefs[it.id]?.enabled ?: true },
                        expanded = expanded,
                        onToggleExpanded = { expanded = !expanded },
                        onChange = { onAccountChange(account, it) },
                        linkBroken = account.isIn(googleLinkBroken),
                    )
                    if (!expanded) return@Column
                    // 行の開閉状態は位置でなくカレンダーに結び付ける。アカウントの「使う」で行の数が変わると、
                    // 位置のままでは別のカレンダーが開いた状態を引き継ぎ、別アカウントの設定を触れてしまう
                    if (setting.use) cals.forEach { cal -> key(cal.id) {
                        CalendarRow(
                            cal = cal,
                            pref = calPrefs[cal.id],
                            defaultMinutes = setting.minutesBefore ?: appDefaultMinutes,
                            defaultFollowsCalendar = followCalendarReminders && setting.minutesBefore == null,
                            defaultStartAction = defaultStartAction,
                            defaultReminderAction = defaultReminderAction,
                            onChange = { enabled, minutes, allDay, startA, reminderA ->
                                onCalendarChange(cal.id, enabled, minutes, allDay, startA, reminderA)
                            },
                            accountStopped = !setting.ring,
                        )
                    } }
                    if (setting.use && !setting.ring) {
                        Text(
                            stringResource(R.string.settings_account_stopped_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 6.dp),
                        )
                    }
                    AccountUseRow(setting.use) { onAccountChange(account, setting.copy(use = it)) }
                }
            }
        } }
    }
}

/** アカウントの見出し: 頭文字・名前・状態・開閉・鳴らすスイッチと、アカウントの既定の「何分前」 (局長決定6, #74)。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AccountHeader(
    accountName: String,
    setting: AccountSetting,
    appDefaultMinutes: Int,
    calendarCount: Int,
    ringingCount: Int,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onChange: (AccountSetting) -> Unit,
    linkBroken: Boolean = false,
) {
    val title = accountName.ifEmpty { stringResource(R.string.settings_account_device) }
    val stopped = setting.use && !setting.ring
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AccountAvatar(title)
            Spacer(Modifier.width(10.dp))
            val expandedLabel = stringResource(if (expanded) R.string.settings_account_expanded else R.string.settings_account_collapsed)
            Row(
                Modifier
                    .weight(1f)
                    .clickable(
                        onClickLabel = stringResource(R.string.settings_account_toggle),
                        role = Role.Button,
                        onClick = onToggleExpanded,
                    )
                    .semantics { stateDescription = expandedLabel }
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    // WHY: アドレスは後ろまで見えないと、似た名前のアカウントを見分けられない。1行に止めずに折り返す
                    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        when {
                            !setting.use -> stringResource(R.string.settings_account_unused)
                            stopped -> stringResource(R.string.settings_account_stopped)
                            else -> stringResource(R.string.settings_account_ring_count, calendarCount, ringingCount)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (stopped) StatusColors.warn else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val switchLabel = stringResource(R.string.settings_account_ring_switch, title)
            NightSwitch(
                checked = setting.ring,
                onCheckedChange = { onChange(setting.copy(ring = it)) },
                modifier = Modifier
                    .padding(start = 4.dp)
                    .minimumInteractiveComponentSize()
                    .semantics { contentDescription = switchLabel },
                enabled = setting.use,
            )
        }
        if (linkBroken) {
            Text(
                stringResource(R.string.settings_account_google_link_broken),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
        if (setting.use && setting.ring) {
            FlowRow(Modifier.fillMaxWidth(), itemVerticalAlignment = Alignment.CenterVertically) {
                MinutesBeforeLabel()
                val choices = listOf<Int?>(null, 0, 5, 10, 15, 30)
                choices.forEach { m ->
                    FilterChip(
                        selected = setting.minutesBefore == m,
                        onClick = { onChange(setting.copy(minutesBefore = m)) },
                        label = {
                            Text(
                                when (m) {
                                    null -> stringResource(R.string.settings_default_minutes_label, leadLabel(appDefaultMinutes))
                                    else -> leadLabel(m)
                                },
                            )
                        },
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }
            }
        }
    }
}

/** 頭文字の丸。隣に名前があるので読み上げない */
@Composable
private fun AccountAvatar(title: String) {
    Box(
        Modifier
            .size(32.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Text(title.take(1).uppercase(), style = MaterialTheme.typography.titleSmall)
    }
}

/** アカウントのカードの一番下の行。行全体を切り替えの対象にして、読み上げでは見出しと状態を1つとして読む */
@Composable
private fun AccountUseRow(use: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = use, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_account_use_title), style = MaterialTheme.typography.bodyMedium)
            Text(
                stringResource(R.string.settings_account_use_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        NightSwitch(checked = use, onCheckedChange = null, modifier = Modifier.padding(start = 12.dp).minimumInteractiveComponentSize())
    }
}

/** オフセットの表示名 (20分前 / 2時間前 / 1日前 など)。競合の D:H:M 表記と同じ粒度 (#143)。 */
internal fun reminderOffsetLabel(res: Resources, minutes: Int): String {
    val d = minutes / 1440
    val h = (minutes % 1440) / 60
    val m = minutes % 60
    val parts = buildList {
        if (d > 0) add(res.getString(R.string.reminder_offset_days, d))
        if (h > 0) add(res.getString(R.string.reminder_offset_hours, h))
        if (m > 0 || (d == 0 && h == 0)) add(res.getString(R.string.reminder_offset_minutes, m))
    }
    return res.getString(R.string.reminder_offset_before, parts.joinToString(res.getString(R.string.reminder_offset_joiner)))
}

@Composable
internal fun reminderOffsetLabel(minutes: Int): String = reminderOffsetLabel(LocalResources.current, minutes)

/** 「何分前に鳴らすか」の札。0 は「開始時」 */
internal fun leadLabel(res: Resources, minutes: Int): String =
    if (minutes == 0) res.getString(R.string.minutes_before_at_start) else reminderOffsetLabel(res, minutes)

@Composable
internal fun leadLabel(minutes: Int): String = leadLabel(LocalResources.current, minutes)

/** 共通リマインダーの追加ダイアログ: 競合の DAYS:HRS:MIN ホイール相当を数値入力で (#143)。 */
@Composable
private fun ExtraReminderDialog(
    existing: List<Int>,
    onDismiss: () -> Unit,
    onAdd: (Int) -> Unit,
) {
    var days by remember { mutableStateOf("") }
    var hours by remember { mutableStateOf("") }
    var mins by remember { mutableStateOf("") }
    val total = extraReminderMinutes(days.toIntOrNull() ?: 0, hours.toIntOrNull() ?: 0, mins.toIntOrNull() ?: 0)
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                // 0分と登録済みは追加できない (0分は開始時刻の鳴動と同じなので意味を持たない)
                enabled = total != null && total !in existing,
                onClick = { total?.let(onAdd) },
            ) { Text(stringResource(R.string.common_add)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
        title = { Text(stringResource(R.string.settings_extra_reminder_title)) },
        text = {
            Column {
                Text(stringResource(R.string.settings_extra_reminder_prompt), style = MaterialTheme.typography.bodySmall)
                Row(Modifier.padding(top = 12.dp)) {
                    OutlinedTextField(
                        value = days, onValueChange = { days = it.filter(Char::isDigit).take(3) },
                        label = { Text(stringResource(R.string.settings_extra_reminder_field_days)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f).padding(end = 6.dp), singleLine = true,
                    )
                    OutlinedTextField(
                        value = hours, onValueChange = { hours = it.filter(Char::isDigit).take(2) },
                        label = { Text(stringResource(R.string.settings_extra_reminder_field_hours)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f).padding(end = 6.dp), singleLine = true,
                    )
                    OutlinedTextField(
                        value = mins, onValueChange = { mins = it.filter(Char::isDigit).take(2) },
                        label = { Text(stringResource(R.string.settings_extra_reminder_field_minutes)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f), singleLine = true,
                    )
                }
                if (total == null && listOf(days, hours, mins).any { it.isNotBlank() }) {
                    Text(stringResource(R.string.settings_extra_reminder_out_of_range), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                } else if (total in existing) {
                    Text(stringResource(R.string.settings_extra_reminder_duplicate), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                }
            }
        },
    )
}

internal fun extraReminderMinutes(days: Int, hours: Int, minutes: Int): Int? {
    if (days !in 0..30 || hours !in 0..23 || minutes !in 0..59) return null
    return (days * 1440 + hours * 60 + minutes).takeIf { it > 0 }
}
