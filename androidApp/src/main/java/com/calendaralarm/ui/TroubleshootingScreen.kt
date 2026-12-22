package com.calendaralarm.ui

import android.Manifest
import android.app.ActivityManager
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.calendaralarm.R
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.calendaralarm.data.AlarmRepository
import com.calendaralarm.data.SettingsRepository
import com.calendaralarm.engine.AlarmService
import com.calendaralarm.engine.dndAllowsAlarms
import com.calendaralarm.engine.readInterruptionFilter
import com.calendaralarm.engine.readPolicyAllowsAlarms
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 1項目の検査結果。OK=満たす / NG=要対応 (設定へ飛べる) / NA=この OS では不要 /
 * INFO=満たさなくても鳴るが、端末によっては遅れ得るので知らせるだけの参考項目。
 */
enum class CheckState { OK, NG, NA, INFO }

data class TroubleshootItem(
    val key: String,
    val state: CheckState,
    val title: String,
    val description: String,
    /** NG の時に開く設定画面。null なら飛び先なし。 */
    val fix: Intent?,
)

/**
 * 「鳴らない・止まらない」の原因になる端末側の設定を一か所で検査する。
 * 画面から切り離して純粋に組み立て、テストで各項目の判定と飛び先を確かめられるようにする。
 */
object TroubleshootChecks {

