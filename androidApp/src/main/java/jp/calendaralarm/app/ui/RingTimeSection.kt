package jp.calendaralarm.app.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import jp.calendaralarm.app.R
import jp.calendaralarm.app.data.SettingsRepository
import jp.calendaralarm.app.shared.logic.SettingsPreview
import jp.calendaralarm.app.shared.model.EventAction
import jp.calendaralarm.app.ui.theme.AppFontFamily
import jp.calendaralarm.app.ui.theme.NightCard
import jp.calendaralarm.app.ui.theme.NightChip
import jp.calendaralarm.app.ui.theme.NightShapes
import jp.calendaralarm.app.ui.theme.NightSwitch
import jp.calendaralarm.app.ui.theme.NightTokens
import jp.calendaralarm.app.ui.theme.NightType
import jp.calendaralarm.app.ui.theme.OutfitFontFamily

internal const val RING_TIME_SECTION_TAG = "ring_time_section"
internal const val RING_TIME_LINE_TAG = "ring_time_line"

private const val MINUTES_PER_DAY = 24 * 60
private val PER_EVENT_CHOICES = listOf(0, 5, 10, 15)

/** 「鳴る時刻」の線に置く点。[minuteOfDay] は例の予定 (9:00) に当てはめた時刻 */
internal data class RingTimePoint(val minuteOfDay: Int, val sources: List<RingTimeSource>)

internal enum class RingTimeSource { APP, GOOGLE, EVENT }

/** 既定の動作 [action] の時刻が、設定のせいで鳴らないか。「すべてミュート」が止めるのはアラームだけ (AlarmExpander と同じ) */
internal fun ringSilenced(action: EventAction, muteAll: Boolean): Boolean =
    action == EventAction.MUTE || (muteAll && action == EventAction.ALARM)

/**
 * 線に置く点を、時刻の早い順に返す。同じ時刻の点は1つにまとめる。最後は必ず予定 (EVENT) を含む点。
 * [minutesBefore] が null なら、アプリの時刻では鳴らさない (「カレンダーの通知どおり」, #482)
 */
internal fun ringTimePoints(minutesBefore: Int?, followCalendar: Boolean): List<RingTimePoint> {
    val event = SettingsPreview.SAMPLE_EVENT_MINUTE
    return buildList {
        if (minutesBefore != null) add(event - minutesBefore to RingTimeSource.APP)
        if (followCalendar) add(event - SettingsPreview.SAMPLE_GOOGLE_REMINDER_MINUTES to RingTimeSource.GOOGLE)
        add(event to RingTimeSource.EVENT)
    }
        .groupBy({ it.first }, { it.second })
        .entries
        // WHY: 前の日の時刻は 0〜1439 に直すと予定より遅い数になるので、直す前の値で並べる
        .sortedBy { it.key }
        .map { (minute, sources) -> RingTimePoint(minute.mod(MINUTES_PER_DAY), sources) }
}

/**
 * 「（前日 9:00 にも鳴る）」に入れる時刻の文字。追加リマインダーが無ければ null。
 * WHY: 日付と時刻の語順は言葉で違う (前日 9:00 / 9:00 the day before) ので、組み立ては呼ぶ側から受け取る
 */
internal fun extraRingTimesText(
    extraOffsets: List<Int>,
    clock: (minuteOfDay: Int) -> String,
    dayBefore: (time: String) -> String,
    daysBefore: (days: Int, time: String) -> String,
    separator: String,
): String? = extraOffsets.sorted().takeIf { it.isNotEmpty() }?.joinToString(separator) { offset ->
    val minute = SettingsPreview.SAMPLE_EVENT_MINUTE - offset
    val time = clock(minute.mod(MINUTES_PER_DAY))
    // WHY: 10時間前のように 24 時間より短くても前の日になる物があるので、分数でなく日の境目で数える
    when (val days = -minute.floorDiv(MINUTES_PER_DAY)) {
        0 -> time
        1 -> dayBefore(time)
        else -> daysBefore(days, time)
    }
}

