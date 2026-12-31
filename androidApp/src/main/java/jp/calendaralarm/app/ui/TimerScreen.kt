package jp.calendaralarm.app.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import jp.calendaralarm.app.R
import jp.calendaralarm.app.data.AlarmRepository
import jp.calendaralarm.app.data.SettingsRepository
import jp.calendaralarm.app.shared.logic.AlarmExpander
import jp.calendaralarm.app.shared.model.AlarmKind
import jp.calendaralarm.app.ui.theme.NightButton
import jp.calendaralarm.app.ui.theme.NightOutlineButton
import jp.calendaralarm.app.ui.theme.NightPageTitle
import jp.calendaralarm.app.ui.theme.NightTokens
import jp.calendaralarm.app.ui.theme.OutfitFontFamily
import kotlin.time.Clock
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * タイマー (エンジン経由で鳴る) とストップウォッチ (画面内のみ)。
 * タイマーの鳴動はアラームと同じ経路 = 止めるまで鳴る。
 */
@Composable
fun TimerScreen(repository: AlarmRepository, settings: SettingsRepository) {
    var tab by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        NightPageTitle(stringResource(R.string.timer_title))
        Column(
            Modifier.weight(1f).padding(start = 16.dp, end = 16.dp, top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(TimerLayoutSpec.GAP),
        ) {
            NightSegment(
                labels = listOf(stringResource(R.string.timer_title), stringResource(R.string.timer_stopwatch)),
                selected = tab,
                onSelect = { tab = it },
                modifier = Modifier.fillMaxWidth(),
            )
            when (tab) {
                0 -> TimerPane(repository, settings)
                else -> StopwatchPane()
            }
        }
    }
}

internal const val CLOCK_SIZE_DP = 248
internal const val CLOCK_TAG = "timer-clock"

/** タイマーとストップウォッチの縦の寸法。配置と輪の直径の計算で同じ値を使う */
internal object TimerLayoutSpec {
    val GAP = 22.dp
    val BOTTOM_PADDING = 16.dp
    val RING_MAX = CLOCK_SIZE_DP.dp
    val RING_MIN = 200.dp
    val CHIP_HEIGHT = 44.dp
    val START_HEIGHT = 64.dp
    val CONTROL_HEIGHT = 52.dp
    val LAP_LINE_HEIGHT = 23.25.sp
    val LAP_GAP = 6.dp
    const val LAPS_SHOWN = 5

    /** 面の高さから余白と輪以外の中身を引いた残りを、輪の直径にする */
    fun ringDiameter(paneHeight: Dp, belowRing: Dp): Dp =
        (paneHeight - BOTTOM_PADDING - belowRing).coerceIn(RING_MIN, RING_MAX)
}

internal const val RING_PANE_TAG = "timer-ring-pane"

/**
 * 輪と操作を上から間 22 で並べる面。低い画面では輪を縮め、それでも入らなければ縦に送る。
 * [belowRing] は輪より下の中身の高さ。
 */
@Composable
private fun RingPane(belowRing: Dp, content: @Composable ColumnScope.(ringDiameter: Dp) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val diameter = TimerLayoutSpec.ringDiameter(maxHeight, belowRing)
        Column(
            Modifier
                .fillMaxWidth()
                .testTag(RING_PANE_TAG)
                .verticalScroll(rememberScrollState())
                .padding(bottom = TimerLayoutSpec.BOTTOM_PADDING),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(TimerLayoutSpec.GAP),
        ) { content(diameter) }
    }
}

/** 文字盤の目盛り1本。角度は 12 時から時計回りの度。長さは文字盤が 248 の時の値 */
internal data class ClockTick(
    val angleDeg: Float,
    val innerRadiusDp: Float,
    val outerRadiusDp: Float,
    val strokeWidthDp: Float,
    val major: Boolean,
)

/** 描く順。細い目盛り 60本 (6° ごと) の上に、太い目盛り 12本 (30° ごと) を重ねる */
internal fun clockTicks(): List<ClockTick> =
    List(60) { ClockTick(it * 6f, 108.5f, 116f, 2.3f, major = false) } +
        List(12) { ClockTick(it * 30f, 102.5f, 116f, 3.8f, major = true) }

