package com.calendaralarm.ui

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
import com.calendaralarm.data.ManualSyncStatus
import com.calendaralarm.data.ManualSyncStatus.Phase
import com.calendaralarm.ui.theme.NightIconButton
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay

/** 画面の下の知らせ。画面を単体で出した時 (null) は何も出さない */
internal val LocalAppSnackbar: ProvidableCompositionLocal<SnackbarHostState?> = staticCompositionLocalOf { null }

private val SLOW_AFTER = 10.seconds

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
    // WHY: 画面の回転で同じ知らせを出し直さない
    var toldAtMillis by rememberSaveable { mutableStateOf<Long?>(null) }
    var toldSlow by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(status, host) {
        if (status.phase == Phase.RUNNING) {
            if (toldSlow) return@LaunchedEffect
            delay(SLOW_AFTER)
            toldSlow = true
            host.showSnackbar(context.getString(R.string.sync_slow))
            return@LaunchedEffect
        }
        toldSlow = false
        val message = manualSyncMessageRes(status) ?: return@LaunchedEffect
        if (status.finishedAtMillis == toldAtMillis) return@LaunchedEffect
        toldAtMillis = status.finishedAtMillis
        val action = when (status.phase) {
            Phase.NO_CALENDAR_PERMISSION -> R.string.sync_no_permission_action
            Phase.FAILED -> R.string.sync_failed_action
            else -> null
        }
        val answer = host.showSnackbar(
            message = context.getString(message),
            actionLabel = action?.let(context::getString),
            // WHY: ボタンを付けた時の既定は消えない知らせで、後の知らせが順番待ちのまま出なくなる
            duration = if (action == null) SnackbarDuration.Short else SnackbarDuration.Long,
        )
        if (answer != SnackbarResult.ActionPerformed) return@LaunchedEffect
        if (status.phase == Phase.FAILED) repository.requestManualSync() else fixPermission()
    }
}