internal fun extraRingTimesText(context: Context, extraOffsets: List<Int>): String? {
    val res = context.resources
    return extraRingTimesText(
        extraOffsets,
        clock = { DateTimeText.clock(context, it) },
        dayBefore = { res.getString(R.string.settings_ring_time_day_before, it) },
        daysBefore = { days, time -> res.getQuantityString(R.plurals.settings_ring_time_days_before, days, days, time) },
        separator = res.getString(R.string.settings_preview_time_separator),
    )
}

private fun sourcesText(context: Context, sources: List<RingTimeSource>): String =
    sources.joinToString(context.getString(R.string.settings_preview_source_separator)) {
        context.getString(
            when (it) {
                RingTimeSource.APP -> R.string.settings_ring_time_source_app
                RingTimeSource.GOOGLE -> R.string.settings_ring_time_source_google
                RingTimeSource.EVENT -> R.string.settings_ring_time_source_event
            },
        )
    }

/**
 * 線の読み上げ。「8:50 に鳴る（アプリ）・8:55 に鳴る（Google）・9:00 の予定」
 * WHY: 予定だけの点は鳴る時刻ではない。名前を並べるだけだと、開始時にも鳴ると聞こえる
 */
internal fun ringTimesText(context: Context, points: List<RingTimePoint>): String =
    points.joinToString(context.getString(R.string.settings_preview_time_separator)) {
        val time = DateTimeText.clock(context, it.minuteOfDay)
        if (it.sources == listOf(RingTimeSource.EVENT)) {
            context.getString(R.string.settings_ring_time_spoken_event, time)
        } else {
            context.getString(R.string.settings_ring_time_spoken_ring, time, sourcesText(context, it.sources))
        }
    }