    fun collect(context: Context, vibrate: Boolean, ignoreDnd: Boolean = true): List<TroubleshootItem> {
        val pkg = context.packageName
        val pkgUri = Uri.parse("package:$pkg")
        val nm = context.getSystemService(NotificationManager::class.java)
        val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)
        val appNotif = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, pkg)

        val calendarOk = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED

        val notifOk = nm?.areNotificationsEnabled() ?: true

        // 鳴動に使うチャンネル (バイブ設定で切替) を検査する。未作成なら作ってから見る
        AlarmService.ensureChannels(context)
        val channelId = AlarmService.ringChannelId(vibrate, ignoreDnd)
        val channel = nm?.getNotificationChannel(channelId)
        val channelOk = channel != null &&
            channel.importance >= NotificationManager.IMPORTANCE_HIGH &&
            channel.lockscreenVisibility != Notification.VISIBILITY_SECRET

        val batteryOk = context.getSystemService(PowerManager::class.java)
            ?.isIgnoringBatteryOptimizations(pkg) ?: true

        val bgRestricted = Build.VERSION.SDK_INT >= 28 &&
            (context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted ?: false)

        val exactState = when {
            Build.VERSION.SDK_INT < 31 -> CheckState.NA
            context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() != false -> CheckState.OK
            else -> CheckState.NG
        }

        val fsiState = when {
            Build.VERSION.SDK_INT < 34 -> CheckState.NA
            runCatching { nm?.canUseFullScreenIntent() }.getOrNull() != false -> CheckState.OK
            else -> CheckState.NG
        }

        // おやすみモード (#149、盤 p149): 「おやすみモード中も鳴らす」が ON なら (許可の有無に関わらず)、
        // 鳴動音は USAGE_ALARM なので OS がアラームを通すかで OK/NG。利用者が OFF にしている間は、
        // おやすみモード中は鳴らさず通知だけ残す。判定は鳴動側と同じ AlarmService.silencedByDnd
        val policyGranted = com.calendaralarm.engine.readPolicyAccessGranted(context)
        val dndFilter = readInterruptionFilter(context)
        val dndOk = dndAllowsAlarms(dndFilter, readPolicyAllowsAlarms(context))
        val blockedByApp = AlarmService.silencedByDnd(ignoreDnd, dndFilter)
        // 全遮断 (NONE) の時は優先モード設定では効かないため、総合のおやすみモード設定へ分岐する。
        // ACTION_ZEN_MODE_SETTINGS は API 30 で deprecated になり新しい compileSdk の stub には
        // 残っていないため、同等の action 文字列を直接使う (無い端末は openSafely がアプリ詳細へ逃がす)
        val dndFix = if (dndFilter == NotificationManager.INTERRUPTION_FILTER_NONE) {
            Intent("android.settings.ZEN_MODE_SETTINGS")
        } else {
            Intent(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS)
        }

        fun s(ok: Boolean) = if (ok) CheckState.OK else CheckState.NG

        return listOf(
            TroubleshootItem(
                "calendar", s(calendarOk),
                context.getString(if (calendarOk) R.string.trouble_calendar_ok else R.string.trouble_calendar_ng),
                context.getString(R.string.trouble_calendar_desc),
                appDetails,
            ),
            TroubleshootItem(
                "notifications", s(notifOk),
                context.getString(if (notifOk) R.string.trouble_notif_ok else R.string.trouble_notif_ng),
                context.getString(R.string.trouble_notif_desc),
                appNotif,
            ),
            TroubleshootItem(
                "channel", if (!notifOk) CheckState.NG else s(channelOk),
                context.getString(if (notifOk && channelOk) R.string.trouble_channel_ok else R.string.trouble_channel_ng),
                context.getString(R.string.trouble_channel_desc, channelId),
                Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, channelId),
            ),
            // 鳴動は AlarmManager.setAlarmClock() 経路で、Doze 中でも発火する (仕様: 電池最適化 ON のままでも鳴動)。
            // 最適化の対象でも NG にはしない。端末独自の省電力で遅れる場合の保険として案内だけする
            TroubleshootItem(
                "battery", if (batteryOk) CheckState.OK else CheckState.INFO,
                context.getString(if (batteryOk) R.string.trouble_battery_ok else R.string.trouble_battery_ng),
                context.getString(R.string.trouble_battery_desc),
                // 省電力の設定の一覧へ開く。直接の除外の要求は規約違反の候補なのでやめた (#212 子 B)
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            ),
            TroubleshootItem(
                "background", if (Build.VERSION.SDK_INT < 28) CheckState.NA else s(!bgRestricted),
                context.getString(if (!bgRestricted) R.string.trouble_bg_ok else R.string.trouble_bg_ng),
                context.getString(R.string.trouble_bg_desc),
                appDetails,
            ),
            TroubleshootItem(
                "exact", exactState,
                context.getString(if (exactState != CheckState.NG) R.string.trouble_exact_ok else R.string.trouble_exact_ng),
                context.getString(R.string.trouble_exact_desc),
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkgUri),
            ),
            TroubleshootItem(
                "fullscreen", fsiState,
                context.getString(if (fsiState != CheckState.NG) R.string.trouble_fsi_ok else R.string.trouble_fsi_ng),
                context.getString(R.string.trouble_fsi_desc),
                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkgUri),
            ),
            // 利用者が OFF にしている間は本人が選んだ動きなので、おやすみモード中でも「要対応」にはしない (参考)。
            // 直す先は OS の設定ではなくアプリの設定のスイッチなので、開く先は付けない
            TroubleshootItem(
                "dnd",
                when {
                    blockedByApp -> CheckState.INFO
                    !ignoreDnd -> CheckState.OK
                    else -> s(dndOk)
                },
                context.getString(
                    when {
                        blockedByApp -> R.string.trouble_dnd_blocked
                        !ignoreDnd -> R.string.trouble_dnd_off
                        dndOk -> R.string.trouble_dnd_ok
                        else -> R.string.trouble_dnd_ng
                    },
                ),
                context.getString(if (!ignoreDnd) R.string.trouble_dnd_blocked_desc else R.string.trouble_dnd_desc),
                if (!ignoreDnd) null else dndFix,
            ),
            // #149: 「おやすみモード中も鳴らす」ON の時だけ意味を持つ。
            // 通知ポリシーへのアクセス未許可だとチャンネルの bypassDnd が OS に無視される。
            // 許可が無くても OS がアラームを通す設定なら鳴るので、未許可は「要対応」ではなく「参考」にする
            TroubleshootItem(
                "dnd_policy",
                when {
                    !ignoreDnd -> CheckState.NA
                    policyGranted -> CheckState.OK
                    else -> CheckState.INFO
                },
                context.getString(
                    when {
                        !ignoreDnd -> R.string.trouble_dnd_policy_na
                        policyGranted -> R.string.trouble_dnd_policy_ok
                        else -> R.string.trouble_dnd_policy_ng
                    },
                ),
                context.getString(R.string.trouble_dnd_policy_desc),
                Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS),
            ),
        )
    }
}

