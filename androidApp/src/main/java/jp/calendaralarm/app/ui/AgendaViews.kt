package jp.calendaralarm.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import jp.calendaralarm.app.R
import jp.calendaralarm.app.data.AlarmRepository
import jp.calendaralarm.app.shared.logic.WeekCalendar
import jp.calendaralarm.app.ui.theme.NightDivider
import jp.calendaralarm.app.ui.theme.NightListCard
import jp.calendaralarm.app.ui.theme.StatusColors
import kotlin.time.Clock
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime

// WHY: 時刻の文字は今の時間帯で書く。起動した時の値を持ち続けると、旅先で時間帯が変わった時に予定を置く高さや日付がずれる
private val viewTz get() = TimeZone.currentSystemDefault()

/** 時間軸の予定の題と時刻の行の高さ。板の 1.35 倍 (17.5) は書体の高さより低く、短い予定で時刻が切れるので 20 にする */
private val blockTitleLine = 20.sp
private val blockRangeLine = 14.sp

/** 時間軸の目盛りの文字の大きさ。幅 36 はこの大きさの時の値 */
private val axisTextSize = 11.sp

internal fun eventDateOf(item: AlarmRepository.AgendaItem): LocalDate =
    eventDate(item.event)

/** 月表示の曜日の見出しの色。日曜は今の時刻の線と同じ赤、土曜は青、他は [other]。日付の数字には使わない (板は数字を色分けしない) */
@Composable
internal fun weekdayTint(day: DayOfWeek, other: Color): Color = when (day) {
    DayOfWeek.SUNDAY -> StatusColors.nowLine
    DayOfWeek.SATURDAY -> StatusColors.saturday
    else -> other
}