/** 文字盤 (.clock)。輪は半径 123・線 2・--div。細い目盛りは --out の濃さ .5、太い目盛りは --mu。低い画面では同じ比で縮める */
@Composable
private fun ClockRing(diameter: Dp, content: @Composable () -> Unit) {
    val ring = MaterialTheme.colorScheme.outlineVariant
    val minorColor = NightTokens.out.copy(alpha = 0.5f)
    val majorColor = MaterialTheme.colorScheme.onSurfaceVariant
    val ticks = remember { clockTicks() }
    Box(contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(diameter).testTag(CLOCK_TAG)) {
            val unit = size.minDimension / CLOCK_SIZE_DP
            drawCircle(color = ring, radius = 123 * unit, style = Stroke(width = 2 * unit))
            for (tick in ticks) {
                rotate(tick.angleDeg) {
                    drawLine(
                        color = if (tick.major) majorColor else minorColor,
                        start = Offset(center.x, center.y - tick.outerRadiusDp * unit),
                        end = Offset(center.x, center.y - tick.innerRadiusDp * unit),
                        strokeWidth = tick.strokeWidthDp * unit,
                        cap = StrokeCap.Butt,
                    )
                }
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
        if (timer != null) GAP + CONTROL_HEIGHT
        else GAP + CHIP_HEIGHT + GAP + START_HEIGHT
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
                            DateTimeText.format(LocalContext.current, DatePattern.TIME, timer.triggerAtMillis),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            NightOutlineButton(
                stringResource(R.string.common_cancel),
                onClick = { scope.launch { repository.onDismissed(timer.id) } },
                modifier = Modifier.fillMaxWidth(),
            )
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
            // 定型タイマープリセット (元アプリ: ゆで卵/パスタ等)。タップで分数セット、
            // 長押しで削除、「＋」で現在の分数を名前付き保存。
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                prefs?.timerPresets?.forEach { p ->
                    PresetChip(
                        label = "${p.label} ${timerDurationLabel(p.seconds)}",
                        selected = presetSeconds == p.seconds,
                        onClick = { presetSeconds = p.seconds },
                        onLongClick = { deletePreset = p },
                    )
                }
                PresetChip(
                    label = stringResource(R.string.timer_preset_add_symbol),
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
            NightButton(
                stringResource(R.string.common_start),
                onClick = {
                    val durationMillis = presetSeconds?.let { it * 1_000L }
                        ?: (minutesInput.toLongOrNull() ?: 0L) * 60_000L
                    if (durationMillis <= 0) return@NightButton
                    scope.launch {
                        val inst = AlarmExpander.timerInstance(
                            durationMillis = durationMillis,
                            now = Clock.System.now(),
                        )
                        repository.scheduleAdhoc(inst)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                height = TimerLayoutSpec.START_HEIGHT,
                fontSize = 20.sp,
            )
        }
    }
}

@Composable
private fun StopwatchPane() {
    var running by remember { mutableStateOf(false) }
    var baseMillis by remember { mutableLongStateOf(0L) }
    var accum by remember { mutableLongStateOf(0L) }
    var laps by remember { mutableStateOf(listOf<Long>()) }
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(running) {
        while (running) {
            nowMillis = System.currentTimeMillis()
            delay(50)
        }
    }
    val elapsed = accum + if (running) nowMillis - baseMillis else 0L

    val shownLaps = laps.asReversed().take(TimerLayoutSpec.LAPS_SHOWN)
    val lapHeight = with(LocalDensity.current) { TimerLayoutSpec.LAP_LINE_HEIGHT.toDp() }
    val belowRing = with(TimerLayoutSpec) {
        GAP + CONTROL_HEIGHT +
            if (shownLaps.isEmpty()) 0.dp else GAP + lapHeight * shownLaps.size + LAP_GAP * (shownLaps.size - 1)
    }

    RingPane(belowRing) { ringDiameter ->
        ClockRing(ringDiameter) {
            Text(
                formatStopwatch(elapsed),
                fontSize = 48.sp,
                fontFamily = OutfitFontFamily,
                fontWeight = FontWeight.Light,
                letterSpacing = (-0.03).em,
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            NightButton(
                stringResource(if (running) R.string.common_stop else R.string.common_start),
                onClick = {
                    if (running) {
                        accum += nowMillis - baseMillis
                        running = false
                    } else {
                        baseMillis = System.currentTimeMillis()
                        running = true
                    }
                },
                modifier = Modifier.weight(1.3f),
            )
            NightOutlineButton(
                stringResource(R.string.timer_lap),
                onClick = { laps = laps + elapsed },
                modifier = Modifier.weight(1f),
                enabled = running,
            )
            NightOutlineButton(
                stringResource(R.string.timer_reset),
                onClick = {
                    running = false; accum = 0L; laps = emptyList()
                },
                modifier = Modifier.weight(1f),
            )
        }
        if (shownLaps.isNotEmpty()) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                verticalArrangement = Arrangement.spacedBy(TimerLayoutSpec.LAP_GAP),
            ) {
                shownLaps.forEachIndexed { i, lap -> LapRow(laps.size - i, lap) }
            }
        }
    }
}

/** ラップの1行。時間の部分だけ Outfit 15sp onSurface */
@Composable
internal fun LapRow(index: Int, lapMillis: Long) {
    val time = formatStopwatch(lapMillis)
    val row = stringResource(R.string.timer_lap_row, index, time)
    val start = row.lastIndexOf(time)
    val timeStyle = SpanStyle(
        color = MaterialTheme.colorScheme.onSurface,
        fontSize = 15.sp,
        fontFamily = OutfitFontFamily,
    )
    Text(
        buildAnnotatedString {
            append(row)
            addStyle(timeStyle, start, start + time.length)
        },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 13.sp,
        lineHeight = TimerLayoutSpec.LAP_LINE_HEIGHT,
        // WHY: 既定では1行の文字に行の高さが効かない
        style = LocalTextStyle.current.copy(
            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
        ),
    )
}

/** プリセット用チップ (長押し対応のため FilterChip ではなく自前)。.c: 高さ 44・角 20・左右 15。「＋」は板に無く、枠を残す */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PresetChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    dashed: Boolean = false,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = if (selected) MaterialTheme.colorScheme.primary else NightTokens.raised,
        border = when {
            selected -> null
            dashed -> BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            else -> BorderStroke(1.dp, NightTokens.hair)
        },
        modifier = Modifier.height(TimerLayoutSpec.CHIP_HEIGHT).combinedClickable(
            onClick = onClick,
            onLongClick = onLongClick,
        ),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                label,
                modifier = Modifier.padding(horizontal = 15.dp),
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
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

/** ダイヤル中央の分数ホイール (.wh)。スナップで1-90分、中央の値が選択分。前後の数は1つずつ見せる (標準の文字で高さ 118) */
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
    val density = LocalDensity.current
    val selectedHeight = with(density) { 56.sp.toDp() }
    val sideHeight = with(density) { 29.sp.toDp() }
    val rowGap = 2.dp
    androidx.compose.foundation.lazy.LazyColumn(
        state = listState,
        flingBehavior = androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior(listState),
        modifier = Modifier.height(selectedHeight + (sideHeight + rowGap) * 2),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = sideHeight + rowGap),
        verticalArrangement = Arrangement.spacedBy(rowGap),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        items(90) { i ->
            val sel = i + 1 == (centerItem ?: minutes)
            Row(
                Modifier.height(if (sel) selectedHeight else sideHeight),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    "${i + 1}",
                    // WHY: Compose は行を書体の高さ (1.26 倍) より低くしないので、枠からはみ出させて中央に置く
                    modifier = Modifier.wrapContentHeight(unbounded = true),
                    fontSize = if (sel) 56.sp else 24.sp,
                    fontFamily = OutfitFontFamily,
                    fontWeight = if (sel) FontWeight.Light else FontWeight.Normal,
                    color = if (sel) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (sel) {
                    Text(
                        stringResource(R.string.unit_minutes_short),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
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
