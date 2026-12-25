package com.calendaralarm.ui

import android.content.Context
import android.view.HapticFeedbackConstants
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import com.calendaralarm.R
import com.calendaralarm.data.AlarmRepository
import com.calendaralarm.data.EventSwitchTrouble
import com.calendaralarm.data.ManualSyncStatus
import com.calendaralarm.data.ManualSyncStatus.Phase
import com.calendaralarm.shared.logic.AlarmExpander
import com.calendaralarm.ui.theme.NightIconButton
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay

/** 画面の下の知らせ。画面を単体で出した時 (null) は何も出さない */
internal val LocalAppSnackbar: ProvidableCompositionLocal<SnackbarHostState?> = staticCompositionLocalOf { null }

private val SLOW_AFTER = 10.seconds

/** 一番長い知らせが出ている長さ。これより古い物は、回転の後でも出し直さない */
private val RESHOW_WITHIN = 10.seconds

private fun isStillShowing(since: Long, now: Long): Boolean = now - since in 0..RESHOW_WITHIN.inWholeMilliseconds

/** 押した瞬間に軽い振動を出してから [onClick] を呼ぶ。端末で触覚を切っている人には振動しない */
@Composable
internal fun withPressHaptic(onClick: () -> Unit): () -> Unit {
    val view = LocalView.current
    return {
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        onClick()
    }
}

/** ↻ のボタン。走っている間は輪を出して押せない */
@Composable
internal fun SyncIconButton(
    status: ManualSyncStatus,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val running = status.phase == Phase.RUNNING
    NightIconButton(
        Icons.Default.Refresh,
        contentDescription = stringResource(if (running) R.string.sync_in_progress else R.string.sync_now),
        onClick = withPressHaptic(onClick),
        modifier = modifier,
        running = running,
    )
}

/** 終わった状態に出す言葉。IDLE と RUNNING は null */
@StringRes
internal fun manualSyncMessageRes(status: ManualSyncStatus): Int? = when (status.phase) {
    Phase.IDLE, Phase.RUNNING -> null
    Phase.DONE -> if (status.changed) R.string.sync_done_changed else R.string.sync_done_same
    Phase.NO_CALENDAR_PERMISSION -> R.string.sync_no_permission
    Phase.CALENDAR_UNREADABLE -> R.string.sync_unreadable
    Phase.REFUSED -> R.string.sync_refused
    Phase.FAILED -> R.string.sync_failed
}

/** 手動の取り込み直しが終わるたびに、結果を1回だけ知らせる。長引いている時も1回だけ知らせる */
@Composable
internal fun ManualSyncSnackbarEffect(
    repository: AlarmRepository,
    host: SnackbarHostState,
    onFixPermission: () -> Unit,
) {
    val status by repository.manualSync.collectAsState()
    val context = LocalContext.current
    val fixPermission by rememberUpdatedState(onFixPermission)
    // WHY: 出ている途中で画面が回転すると知らせごと消える。回転でだけ引き継がれるここに、出し始めた時刻を残して出し直す
    var showingSince by rememberSaveable { mutableStateOf(0L) }
    LaunchedEffect(status, host) {
        if (status.phase == Phase.RUNNING) {
            showingSince = 0L
            delay(SLOW_AFTER)
            if (!repository.claimSlowManualSyncNotice()) return@LaunchedEffect
            host.showSnackbar(context.getString(R.string.sync_slow))
            return@LaunchedEffect
        }
        val message = manualSyncMessageRes(status) ?: return@LaunchedEffect
        val finishedAt = status.finishedAtMillis ?: return@LaunchedEffect
        val now = System.currentTimeMillis()
        if (repository.claimManualSyncNotice(finishedAt)) {
            showingSince = now
        } else if (!isStillShowing(showingSince, now)) {
            return@LaunchedEffect
        }
        val action = when (status.phase) {
            Phase.NO_CALENDAR_PERMISSION, Phase.REFUSED -> R.string.sync_no_permission_action
            Phase.CALENDAR_UNREADABLE, Phase.FAILED -> R.string.sync_failed_action
            else -> null
        }
        val answer = host.showSnackbar(
            message = context.getString(message),
            actionLabel = action?.let(context::getString),
            // WHY: ボタンを付けた時の既定は消えない知らせで、後の知らせが順番待ちのまま出なくなる
            duration = if (action == null) SnackbarDuration.Short else SnackbarDuration.Long,
        )
        showingSince = 0L
        if (answer != SnackbarResult.ActionPerformed) return@LaunchedEffect
        when (status.phase) {
            Phase.NO_CALENDAR_PERMISSION, Phase.REFUSED -> fixPermission()
            else -> repository.requestManualSync()
        }
    }
}

/** 10秒後に鳴るテストを予約する。OS に断られたら [onRefused] を呼んでから知らせる */
internal suspend fun scheduleTestRing(
    repository: AlarmRepository,
    context: Context,
    snackbar: SnackbarHostState?,
    onRefused: () -> Unit = {},
) {
    val booked = repository.scheduleAdhoc(
        AlarmExpander.timerInstance(TEST_RING_DELAY_MS, Clock.System.now(), label = context.getString(R.string.ask_test_ring_label)),
    )
    if (booked) return
    onRefused()
    snackbar?.showSnackbar(context.getString(R.string.settings_test_ring_refused))
}

/** 予定ごとの変更が最後まで済まなかった時に知らせる。保存できたのに予約が前のままなら、その場で直しに行ける */
@Composable
internal fun EventSwitchSnackbarEffect(repository: AlarmRepository, host: SnackbarHostState, onFixPermission: () -> Unit) {
    val latest by repository.eventSwitchNotice.collectAsState()
    val context = LocalContext.current
    val fixPermission by rememberUpdatedState(onFixPermission)
    var showingSince by rememberSaveable { mutableStateOf(0L) }
    LaunchedEffect(latest, host) {
        val notice = latest ?: return@LaunchedEffect
        val now = System.currentTimeMillis()
        if (repository.claimEventSwitchNotice(notice)) {
            showingSince = now
        } else if (!isStillShowing(showingSince, now)) {
            return@LaunchedEffect
        }
        val (message, action) = when (notice.trouble) {
            EventSwitchTrouble.NOT_SAVED -> R.string.agenda_switch_failed to null
            EventSwitchTrouble.NOT_BOOKED -> R.string.agenda_switch_not_booked to R.string.sync_failed_action
            EventSwitchTrouble.NO_CALENDAR_PERMISSION -> R.string.agenda_switch_not_booked to R.string.sync_no_permission_action
        }
        val answer = host.showSnackbar(
            message = context.getString(message),
            actionLabel = action?.let(context::getString),
            duration = if (action == null) SnackbarDuration.Short else SnackbarDuration.Long,
        )
        showingSince = 0L
        if (answer != SnackbarResult.ActionPerformed) return@LaunchedEffect
        if (notice.trouble == EventSwitchTrouble.NO_CALENDAR_PERMISSION) fixPermission() else repository.requestManualSync()
    }
}
