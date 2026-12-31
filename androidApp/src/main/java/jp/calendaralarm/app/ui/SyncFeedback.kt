package jp.calendaralarm.app.ui

import android.content.Context
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.flowWithLifecycle
import jp.calendaralarm.app.R
import jp.calendaralarm.app.data.AlarmRepository
import jp.calendaralarm.app.data.EventSwitchTrouble
import jp.calendaralarm.app.data.ManualSyncStatus
import jp.calendaralarm.app.data.ManualSyncStatus.Phase
import jp.calendaralarm.app.shared.logic.AlarmExpander
import jp.calendaralarm.app.ui.theme.NightIconButton
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

/** 画面の下の知らせ。画面を単体で出した時 (null) は何も出さない */
internal val LocalAppSnackbar: ProvidableCompositionLocal<SnackbarHostState?> = staticCompositionLocalOf { null }

private val SLOW_AFTER = 10.seconds

/** 一番長い知らせが出ている長さ。これより古い物は、回転の後でも出し直さない */
private val RESHOW_WITHIN = 10.seconds

/** 前の知らせが消えるのを待っている印。出た時刻の代わりに入れる */
private const val QUEUED = -1L

/** まだ出ていないか、出ている途中で画面が作り直されたか。[since] は出た時刻で、出し終えた後は 0 */
private fun shouldReshow(since: Long): Boolean =
    since == QUEUED || since != 0L && SystemClock.elapsedRealtime() - since in 0..RESHOW_WITHIN.inWholeMilliseconds

private class Notice(
    override val message: String,
    override val actionLabel: String?,
) : SnackbarVisuals {
    override val withDismissAction = false

    // WHY: ボタンを付けた時の既定は消えない知らせで、後の知らせが順番待ちのまま出なくなる
    override val duration = if (actionLabel == null) SnackbarDuration.Short else SnackbarDuration.Long
}

/**
 * [notice] を出す。前の知らせがあれば、消えるまで待ってから出る。
 * 画面に出た時に [claim] を呼び、false ならすぐ下げる (並んでいるもう1つの画面が先に出したか、もう古い)。
 * ホームへ出たら下げ、同じ画面へ戻った時に、まだ見せていないか出た直後だった物だけを出し直す
 */
private suspend fun SnackbarHostState.show(notice: Notice, screen: LifecycleOwner, claim: () -> Boolean): SnackbarResult {
    var shownAt = QUEUED
    // WHY: ホームの後ろでも知らせの時間は進む。出したままにすると、見えないまま消えて、戻っても出ない
    return flow {
        if (!shouldReshow(shownAt)) return@flow emit(SnackbarResult.Dismissed)
        val answer = coroutineScope {
            val watching = launch {
                val shown = snapshotFlow { currentSnackbarData }.first { it?.visuals === notice }
                if (shownAt != QUEUED || claim()) shownAt = SystemClock.elapsedRealtime() else shown?.dismiss()
            }
            try {
                showSnackbar(notice)
            } finally {
                watching.cancel()
            }
        }
        emit(answer)
    }.flowWithLifecycle(screen.lifecycle).firstOrNull() ?: SnackbarResult.Dismissed
}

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
    Phase.REFUSED -> if (status.refusedForPermission) R.string.sync_refused_permission else R.string.sync_refused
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
    val resources = LocalResources.current
    val screen = LocalLifecycleOwner.current
    val fixPermission by rememberUpdatedState(onFixPermission)
    // WHY: 出ている途中で画面が回転すると知らせごと消える。回転でだけ引き継がれるここに、出し始めた時刻を残して出し直す
    var showingSince by rememberSaveable { mutableStateOf(0L) }
    LaunchedEffect(status, host) {
        if (status.phase == Phase.RUNNING) {
            showingSince = 0L
            delay(SLOW_AFTER)
            if (!repository.claimSlowManualSyncNotice()) return@LaunchedEffect
            host.showSnackbar(resources.getString(R.string.sync_slow))
            return@LaunchedEffect
        }
        val message = manualSyncMessageRes(status) ?: return@LaunchedEffect
        val finishedAt = status.finishedAtMillis ?: return@LaunchedEffect
        // WHY: 「知らせた」は画面に出た時に付ける。ここで付けると、順番を待つ間に画面を閉じた時に失われる
        val reshow = shouldReshow(showingSince)
        if (repository.manualSyncTold(finishedAt) && !reshow) return@LaunchedEffect
        showingSince = QUEUED
        val needsPermission = status.phase == Phase.NO_CALENDAR_PERMISSION ||
            status.phase == Phase.REFUSED && status.refusedForPermission
        val action = when {
            needsPermission -> R.string.sync_no_permission_action
            status.phase == Phase.DONE -> null
            else -> R.string.sync_failed_action
        }
        val answer = host.show(Notice(resources.getString(message), action?.let(resources::getString)), screen) {
            showingSince = SystemClock.elapsedRealtime()
            repository.claimManualSyncNotice(finishedAt) || reshow
        }
        showingSince = 0L
        if (answer != SnackbarResult.ActionPerformed) return@LaunchedEffect
        if (needsPermission) fixPermission() else repository.requestManualSync()
    }
}