/**
 * 設定の「鳴らす時刻」(板 ⑤ の列2, #207)。カード3枚: カレンダーの通知に従う / このアプリで足す時刻 / 鳴る時刻。
 * [calendarOnly] は「カレンダーの通知どおり」(#482)。アプリの何分前を使わず、カレンダーの通知の時刻にだけ鳴らす。
 * [startSilenced] と [reminderSilenced] は「鳴らさない」や「すべてミュート」で鳴らない時刻。線に出すと、鳴ると読める。
 * NOTE: 板には無いが、新しく入れた人の既定なので、選べる形で「予定ごとに1つ」の札に残す
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RingTimeSection(
    followCalendar: Boolean,
    minutesBefore: Int,
    extraOffsets: List<Int>,
    onFollowCalendarChange: (Boolean) -> Unit,
    onMinutesBeforeChange: (Int) -> Unit,
    onRemoveExtra: (Int) -> Unit,
    onAddExtra: () -> Unit,
    calendarOnly: Boolean = false,
    onCalendarOnly: () -> Unit = {},
    startSilenced: Boolean = false,
    reminderSilenced: Boolean = false,
) {
    Column(
        Modifier.fillMaxWidth().testTag(RING_TIME_SECTION_TAG),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        NightCard(spacing = 6.dp) {
            // 行全体を切り替えの対象にして、読み上げでは見出しとスイッチの状態を1つとして読む
            Row(
                Modifier
                    .fillMaxWidth()
                    .toggleable(value = followCalendar, role = Role.Switch, onValueChange = onFollowCalendarChange),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CardTitle(stringResource(R.string.settings_ring_time_follow), Modifier.weight(1f))
                NightSwitch(
                    checked = followCalendar,
                    onCheckedChange = null,
                    modifier = Modifier.minimumInteractiveComponentSize(),
                )
            }
            CardNote(stringResource(R.string.settings_ring_time_follow_desc))
            // 切っている間はカレンダーの通知で鳴らないので、読めない通知の話もしない
            if (followCalendar) {
                CardNote(
                    if (calendarOnly) {
                        // WHY: この時は「予定ごとに1つ」で時刻を選んでいないので、下を見ても何分前か分からない
                        stringResource(R.string.settings_ring_time_follow_default_note_saved, leadLabel(minutesBefore))
                    } else {
                        stringResource(R.string.settings_ring_time_follow_default_note)
                    },
                )
            }
        }
        NightCard {
            Column {
                CardTitle(stringResource(R.string.settings_ring_time_app), Modifier.semantics { heading() })
                CardNote(stringResource(R.string.settings_ring_time_app_desc))
            }
            CardNote(stringResource(R.string.settings_ring_time_per_event))
            ChipFlow {
                // WHY: 札に無い値を保存している人がいる。選んでいる物が見えないと、何分前に鳴るか分からない
                (PER_EVENT_CHOICES + minutesBefore).distinct().forEach { m ->
                    NightChip(
                        leadLabel(m),
                        selected = !calendarOnly && m == minutesBefore,
                        onClick = { onMinutesBeforeChange(m) },
                        wrap = true,
                    )
                }
                NightChip(
                    stringResource(R.string.settings_ring_timing_follow_calendar),
                    selected = calendarOnly,
                    onClick = onCalendarOnly,
                    modifier = Modifier.testTag("ring_timing_follow_calendar"),
                    wrap = true,
                )
            }
            if (calendarOnly) CardNote(stringResource(R.string.settings_ring_timing_follow_hint))
            CardNote(stringResource(R.string.settings_ring_time_all_events))
            ChipFlow {
                extraOffsets.forEach { m -> ExtraChip(reminderOffsetLabel(m)) { onRemoveExtra(m) } }
                AddChip(onAddExtra)
            }
        }
        RingTimePreviewCard(followCalendar, minutesBefore, extraOffsets, calendarOnly, startSilenced, reminderSilenced)
    }
}

/** 今の設定で鳴る時刻。設定のトップと「鳴らす時刻」の両方に出す (#211) */
@Composable
internal fun RingTimePreviewCard(p: SettingsRepository.Settings) = RingTimePreviewCard(
    followCalendar = p.importEventReminders || p.followCalendarReminders,
    minutesBefore = p.defaultMinutesBefore,
    extraOffsets = p.extraReminderOffsets,
    calendarOnly = p.followCalendarReminders,
    startSilenced = ringSilenced(p.defaultStartAction, p.muteAll),
    reminderSilenced = ringSilenced(p.defaultReminderAction, p.muteAll),
)

@Composable
private fun RingTimePreviewCard(
    followCalendar: Boolean,
    minutesBefore: Int,
    extraOffsets: List<Int>,
    calendarOnly: Boolean,
    startSilenced: Boolean,
    reminderSilenced: Boolean,
) {
    val context = LocalContext.current
    NightCard(spacing = 4.dp) {
        Text(
            stringResource(R.string.settings_ring_time_preview),
            style = NightType.eyebrow,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.semantics { heading() },
        )
        val event = stringResource(
            R.string.settings_ring_time_preview_event,
            DateTimeText.clock(context, SettingsPreview.SAMPLE_EVENT_MINUTE),
        )
        val extra = extraRingTimesText(context, extraOffsets.takeUnless { reminderSilenced }.orEmpty())
            ?.let { stringResource(R.string.settings_ring_time_preview_extra, it) }
        CardNote(event + extra.orEmpty())
        RingTimeLine(
            ringTimePoints(
                minutesBefore.takeUnless { calendarOnly || startSilenced },
                followCalendar = followCalendar && !reminderSilenced,
            ),
        )
        if (startSilenced || reminderSilenced) CardNote(stringResource(R.string.settings_ring_time_preview_silenced))
        CardNote(stringResource(R.string.settings_ring_time_preview_once))
    }
}

/** 板の .t */
@Composable
private fun CardTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = NightType.rowTitle, color = MaterialTheme.colorScheme.onSurface)
}

