package com.calendaralarm.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.calendaralarm.R
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.calendaralarm.data.AlarmRepository
import com.calendaralarm.data.SettingsRepository
import com.calendaralarm.shared.logic.AlarmExpander
import com.calendaralarm.ui.theme.OutfitFontFamily
import com.calendaralarm.shared.model.AlarmKind
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlinx.datetime.Instant
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/**
 * タイマー (エンジン経由で鳴る) とストップウォッチ (画面内のみ)。
 * タイマーの鳴動はアラームと同じ経路 = 止めるまで鳴る。
 */
@Composable
fun TimerScreen(
    repository: AlarmRepository,
    settings: SettingsRepository,
    /** 試験用。動作させるとテストの時計が静まらないので、ラップは外から入れられるようにする */
    initialLaps: List<Long> = emptyList(),
) {
    var tab by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        Text(
            stringResource(R.string.timer_title),
            fontSize = 30.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 20.dp, top = 58.dp),
        )
        NightSegment(
            labels = listOf(stringResource(R.string.timer_title), stringResource(R.string.timer_stopwatch)),
            selected = tab,
            onSelect = { tab = it },
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp).fillMaxWidth(),
        )
        when (tab) {
            0 -> TimerPane(repository, settings)
            else -> StopwatchPane(initialLaps)
        }
    }
}

/** タイマーとストップウォッチの縦の寸法。配置と輪の直径の計算で同じ値を使う */
internal object TimerLayoutSpec {
    val PANE_PADDING = 24.dp
    val RING_MAX = 260.dp
    val RING_MIN = 200.dp
    val RING_GAP = 28.dp
    val CHIP_HEIGHT = 44.dp
    val START_HEIGHT = 64.dp
    val RUNNING_GAP = 32.dp
    val CONTROL_HEIGHT = 52.dp
    val LAP_GAP = 16.dp
    const val LAPS_SHOWN = 5

    /** 面の高さから余白と輪以外の中身を引いた残りを、輪の直径にする */
    fun ringDiameter(paneHeight: Dp, belowRing: Dp): Dp =
        (paneHeight - PANE_PADDING * 2 - belowRing).coerceIn(RING_MIN, RING_MAX)
}

/**
 * 輪と操作を中央に置く面。低い画面では輪を縮め、それでも入らなければ縦に送る。
 * [belowRing] は輪より下の中身の高さ。
 */
@Composable
private fun RingPane(belowRing: Dp, content: @Composable ColumnScope.(ringDiameter: Dp) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val diameter = TimerLayoutSpec.ringDiameter(maxHeight, belowRing)
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                // 送りの内側でも面の高さは保つ (中央寄せのため)
                .heightIn(min = maxHeight)
                .padding(TimerLayoutSpec.PANE_PADDING),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) { content(diameter) }
    }
}

/**
 * 時計フェイス風リング。60分の目盛りを描き、中央に大きな数字を置く。
 * 進捗は持たない (鳴動エンジン側は残秒しか知らない) が、視覚的な「時計らしさ」を出す。
 */
@Composable
private fun ClockRing(diameter: Dp, content: @Composable () -> Unit) {
    val ring = MaterialTheme.colorScheme.outlineVariant
    val accent = MaterialTheme.colorScheme.primary
    Box(contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(diameter)) {
            val r = size.minDimension / 2f
            drawCircle(
                color = ring,
                radius = r - 3.dp.toPx(),
                style = Stroke(width = 2.dp.toPx()),
            )
            for (i in 0 until 60) {
                val major = i % 5 == 0
                val angle = Math.toRadians((i * 6 - 90).toDouble())
                val outer = r - 8.dp.toPx()
                val inner = outer - (if (major) 14.dp else 7.dp).toPx()
                drawLine(
                    color = if (i == 0) accent else ring,
                    start = Offset(
                        center.x + outer * cos(angle).toFloat(),
                        center.y + outer * sin(angle).toFloat(),
                    ),
                    end = Offset(
                        center.x + inner * cos(angle).toFloat(),
                        center.y + inner * sin(angle).toFloat(),
                    ),
                    strokeWidth = (if (major) 3.dp else 1.5.dp).toPx(),
                    cap = StrokeCap.Round,
                )
            }
        }
        content()
    }
}