/** 月表示: 7列グリッド + 日のイベントドット。日タップで focusDate が変わる。列は設定の週の開始曜日から並ぶ。 */
@Composable
fun MonthView(
    month: LocalDate,
    items: List<AlarmRepository.AgendaItem>,
    focusDate: LocalDate?,
    onSelectDay: (LocalDate) -> Unit,
    onSelectEvent: (AlarmRepository.AgendaItem) -> Unit,
    firstWeekday: Int = WeekCalendar.DEFAULT_FIRST_WEEKDAY,
) {
    val today = Clock.System.now().toLocalDateTime(viewTz).date
    val first = LocalDate(month.year, month.month, 1)
    val gridStart = WeekCalendar.monthGridStart(first, firstWeekday)
    val byDay = items.groupBy { eventDateOf(it) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        // 曜日ヘッダ (日曜=nowLine の赤, 土曜=板の --gg の青。日付の数字は色分けしない)
        BoxWithConstraints {
            // WHY: 文字を大きくした英語の「Wed」は7等分の列に入らないので、列の幅の 0.45 倍で頭打ちにする
            val daySize = with(LocalDensity.current) { minOf(12.sp.toDp(), maxWidth / 7 * 0.45f).toSp() }
            Row(Modifier.heightIn(min = 22.dp)) {
                WeekCalendar.weekdayOrder(firstWeekday).forEach { day ->
                    Text(
                        weekdayShort(day),
                        Modifier.weight(1f),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelSmall
                            .copy(fontSize = daySize, fontWeight = FontWeight.Medium, letterSpacing = 0.sp),
                        color = weekdayTint(day, MaterialTheme.colorScheme.onSurfaceVariant),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
        repeat(6) { w ->
            val weekStart = gridStart + DatePeriod(days = w * 7)
            val monthEnd = LocalDate(first.year, first.month.number, 1)
                .plus(DatePeriod(months = 1)).minus(DatePeriod(days = 1))
            if (weekStart > monthEnd) return@repeat
            Row {
                repeat(7) { d ->
                    val date = weekStart + DatePeriod(days = d)
                    val inMonth = date.month == month.month
                    val dayItems = byDay[date].orEmpty()
                    Column(
                        Modifier.weight(1f).height(40.dp)
                            .clickable { onSelectDay(date) },
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        // 日付の丸。テーマ色は「鳴る/オン」だけに使うので中立色にする (#51 PR3)
                        // 今日 = 文字色で塗った丸、選択日 = surfaceVariant の塗りに outline の枠
                        val selected = date == focusDate && date != today
                        Box(
                            Modifier.size(30.dp)
                                .background(
                                    when {
                                        date == today -> MaterialTheme.colorScheme.onSurface
                                        selected -> MaterialTheme.colorScheme.surfaceVariant
                                        else -> Color.Transparent
                                    },
                                    CircleShape,
                                )
                                .border(
                                    width = if (selected) 1.5.dp else 0.dp,
                                    color = if (selected) MaterialTheme.colorScheme.outline else Color.Transparent,
                                    shape = CircleShape,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "${date.day}",
                                fontSize = 16.sp,
                                fontFamily = jp.calendaralarm.app.ui.theme.OutfitFontFamily,
                                fontWeight = if (date == today || date == focusDate) {
                                    FontWeight.Medium
                                } else FontWeight.Normal,
                                color = when {
                                    date == today -> MaterialTheme.colorScheme.surface
                                    !inMonth -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                                    else -> MaterialTheme.colorScheme.onSurface
                                },
                            )
                        }
                        // イベントドット (最大2本、5px)
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            dayItems.take(2).forEach {
                                Box(
                                    Modifier.size(5.dp).background(
                                        Color(it.calendarColor),
                                        CircleShape,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
        // 選択日のイベント一覧
        focusDate?.let { day ->
            val dayItems = byDay[day].orEmpty()
            Spacer(Modifier.height(12.dp))
            Text(
                DateTimeText.format(LocalContext.current, DatePattern.SHORT_DATE_WEEKDAY, day),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 8.dp),
            )
            if (dayItems.isEmpty()) {
                Text(
                    stringResource(R.string.agenda_no_events),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
            } else {
                NightListCard {
                    dayItems.forEachIndexed { i, item ->
                        if (i > 0) NightDivider()
                        EventRow(item, onClick = { onSelectEvent(item) })
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** 3日表示: 連続3日のタイムライン列。各列に時刻順のイベント行。 */
@Composable
fun ThreeDayView(
    startDate: LocalDate,
    items: List<AlarmRepository.AgendaItem>,
    onSelectDay: (LocalDate) -> Unit,
    onSelectEvent: (AlarmRepository.AgendaItem) -> Unit,
) {
    val today = Clock.System.now().toLocalDateTime(viewTz).date
    val byDay = items.groupBy { eventDateOf(it) }
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(3) { i ->
            val date = startDate + DatePeriod(days = i)
            val dayItems = byDay[date].orEmpty()
            Column(
                Modifier.weight(1f).fillMaxSize()
                    .clickable { onSelectDay(date) }
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // 日ヘッダカード: 今日は板の --bd (outline)。テーマ色は「鳴る/オン」専用なので使わない (#51 PR3)
                Text(
                    DateTimeText.format(LocalContext.current, DatePattern.DAY_WEEKDAY, date),
                    Modifier.fillMaxWidth()
                        .background(
                            if (date == today) MaterialTheme.colorScheme.outline else Color.Transparent,
                            RoundedCornerShape(12.dp),
                        ).padding(vertical = 5.dp),
                    textAlign = TextAlign.Center,
                    fontSize = 20.sp,
                    fontFamily = jp.calendaralarm.app.ui.theme.OutfitFontFamily,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                dayItems.forEach { item ->
                    val allDay = item.event.allDay ||
                        item.event.endMillis - item.event.startMillis >= 23L * 3_600_000L
                    Column(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(item.calendarColor).copy(alpha = 0.16f))
                            .clickable { onSelectEvent(item) }
                            .padding(horizontal = 9.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            if (allDay) stringResource(R.string.agenda_all_day) else DateTimeText.format(LocalContext.current, DatePattern.TIME, item.event.startMillis),
                            fontFamily = jp.calendaralarm.app.ui.theme.OutfitFontFamily,
                            fontSize = 11.sp,
                            lineHeight = 15.4.sp,
                            fontWeight = FontWeight.Normal,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            item.event.title.ifBlank { stringResource(R.string.agenda_untitled) },
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.2.sp, fontWeight = FontWeight.Medium),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (dayItems.isEmpty()) {
                    Text(
                        "—",
                        Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                    )
                }
            }
        }
    }
}

/** 日タイムライン: 0-24時の時間軸にイベントブロックを絶対配置。 */
@Composable
fun DayTimelineView(
    date: LocalDate,
    items: List<AlarmRepository.AgendaItem>,
    onSelectEvent: (AlarmRepository.AgendaItem) -> Unit,
) {
    val density = LocalDensity.current
    // WHY: 目盛りの幅・線・予定の左・1時間の高さを同じ倍率で広げ、大きい文字の設定でも目盛りと予定の文字が切れないようにする
    val axisScale = with(density) { axisTextSize.toDp() } / 11.dp
    val hourHeight = 48.dp * axisScale.coerceAtLeast(1f)
    val dayItems = items.filter { eventDateOf(it) == date }
    val allDayItems = dayItems.filter {
        it.event.allDay || it.event.endMillis - it.event.startMillis >= 23L * 3_600_000L
    }
    val timed = dayItems - allDayItems.toSet()
    // 1分ごとに今の時刻を取り直す。開いたまま日付が変わったら前日の画面から線を消すため、今日かどうかもここから出す
    val nowMillis by rememberMinuteNow()
    val isToday = date == kotlin.time.Instant.fromEpochMilliseconds(nowMillis).toLocalDateTime(viewTz).date
    val nowMinute = minuteOfDay(nowMillis)
    val scroll = rememberScrollState()
    // 今日を開いた時は今の時刻が上から少し下に来るところまで送る (#51 PR3)
    LaunchedEffect(date) {
        if (isToday) {
            val y = with(density) { (hourHeight * (nowMinute / 60f) - hourHeight * 2).toPx() }
            scroll.scrollTo(y.toInt().coerceAtLeast(0))
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(top = 10.dp)) {
        if (allDayItems.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                allDayItems.forEach { item ->
                    Text(
                        item.event.title.ifBlank { stringResource(R.string.agenda_untitled) },
                        Modifier.background(
                            Color(item.calendarColor).copy(alpha = 0.2f),
                            RoundedCornerShape(8.dp),
                        ).clickable { onSelectEvent(item) }.padding(6.dp),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        val context = LocalContext.current
        val hourLabels = List(24) { DateTimeText.clock(context, it, 0, DatePattern.TIME_PADDED) }
        // WHY: 12時間表記の「12:00 PM」は 36 に入らないので、一番長い目盛りまで広げる
        val axisWidth = (36.dp * axisScale).let { base ->
            if (DateTimeText.is24Hour(context)) {
                base
            } else {
                maxOf(base, widestText(hourLabels, TextStyle(fontSize = axisTextSize, fontFamily = jp.calendaralarm.app.ui.theme.OutfitFontFamily)))
            }
        }
        val covered = if (isToday) coveredHour(nowMinute) else null
        Box(Modifier.fillMaxWidth().height(hourHeight * 24)) {
            // 時間目盛り
            repeat(24) { h ->
                Row(
                    Modifier.fillMaxWidth().offset(y = hourHeight * h),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        hourLabels[h],
                        Modifier.width(axisWidth).offset(y = (-7).dp * axisScale),
                        fontSize = axisTextSize,
                        // WHY: 行の高さの半分だけ上へずらし、文字の中央を線にそろえる
                        lineHeight = 14.sp,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        softWrap = false,
                        fontFamily = jp.calendaralarm.app.ui.theme.OutfitFontFamily,
                        color = if (h == covered) Color.Transparent else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Box(
                        Modifier.weight(1f).height(1.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant),
                    )
                }
            }
            // イベントブロック (開始分→高さ)
            timed.forEach { item ->
                val s = item.event.startMillis
                val e = maxOf(item.event.endMillis, s + 15 * 60_000L) // 最短15分の高さ
                val startMin = minuteOfDay(s)
                val durMin = ((e - s) / 60_000L).coerceAtMost(24L * 60 - startMin)
                val top = hourHeight * (startMin / 60f)
                val h = hourHeight * (durMin / 60f)
                // WHY: 板の上下 5 のままだと1時間より短い予定は文字の高さが残らないので、残りを上下に分ける
                val textHeight = with(density) { blockTitleLine.toDp() + if (durMin >= 45) blockRangeLine.toDp() else 0.dp }
                val blockPadding = ((h - textHeight) / 2).coerceIn(0.dp, 5.dp)
                Column(
                    Modifier.padding(start = axisWidth + 10.dp, end = 2.dp).fillMaxWidth()
                        .offset(y = top).height(h)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(item.calendarColor).copy(alpha = 0.25f))
                        .clickable { onSelectEvent(item) }
                        .padding(horizontal = 10.dp, vertical = blockPadding),
                ) {
                    Text(
                        item.event.title.ifBlank { stringResource(R.string.agenda_untitled) },
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = blockTitleLine, fontWeight = FontWeight.Medium),
                        maxLines = if (durMin < 45) 1 else 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (durMin >= 45) {
                        Text(
                            stringResource(R.string.agenda_time_range, DateTimeText.format(context, DatePattern.TIME, s), DateTimeText.format(context, DatePattern.TIME, e)),
                            fontFamily = jp.calendaralarm.app.ui.theme.OutfitFontFamily,
                            fontSize = 11.sp,
                            lineHeight = blockRangeLine,
                            fontWeight = FontWeight.Normal,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            // 今の時刻の線 (#51 PR3)。予定のブロックより上に描く。今日を見ている時だけ出す。
            // テーマ色は「鳴る/オン」専用なので、色表の赤で引く
            if (isToday) {
                val lineColor = jp.calendaralarm.app.ui.theme.StatusColors.nowLine
                val label = stringResource(R.string.agenda_now_label, DateTimeText.clock(context, nowMinute / 60, nowMinute % 60, DatePattern.TIME_PADDED))
                // WHY: 行の高さ (16sp) の半分だけ上へずらし、行の中央の線を今の時刻に置く。大きい文字では行も伸びる
                val halfLine = 8.dp * (with(density) { 10.sp.toDp() } / 10.dp)
                Row(
                    Modifier.fillMaxWidth().offset(y = hourHeight * (nowMinute / 60f) - halfLine)
                        .semantics { contentDescription = label },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 時刻目盛りの文字に重なるので、面の色で下地を敷いて読めるようにする
                    Text(
                        label,
                        Modifier.widthIn(min = axisWidth).background(MaterialTheme.colorScheme.surface),
                        fontSize = 10.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = jp.calendaralarm.app.ui.theme.OutfitFontFamily,
                        color = lineColor,
                        maxLines = 1,
                    )
                    Box(Modifier.padding(start = 4.dp).size(8.dp).background(lineColor, CircleShape))
                    Box(Modifier.weight(1f).height(2.dp).background(lineColor))
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

// ---- 内部ヘルパ ----

/**
 * 「今」の文字の下地に一部だけ隠れる時刻の目盛り。WHY: 字が半分だけ見えると切れた字に見えるので、丸ごと隠す。
 * 下地は上へ8、目盛りの数字は下へ4ほどで、1時間は48なので、15分より近いと触れる。どれも文字と同じ倍率で広がる
 */
internal fun coveredHour(nowMinute: Int): Int? =
    kotlin.math.round(nowMinute / 60f).toInt().takeIf { kotlin.math.abs(nowMinute - it * 60) <= 15 }

private fun minuteOfDay(millis: Long): Int {
    val t = kotlin.time.Instant.fromEpochMilliseconds(millis).toLocalDateTime(viewTz)
    return t.hour * 60 + t.minute
}

/** [texts] を1行で書いた時の一番広い幅 */
@Composable
internal fun widestText(texts: List<String>, style: TextStyle): Dp {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val merged = LocalTextStyle.current.merge(style)
    return remember(texts, merged, density) {
        with(density) { texts.maxOf { measurer.measure(it, merged, softWrap = false, maxLines = 1).size.width }.toDp() }
    }
}