/** 板の .m */
@Composable
private fun CardNote(text: String) {
    Text(text, fontSize = 13.sp, lineHeight = 1.55.em, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChipFlow(content: @Composable () -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

/** 板の .kw。押すと消える */
@Composable
private fun ExtraChip(label: String, onRemove: () -> Unit) {
    Row(
        Modifier
            .heightIn(min = 40.dp)
            .clip(NightShapes.pill)
            .background(NightTokens.accentSoft)
            .clickable(role = Role.Button, onClick = onRemove)
            .padding(start = 14.dp, end = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            color = MaterialTheme.colorScheme.primary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f, fill = false),
        )
        Icon(
            Icons.Default.Close,
            contentDescription = stringResource(R.string.common_delete),
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
    }
}

/** 見た目は板の .c。WHY: NightChip は選ぶ札で「未選択」と読まれるので、押すだけのボタンは分ける */
@Composable
private fun AddChip(onClick: () -> Unit) {
    Row(
        Modifier
            .heightIn(min = 40.dp)
            .clip(NightShapes.pill)
            .background(NightTokens.raised)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.common_add),
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

private class LineEntry(val time: String, val name: String, val color: Color)

private val LINE_MARGIN = 10.dp
private val LINE_LABEL_GAP = 6.dp
private val DOT_SIZE = 14.dp
private val DOT_RING = 4.dp

// 板の点の位置。少ない時は右 (予定の側) へ寄せる
private val LINE_POSITIONS = listOf(0.20f, 0.56f, 0.92f)

private val lineTimeStyle = TextStyle(
    fontFamily = OutfitFontFamily, fontSize = 15.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum",
)
private val lineNameStyle = TextStyle(fontFamily = AppFontFamily, fontSize = 11.sp)

/**
 * 板の .tl。時刻の点を横の線に並べ、点の上に時刻、下に名前を置く。
 * WHY: 大きい文字や12時間表記では隣の文字と重なるので、入らない時は同じ点を縦に並べる
 */
@Composable
private fun RingTimeLine(points: List<RingTimePoint>) {
    val context = LocalContext.current
    val entries = points.map {
        LineEntry(
            time = DateTimeText.clock(context, it.minuteOfDay),
            name = sourcesText(context, it.sources),
            color = when {
                RingTimeSource.EVENT in it.sources -> MaterialTheme.colorScheme.onSurface
                RingTimeSource.APP in it.sources -> MaterialTheme.colorScheme.primary
                else -> NightTokens.google
            },
        )
    }
    val description = ringTimesText(context, points)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .testTag(RING_TIME_LINE_TAG)
            // WHY: 点の位置と色は読み上げで伝わらない。時刻と出どころを1つの文にして読む
            .semantics(mergeDescendants = true) { contentDescription = description },
    ) {
        val fits = with(density) {
            val margin = LINE_MARGIN.toPx()
            val track = constraints.maxWidth - margin * 2
            val centers = LINE_POSITIONS.takeLast(entries.size).map { margin + track * it }
            fun fits(labels: List<String>, style: TextStyle): Boolean {
                val spans = labels.zip(centers) { label, center ->
                    val width = measurer.measure(label, style, softWrap = false).size.width
                    val left = labelLeft(center, width, constraints.maxWidth.toFloat())
                    left to left + width
                }
                return spans.first().first >= 0f &&
                    spans.zipWithNext().all { (a, b) -> b.first - a.second >= LINE_LABEL_GAP.toPx() }
            }
            fits(entries.map { it.time }, lineTimeStyle) && fits(entries.map { it.name }, lineNameStyle)
        }
        if (fits) HorizontalLine(entries) else VerticalLine(entries)
    }
}

/** 文字の左端。点の真ん中にそろえ、右のカードの余白へはみ出す分だけ左へ寄せる */
private fun labelLeft(center: Float, width: Int, right: Float): Float = minOf(center - width / 2f, right - width)

@Composable
private fun HorizontalLine(entries: List<LineEntry>) {
    val positions = LINE_POSITIONS.takeLast(entries.size)
    val rail = MaterialTheme.colorScheme.outline
    val card = MaterialTheme.colorScheme.surfaceContainerLow
    Layout(
        modifier = Modifier.fillMaxWidth().padding(horizontal = LINE_MARGIN),
        content = {
            entries.forEach { LineTime(it) }
            entries.forEach { LineName(it) }
            LineRail(positions, entries.map { it.color }, rail, card)
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val count = entries.size
        val texts = measurables.take(count * 2).map { it.measure(Constraints()) }
        val times = texts.take(count)
        val names = texts.drop(count)
        // 文字を大きくして時刻が板の 24 より高くなった分だけ、線と名前を下げる
        val shift = (times.maxOf { it.height } - 24.dp.roundToPx()).coerceAtLeast(0)
        val nameTop = 45.dp.roundToPx() + shift
        val height = maxOf(64.dp.roundToPx(), nameTop + names.maxOf { it.height })
        val dots = measurables.last().measure(Constraints.fixed(width, DOT_SIZE.roundToPx()))
        layout(width, height) {
            dots.place(0, 24.dp.roundToPx() + shift)
            positions.forEachIndexed { i, position ->
                val center = width * position
                val right = width + LINE_MARGIN.toPx()
                times[i].place(labelLeft(center, times[i].width, right).toInt(), 0)
                names[i].place(labelLeft(center, names[i].width, right).toInt(), nameTop)
            }
        }
    }
}

@Composable
private fun LineRail(positions: List<Float>, colors: List<Color>, rail: Color, card: Color) {
    Layout(
        modifier = Modifier.drawBehind {
            drawRoundRect(
                rail,
                topLeft = Offset(0f, center.y - 1.dp.toPx()),
                size = Size(size.width, 2.dp.toPx()),
                cornerRadius = CornerRadius(1.dp.toPx()),
            )
            positions.zip(colors) { position, color -> drawDot(color, card, Offset(size.width * position, center.y)) }
        },
        content = {},
    ) { _, constraints -> layout(constraints.maxWidth, constraints.maxHeight) {} }
}

/** 板の .dot。周りの輪は面の色で、線を点の手前で切って見せる */
private fun DrawScope.drawDot(color: Color, card: Color, at: Offset) {
    drawCircle(card, radius = (DOT_SIZE / 2 + DOT_RING).toPx(), center = at)
    drawCircle(color, radius = (DOT_SIZE / 2).toPx(), center = at)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VerticalLine(entries: List<LineEntry>) {
    val rail = MaterialTheme.colorScheme.outline
    val card = MaterialTheme.colorScheme.surfaceContainerLow
    Column(Modifier.fillMaxWidth().padding(horizontal = LINE_MARGIN)) {
        entries.forEachIndexed { i, entry ->
            FlowRow(
                Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        val x = (DOT_SIZE / 2).toPx()
                        val top = if (i == 0) center.y else 0f
                        val bottom = if (i == entries.lastIndex) center.y else size.height
                        drawLine(rail, Offset(x, top), Offset(x, bottom), strokeWidth = 2.dp.toPx())
                        drawDot(entry.color, card, Offset(x, center.y))
                    }
                    .padding(start = DOT_SIZE + LINE_MARGIN, top = VERTICAL_ROW_PADDING, bottom = VERTICAL_ROW_PADDING),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                LineTime(entry)
                LineName(entry)
            }
        }
    }
}

private val VERTICAL_ROW_PADDING = 4.dp

@Composable
private fun LineTime(entry: LineEntry) = Text(entry.time, style = lineTimeStyle, color = entry.color, maxLines = 1)

@Composable
private fun LineName(entry: LineEntry) =
    Text(entry.name, style = lineNameStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