@Composable
private fun TimerPane(repository: AlarmRepository, settings: SettingsRepository) {
    val scope = rememberCoroutineScope()
    val pending by repository.pendingFlow().collectAsState(initial = emptyList())
    val timer = pending.firstOrNull { it.kind == AlarmKind.TIMER }
    val prefs by settings.flow.collectAsState(initial = null)

    var minutesInput by remember { mutableStateOf("5") }
    // プリセット選択時の秒指定 (分未満のプリセットを表すため分数入力と別に持つ)
    var presetSeconds by remember { mutableStateOf<Int?>(null) }
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var showAddPreset by remember { mutableStateOf(false) }
    var deletePreset by remember { mutableStateOf<SettingsRepository.TimerPreset?>(null) }

    // タイマーが無いのに500ms刻みで再コンポーズし続けないようガード
    LaunchedEffect(timer?.id) {
        while (timer != null) {
            nowMillis = System.currentTimeMillis()
            delay(500)
        }
    }

    val belowRing = with(TimerLayoutSpec) {
        if (timer != null) RUNNING_GAP + CONTROL_HEIGHT
        else RING_GAP + CHIP_HEIGHT + RING_GAP + START_HEIGHT
    }
    RingPane(belowRing) { ringDiameter ->
        if (timer != null) {
            val remain = (timer.triggerAtMillis - nowMillis).coerceAtLeast(0)
            ClockRing(ringDiameter) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        formatRemaining(remain),
                        fontSize = 48.sp,
                        fontFamily = OutfitFontFamily,
                        fontWeight = FontWeight.Light,
                        letterSpacing = (-2).sp,
                    )
                    Text(
                        stringResource(
                            R.string.timer_rings_at,
                            SimpleDateFormat("H:mm", Locale.getDefault()).format(Date(timer.triggerAtMillis)),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(TimerLayoutSpec.RUNNING_GAP))
            OutlinedButton(
                onClick = { scope.launch { repository.onDismissed(timer.id) } },
                modifier = Modifier.height(TimerLayoutSpec.CONTROL_HEIGHT),
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        } else {
            ClockRing(ringDiameter) {
                // ダイヤル中央は分数ホイール (Outfit 大数字 + 「分」)。スナップで1-90分。
                MinuteWheel(
                    minutes = presetSeconds?.let { it / 60 } ?: (minutesInput.toIntOrNull() ?: 5),
                    onMinutes = {
                        presetSeconds = null
                        minutesInput = it.toString()
                    },
                )
            }
            Spacer(Modifier.height(TimerLayoutSpec.RING_GAP))
            // 定型タイマープリセット (元アプリ: ゆで卵/パスタ等)。タップで分数セット、
            // 長押しで削除、「＋」で現在の分数を名前付き保存。
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                prefs?.timerPresets?.forEach { p ->
                    PresetChip(
                        label = "${p.label} ${p.durationLabel()}",
                        selected = presetSeconds == p.seconds,
                        onClick = { presetSeconds = p.seconds },
                        onLongClick = { deletePreset = p },
                    )
                }
                PresetChip(
                    label = "＋",
                    selected = false,
                    onClick = { showAddPreset = true },
                    dashed = true,
                )
            }
            if (showAddPreset) {
                AddPresetDialog(
                    initialMinutes = minutesInput.toIntOrNull() ?: 5,
                    onDismiss = { showAddPreset = false },
                    onSave = { label, minutes ->
                        scope.launch {
                            val cur = prefs?.timerPresets ?: emptyList()
                            settings.setTimerPresets(
                                cur + SettingsRepository.TimerPreset(label, minutes * 60),
                            )
                        }
                        showAddPreset = false
                    },
                )
            }
            deletePreset?.let { target ->
                AlertDialog(
                    onDismissRequest = { deletePreset = null },
                    confirmButton = {
                        TextButton(onClick = {
                            scope.launch {
                                val cur = prefs?.timerPresets ?: emptyList()
                                settings.setTimerPresets(cur - target)
                            }
                            deletePreset = null
                        }) { Text(stringResource(R.string.common_delete)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { deletePreset = null }) { Text(stringResource(R.string.common_back)) }
                    },
                    text = { Text(stringResource(R.string.timer_preset_delete_confirm, target.label)) },
                )
            }
            Spacer(Modifier.height(TimerLayoutSpec.RING_GAP))
            Button(
                onClick = {
                    val durationMillis = presetSeconds?.let { it * 1_000L }
                        ?: (minutesInput.toLongOrNull() ?: 0L) * 60_000L
                    if (durationMillis <= 0) return@Button
                    scope.launch {
                        val inst = AlarmExpander.timerInstance(
                            durationMillis = durationMillis,
                            now = Clock.System.now(),
                        )
                        repository.scheduleAdhoc(inst)
                    }
                },
                modifier = Modifier.fillMaxWidth().height(TimerLayoutSpec.START_HEIGHT),
                shape = RoundedCornerShape(32.dp),
            ) { Text(stringResource(R.string.common_start), fontSize = 20.sp, fontWeight = FontWeight.SemiBold) }
        }
    }
}

@Composable
private fun StopwatchPane(initialLaps: List<Long>) {
    var running by remember { mutableStateOf(false) }
    var baseMillis by remember { mutableLongStateOf(0L) }
    var accum by remember { mutableLongStateOf(0L) }
    var laps by remember { mutableStateOf(initialLaps) }
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(running) {
        while (running) {
            nowMillis = System.currentTimeMillis()
            delay(50)
        }
    }
    val elapsed = accum + if (running) nowMillis - baseMillis else 0L

    val lapStyle = MaterialTheme.typography.bodyMedium
    val lapHeight = with(LocalDensity.current) { lapStyle.lineHeight.toDp() }
    val shownLaps = laps.asReversed().take(TimerLayoutSpec.LAPS_SHOWN)
    val belowRing = with(TimerLayoutSpec) { RING_GAP + CONTROL_HEIGHT + LAP_GAP } + lapHeight * shownLaps.size

    RingPane(belowRing) { ringDiameter ->
        ClockRing(ringDiameter) {
            Text(
                formatStopwatch(elapsed),
                fontSize = 48.sp,
                fontFamily = OutfitFontFamily,
                fontWeight = FontWeight.Light,
                letterSpacing = (-2).sp,
            )
        }
        Spacer(Modifier.height(TimerLayoutSpec.RING_GAP))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = {
                    if (running) {
                        accum += nowMillis - baseMillis
                        running = false
                    } else {
                        baseMillis = System.currentTimeMillis()
                        running = true
                    }
                },
                modifier = Modifier.height(TimerLayoutSpec.CONTROL_HEIGHT),
            ) {
                Text(stringResource(if (running) R.string.common_stop else R.string.common_start), fontSize = 16.sp)
            }
            OutlinedButton(
                onClick = { laps = laps + elapsed },
                enabled = running,
                modifier = Modifier.height(TimerLayoutSpec.CONTROL_HEIGHT),
            ) { Text(stringResource(R.string.timer_lap)) }
            OutlinedButton(
                onClick = {
                    running = false; accum = 0L; laps = emptyList()
                },
                modifier = Modifier.height(TimerLayoutSpec.CONTROL_HEIGHT),
            ) { Text(stringResource(R.string.timer_reset)) }
        }
        Spacer(Modifier.height(TimerLayoutSpec.LAP_GAP))
        shownLaps.forEachIndexed { i, lap ->
            Text(
                stringResource(R.string.timer_lap_row, laps.size - i, formatStopwatch(lap)),
                style = lapStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** プリセット用チップ (長押し対応のため FilterChip ではなく自前)。Night UI: 44h, r14, 選択=accent縁。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PresetChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    dashed: Boolean = false,
) {
    val accent = MaterialTheme.colorScheme.primary
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) accent.copy(alpha = 0.15f)
        else MaterialTheme.colorScheme.surfaceContainer,
        border = androidx.compose.foundation.BorderStroke(
            width = if (dashed || selected) 1.dp else 0.dp,
            color = if (selected) accent
            else MaterialTheme.colorScheme.outline,
        ),
        modifier = Modifier.height(TimerLayoutSpec.CHIP_HEIGHT).combinedClickable(
            onClick = onClick,
            onLongClick = onLongClick,
        ),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                label,
                modifier = Modifier.padding(horizontal = 14.dp),
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 現在の分数を名前付きプリセットとして保存する小さなダイアログ。 */
@Composable
private fun AddPresetDialog(
    initialMinutes: Int,
    onDismiss: () -> Unit,
    onSave: (String, Int) -> Unit,
) {
    var label by remember { mutableStateOf("") }
    var minutes by remember { mutableStateOf(initialMinutes.toString()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = {
                    val m = minutes.toIntOrNull() ?: return@TextButton
                    if (m <= 0 || label.isBlank()) return@TextButton
                    onSave(label.trim(), m)
                },
            ) { Text(stringResource(R.string.common_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_back)) } },
        title = { Text(stringResource(R.string.timer_preset_add)) },
        text = {
            Column {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it.take(12) },
                    label = { Text(stringResource(R.string.timer_preset_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = minutes,
                    onValueChange = { minutes = it.filter { c -> c.isDigit() }.take(3) },
                    label = { Text(stringResource(R.string.timer_preset_minutes)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
    )
}

/** ダイヤル中央の分数ホイール。スナップで1-90分、中央の値が選択分。 */
@Composable
private fun MinuteWheel(minutes: Int, onMinutes: (Int) -> Unit) {
    val listState = androidx.compose.foundation.lazy.rememberLazyListState(
        initialFirstVisibleItemIndex = (minutes - 1).coerceIn(0, 89),
    )
    // 中央にあるアイテムを選択分として確定する
    val centerItem by remember(listState) {
        androidx.compose.runtime.derivedStateOf {
            val info = listState.layoutInfo
            val center = (info.viewportStartOffset + info.viewportEndOffset) / 2
            info.visibleItemsInfo.minByOrNull {
                kotlin.math.abs(it.offset + it.size / 2 - center)
            }?.index?.plus(1)
        }
    }
    LaunchedEffect(centerItem) {
        centerItem?.let { if (it != minutes) onMinutes(it) }
    }
    androidx.compose.foundation.lazy.LazyColumn(
        state = listState,
        flingBehavior = androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior(listState),
        modifier = Modifier.height(120.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        items(90) { i ->
            val sel = i + 1 == (centerItem ?: minutes)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${i + 1}",
                    fontSize = if (sel) 48.sp else 24.sp,
                    fontFamily = OutfitFontFamily,
                    fontWeight = if (sel) FontWeight.Light else FontWeight.ExtraLight,
                    color = if (sel) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (sel) {
                    Text(
                        stringResource(R.string.unit_minutes_short),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 4.dp, top = 8.dp),
                    )
                }
            }
        }
    }
}

private fun formatRemaining(ms: Long): String {
    val totalSec = ms / 1000
    return "%d:%02d".format(totalSec / 60, totalSec % 60)
}

private fun formatStopwatch(ms: Long): String {
    val t = ms / 10
    return "%d:%02d.%02d".format(t / 6000, (t / 100) % 60, t % 100)
}
