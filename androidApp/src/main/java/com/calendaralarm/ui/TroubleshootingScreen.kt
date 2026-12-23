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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.calendaralarm.R
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.calendaralarm.ui.theme.NightCard
import com.calendaralarm.ui.theme.NightDivider
import com.calendaralarm.ui.theme.NightListCard
import com.calendaralarm.ui.theme.NightTokens
import com.calendaralarm.ui.theme.NightTopBar
import com.calendaralarm.ui.theme.StatusColors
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
 * トラブルシューティング画面。各項目の状態を言葉の札で示し、足りない項目はタップで設定画面へ飛ぶ。
 * 右上の更新ボタンと、設定画面から戻った時 (ON_RESUME) に再検査する。
 */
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
    TroubleshootingContent(
        items = items,
        settings = settings,
        onBack = onBack,
        onRecheck = { tick++ },
        onFix = { context.openSafely(it.fix) },
        onShare = { showShare = true },
    )
    if (showShare) {
        ShareLogDialog(repository, settings, onDismiss = { showShare = false })
    }
}

internal const val TROUBLESHOOT_CHECKS_CARD_TAG = "troubleshoot_checks"
internal const val TROUBLESHOOT_FORCE_CARD_TAG = "troubleshoot_force"
internal fun troubleshootDotTag(key: String) = "troubleshoot_dot_$key"

/** 画面の見た目 (板 p153.dc.html の列1・列2)。点検の結果を試験で決められるよう、端末の状態を読む所と分ける */
@Composable
internal fun TroubleshootingContent(
    items: List<TroubleshootItem>,
    settings: SettingsRepository,
    onBack: () -> Unit,
    onRecheck: () -> Unit,
    onFix: (TroubleshootItem) -> Unit,
    onShare: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        NightTopBar(stringResource(R.string.trouble_title), onBack, titleSize = 19.sp) {
            Box(
                Modifier
                    .size(44.dp)
                    .testTag("troubleshoot_refresh")
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onRecheck),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.Refresh,
                    contentDescription = stringResource(R.string.trouble_recheck),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        LazyColumn(
            Modifier.fillMaxSize().testTag("troubleshoot_list"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // WHY: 読み込み前から項目を置く。後から足すと一覧は下の面を見えている位置に保ち、点検が上に隠れて開く
            item(key = "checks") {
                if (items.isNotEmpty()) TroubleshootChecksCard(items, onFix)
            }
            item(key = "force_fsi") { ForceFsiRow(settings) }
            item(key = "share_log") { ShareLogRow(onClick = onShare) }
        }
    }
}

/** 点検を1つの面に並べる。行の間に線を引く */
@Composable
internal fun TroubleshootChecksCard(items: List<TroubleshootItem>, onFix: (TroubleshootItem) -> Unit) {
    NightListCard(Modifier.testTag(TROUBLESHOOT_CHECKS_CARD_TAG)) {
        items.forEachIndexed { i, item ->
            if (i > 0) NightDivider()
            TroubleshootRow(item) { onFix(item) }
        }
    }
}

/** 競合の「Force full-screen alarm」相当 (#153)。既定ON=従来どおり常にFSIを付ける。 */
@Composable
private fun ForceFsiRow(settings: SettingsRepository) {
    val scope = rememberCoroutineScope()
    val prefs by settings.flow.collectAsState(initial = null)
    NightCard(Modifier.testTag(TROUBLESHOOT_FORCE_CARD_TAG)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.trouble_force_fsi),
                modifier = Modifier.weight(1f),
                fontSize = 15.sp, lineHeight = 21.75.sp, fontWeight = FontWeight.Medium,
            )
            // WHY: 既定だと押せる広さの 48 まで行の高さが伸び、板の .sw (高さ 32) と面の余白が合わない。
            // 押せる広さは Compose が置いた大きさの外まで広げて 48 を保つ
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                Switch(
                    checked = prefs?.forceFullScreen ?: true,
                    onCheckedChange = { v -> scope.launch { settings.setForceFullScreen(v) } },
                )
            }
        }
        Text(
            stringResource(R.string.trouble_force_fsi_desc),
            fontSize = 12.sp, lineHeight = 18.6.sp,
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

/** 状態の札の色 (面, 文字)。板の --oks/--ok、--ngs/--ng、--raised/--mu。対象外は板に無いので参考と同じにする */
@Composable
internal fun troubleshootChipColors(state: CheckState): Pair<Color, Color> = when (state) {
    CheckState.OK -> StatusColors.okBackground to StatusColors.ok
    CheckState.NG -> StatusColors.warnBackground to StatusColors.warn
    CheckState.NA, CheckState.INFO -> NightTokens.raised to MaterialTheme.colorScheme.onSurfaceVariant
}

/** .chip: 高さ 24 以上・角 12・左右 10・11 SemiBold・左に文字と同じ色の 6 の点 */
@Composable
private fun TroubleshootStateChip(state: CheckState, key: String, modifier: Modifier = Modifier) {
    val (face, color) = troubleshootChipColors(state)
    val label = stringResource(
        when (state) {
            CheckState.OK -> R.string.trouble_state_ok
            CheckState.NG -> R.string.trouble_state_ng
            CheckState.NA -> R.string.trouble_state_na
            CheckState.INFO -> R.string.trouble_state_info
        },
    )
    Row(
        modifier
            .heightIn(min = 24.dp)
            .background(face, RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(6.dp).testTag(troubleshootDotTag(key)).background(color, CircleShape))
        Text(
            label,
            // WHY: 行の読み上げの説明に状態を残す (前は左の印が持っていた)
            modifier = Modifier.semantics { contentDescription = label },
            color = color,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
internal fun TroubleshootRow(item: TroubleshootItem, onFix: () -> Unit) {
    val na = item.state == CheckState.NA
    // WHY: 開く先が無い行 (本人が選んだ動きを知らせるだけの参考) は押せる要素にしない。押しても何も起きない行を作らない
    val fixable = (item.state == CheckState.NG || item.state == CheckState.INFO) && item.fix != null
    val dim = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("troubleshoot_${item.key}")
            .then(if (fixable) Modifier.clickable(onClick = onFix) else Modifier)
            .padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                item.title,
                modifier = Modifier.weight(1f),
                color = if (na) dim else MaterialTheme.colorScheme.onSurface,
                fontSize = 14.sp, lineHeight = 20.3.sp, fontWeight = FontWeight.Medium,
            )
            // WHY: 状態は色だけに頼らず言葉の札で出す (#228: 色の見分けが付きにくい人のため)
            TroubleshootStateChip(item.state, item.key, Modifier.testTag("troubleshoot_state_${item.key}"))
        }
        Text(
            if (na) stringResource(R.string.trouble_not_needed) else item.description,
            color = if (na) dim else MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp, lineHeight = 18.6.sp,
        )
        if (fixable) {
            Row(
                Modifier.heightIn(min = 44.dp).testTag("troubleshoot_open_${item.key}"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    stringResource(R.string.common_open_settings),
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 13.sp, lineHeight = 18.85.sp, fontWeight = FontWeight.SemiBold,
                )
                Icon(
                    Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}