/**
 * 10秒後に鳴るテストを予約する。OS に断られたら [onRefused] を呼び、true が返った時だけ知らせる。
 * 前の知らせが消えるのを待つ間に押し直される事があるので、画面に出る時にもう一度呼んで確かめる
 */
internal suspend fun scheduleTestRing(
    repository: AlarmRepository,
    context: Context,
    snackbar: SnackbarHostState?,
    screen: LifecycleOwner,
    onRefused: () -> Boolean = { true },
) {
    val booked = repository.scheduleAdhoc(
        AlarmExpander.timerInstance(TEST_RING_DELAY_MS, Clock.System.now(), label = context.getString(R.string.ask_test_ring_label)),
    )
    if (booked || !onRefused()) return
    // WHY: 許可のせいでない時に許可を確かめさせると、直らない所を探し続ける
    val message = if (repository.canScheduleExact()) R.string.settings_test_ring_failed else R.string.settings_test_ring_refused
    snackbar?.show(Notice(context.getString(message), actionLabel = null), screen, claim = onRefused)
}

/** 予定ごとの変更が最後まで済まなかった時に知らせる。保存できたのに予約が前のままなら、その場で直しに行ける */
@Composable
internal fun EventSwitchSnackbarEffect(repository: AlarmRepository, host: SnackbarHostState, onFixPermission: () -> Unit) {
    val notices by repository.eventSwitchNotices.collectAsState()
    val next = notices.firstOrNull()
    val resources = LocalResources.current
    val accessibility = LocalAccessibilityManager.current
    val screen = LocalLifecycleOwner.current
    val fixPermission by rememberUpdatedState(onFixPermission)
    var showingSince by rememberSaveable { mutableStateOf(0L) }
    LaunchedEffect(next, host) {
        val notice = next ?: return@LaunchedEffect
        val reshow = shouldReshow(showingSince)
        // WHY: 並んでいるもう1つの画面がまだ出しているかもしれない。消える頃まで待って次へ進む。
        // 端末の「操作の待ち時間」を延ばしている人には、知らせも10秒より長く出る
        suspend fun finishAfterOther() {
            val shown = RESHOW_WITHIN.inWholeMilliseconds
            delay(
                accessibility?.calculateRecommendedTimeoutMillis(
                    shown, containsIcons = true, containsText = true, containsControls = true,
                ) ?: shown,
            )
            repository.finishEventSwitchNotice(notice)
        }
        if (repository.eventSwitchTold(notice) && !reshow) return@LaunchedEffect finishAfterOther()
        var mine = false
        showingSince = QUEUED
        val (message, action) = when (notice.trouble) {
            EventSwitchTrouble.NOT_SAVED -> R.string.agenda_switch_failed to null
            EventSwitchTrouble.NOT_BOOKED -> R.string.agenda_switch_not_booked to R.string.sync_failed_action
            EventSwitchTrouble.NO_CALENDAR_PERMISSION -> R.string.agenda_switch_not_booked to R.string.sync_no_permission_action
        }
        val answer = host.show(Notice(resources.getString(message), action?.let(resources::getString)), screen) {
            showingSince = SystemClock.elapsedRealtime()
            mine = repository.claimEventSwitchNotice(notice) || reshow
            mine
        }
        showingSince = 0L
        if (!mine) return@LaunchedEffect finishAfterOther()
        repository.finishEventSwitchNotice(notice)
        if (answer != SnackbarResult.ActionPerformed) return@LaunchedEffect
        if (notice.trouble == EventSwitchTrouble.NO_CALENDAR_PERMISSION) fixPermission() else repository.requestManualSync()
    }
}