/**
 * トラブルシューティング画面。各項目の状態をアイコンで示し、足りない項目はタップで設定画面へ飛ぶ。
 * 右上の更新ボタンと、設定画面から戻った時 (ON_RESUME) に再検査する。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TroubleshootingScreen(repository: AlarmRepository, settings: SettingsRepository, onBack: () -> Unit) {
    val context = LocalContext.current
    var items by remember { mutableStateOf<List<TroubleshootItem>>(emptyList()) }
    var tick by remember { mutableStateOf(0) }
    var showShare by remember { mutableStateOf(false) }
    LaunchedEffect(tick) {
        val st = runCatching { settings.flow.first() }.getOrNull()
        items = TroubleshootChecks.collect(
            context,
            vibrate = st?.vibrateWhileRinging ?: true,
            ignoreDnd = st?.ignoreDnd ?: true,
        )
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.trouble_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back))
                    }
                },
                actions = {
                    IconButton(onClick = { tick++ }, modifier = Modifier.testTag("troubleshoot_refresh")) {
                        Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.trouble_recheck))
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).testTag("troubleshoot_list"),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(items, key = { it.key }) { item -> TroubleshootRow(item) { context.openSafely(item.fix) } }
            item(key = "force_fsi") {
                ForceFsiRow(settings)
            }
            // 鳴動の記録と端末の状態を文字にまとめて共有する (#286)
            item(key = "share_log") {
                ShareLogRow(onClick = { showShare = true })
            }
        }
    }
    if (showShare) {
        ShareLogDialog(repository, settings, onDismiss = { showShare = false })
    }
}

/** 競合の「Force full-screen alarm」相当 (#153)。既定ON=従来どおり常にFSIを付ける。 */
@Composable
private fun ForceFsiRow(settings: SettingsRepository) {
    val scope = rememberCoroutineScope()
    val prefs by settings.flow.collectAsState(initial = null)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.trouble_force_fsi),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = prefs?.forceFullScreen ?: true,
                onCheckedChange = { v -> scope.launch { settings.setForceFullScreen(v) } },
            )
        }
        Text(
            stringResource(R.string.trouble_force_fsi_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

internal fun Context.openSafely(intent: Intent?) {
    if (intent == null) return
    val i = Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    // 端末によっては個別の設定画面が無い。アプリ情報へ逃がして必ずどこかへ飛ばす
    runCatching { startActivity(i) }.onFailure {
        runCatching {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}

@Composable
internal fun TroubleshootRow(item: TroubleshootItem, onFix: () -> Unit) {
    val ng = item.state == CheckState.NG
    val info = item.state == CheckState.INFO
    val na = item.state == CheckState.NA
    val dim = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    // 状態は印の色と形だけに頼らず、言葉の札でも出す (#228: 色の見分けが付きにくい人のため)
    val (stateRes, stateColor) = when (item.state) {
        CheckState.OK -> R.string.trouble_state_ok to MaterialTheme.colorScheme.primary
        CheckState.NG -> R.string.trouble_state_ng to MaterialTheme.colorScheme.error
        CheckState.NA -> R.string.trouble_state_na to dim
        CheckState.INFO -> R.string.trouble_state_info to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        Modifier
            .fillMaxWidth()
            .testTag("troubleshoot_${item.key}")
            // 開く先が無い行 (本人が選んだ動きを知らせるだけの参考) は押せる要素にしない。押しても何も起きない行を作らない
            .then(if ((ng || info) && item.fix != null) Modifier.clickable(onClick = onFix) else Modifier)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (item.state) {
            CheckState.OK -> Icon(Icons.Default.CheckCircle, stringResource(R.string.trouble_state_ok), tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
            CheckState.NG -> Icon(Icons.Default.Error, stringResource(R.string.trouble_state_ng), tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(24.dp))
            CheckState.NA -> Icon(Icons.Outlined.Circle, stringResource(R.string.trouble_state_na), tint = dim, modifier = Modifier.size(24.dp))
            CheckState.INFO -> Icon(Icons.Default.Info, stringResource(R.string.trouble_state_info), tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
        }
        Spacer(Modifier.width(20.dp))
        Column(Modifier.weight(1f)) {
            Text(
                item.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                color = if (na) dim else MaterialTheme.colorScheme.onSurface,
            )
            Row(Modifier.padding(top = 2.dp)) {
                Text(
                    stringResource(stateRes),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = stateColor,
                    modifier = Modifier
                        .background(stateColor.copy(alpha = 0.15f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            Text(
                if (na) stringResource(R.string.trouble_not_needed) else item.description,
                style = MaterialTheme.typography.bodyMedium,
                color = if (na) dim else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // 直せる行は「設定を開く」と書く。右の印だけでは行き先が分からないため (#228)
            if ((ng || info) && item.fix != null) {
                Text(
                    stringResource(R.string.common_open_settings),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        if ((ng || info) && item.fix != null) {
            Spacer(Modifier.width(12.dp))
            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = stringResource(R.string.common_open_settings))
        }
    }
}
