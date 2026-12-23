package com.calendaralarm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.WbCloudy
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.calendaralarm.CalendarAlarmApp
import com.calendaralarm.R
import com.calendaralarm.shared.logic.AlarmExpander
import com.calendaralarm.data.AlarmRepository
import com.calendaralarm.data.sync.SyncWorker
import com.calendaralarm.shared.logic.WeekCalendar
import com.calendaralarm.shared.model.CalendarEvent
import com.calendaralarm.shared.model.EventAction
import com.calendaralarm.shared.model.DailyForecast
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.graphics.vector.ImageVector
import com.calendaralarm.shared.weather.WeatherApi
import com.calendaralarm.ui.theme.NightBanner
import com.calendaralarm.ui.theme.NightChip
import com.calendaralarm.ui.theme.NightDivider
import com.calendaralarm.ui.theme.NightIconButton
import com.calendaralarm.ui.theme.NightIconRings
import com.calendaralarm.ui.theme.NightListCard
import com.calendaralarm.ui.theme.NightModalSheet
import com.calendaralarm.ui.theme.NightPageTitle
import com.calendaralarm.ui.theme.NightShapes
import com.calendaralarm.ui.theme.NightSwitch
import com.calendaralarm.ui.theme.NightTokens
import com.calendaralarm.ui.theme.nightHeroRings
import kotlinx.coroutines.launch
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val tz = TimeZone.currentSystemDefault()

/** 予定画面のビュー種別 (元アプリ: 一覧/月/3日/日タイムライン)。 */
internal enum class ViewMode {
    LIST, MONTH, THREE_DAY, TIMELINE;

    fun icon(): ImageVector = when (this) {
        LIST -> Icons.Default.ViewAgenda
        MONTH -> Icons.Default.CalendarMonth
        THREE_DAY -> Icons.Default.ViewColumn
        TIMELINE -> Icons.Default.Schedule
    }

    fun label(): String = when (this) {
        LIST -> "一覧"
        MONTH -> "月"
        THREE_DAY -> "3日"
        // デザイン正本の推奨 (「タイムライン」は狭い幅で2行に折れる)
        TIMELINE -> "時間軸"
    }
}

/**
 * 予定アジェンダ。カレンダーのイベントを日付ごとに並べ、
 * 行ごとに鳴動ON/OFFと事前分数を直接いじれるのが本アプリの主操作。
 */
@Composable
fun AgendaScreen(
    repository: AlarmRepository,
    onOpenPermissions: () -> Unit = {},
    onOpenTroubleshooting: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val app = context.applicationContext as CalendarAlarmApp

    var items by remember { mutableStateOf<List<AlarmRepository.AgendaItem>?>(null) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<AlarmRepository.AgendaItem?>(null) }
    var viewMode by remember { mutableStateOf(ViewMode.LIST) }
    var searchQuery by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    var focusDate by remember {
        mutableStateOf(kotlin.time.Clock.System.now().toLocalDateTime(tz).date)
    }
    val pending by repository.pendingFlow().collectAsState(initial = emptyList())
    val settings by app.container.settings.flow.collectAsState(initial = null)

    // 月表示は今月を埋めるため42日分、それ以外は14日分を取る
    val fetchDays = if (viewMode == ViewMode.MONTH) 42 else 14
    LaunchedEffect(refreshKey, fetchDays) {
        items = repository.upcomingEvents(days = fetchDays)
    }

    val nextAlarm = pending.firstOrNull()
    // 鳴動の状態 (#51 PR2): 足りない許可と直近24時間の見逃しから1行にまとめる
    val resumeTick = rememberResumeTick()
    val missingPermissions = remember(resumeTick) { probePermissions(context).count { !it.value } }
    // 設定の「鳴動の状態」と同じ1行にするため、アラーム音量0も同じく拾う
    val alarmMuted = remember(resumeTick) { !alarmVolumeOk(context) }
    val recentMissedFlow = remember(resumeTick) { repository.recentMissedFlow() }
    val recentMissed by recentMissedFlow.collectAsState(initial = 0)
    val ringStatus = com.calendaralarm.shared.logic.RingStatus.summarize(
        missingPermissions = missingPermissions,
        recentMissed = recentMissed,
        hasNextAlarm = nextAlarm != null,
        alarmMuted = alarmMuted,
        allMuted = settings?.muteAll == true,
    )

    Column(Modifier.fillMaxSize()) {
        NightPageTitle(SimpleDateFormat("M月d日 (E)", Locale.JAPAN).format(Date()))
        // 板の .body: 上 6・左右 16・間 12
        Column(
            Modifier.weight(1f).padding(start = 16.dp, end = 16.dp, top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 次のアラーム欄は小さくし、その下に鳴動の状態を1行出す (#51 PR2)
            // 「メイン画面に次の予定を出す」OFF でも鳴動の状態の1行は残す (#151)
            NextAlarmBanner(
                nextAlarm?.title, nextAlarm?.triggerAtMillis, ringStatusLine(ringStatus),
                showEvent = settings?.showNextEvent != false,
            )
            if (ringStatus.showPermissionBanner) {
                NightBanner(
                    "許可が${ringStatus.missingPermissions}つ足りません。鳴らない・止められないことがあります",
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.fillMaxWidth(),
                    action = "直す",
                    onAction = onOpenPermissions,
                )
            }
            // 全ミュート中は解除できる帯を出す。解除後の再同期は設定の見張りが行う (#255)。読み込み前 (null) は出さない
            if (settings?.muteAll == true) {
                // 予定の行は読んだ時点の muteAll を持つので、解除の後に読み直さないと行のスイッチが効かないまま残る
                MuteAllBanner(
                    onUnmute = {
                        scope.launch {
                            app.container.settings.setMuteAll(false)
                            refreshKey++
                        }
                    },
                )
            }
            if (ringStatus.showMissedBanner) {
                NightBanner(
                    "直近24時間に鳴らせなかったアラームが${ringStatus.recentMissed}件あります",
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.fillMaxWidth(),
                    action = "原因を見る",
                    onAction = onOpenTroubleshooting,
                )
            }

            // ビュー切替 (Night UI 4-way segment) + 検索 + 同期
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val modes = listOf(
                    ViewMode.LIST, ViewMode.THREE_DAY, ViewMode.MONTH, ViewMode.TIMELINE,
                )
                NightSegment(
                    labels = modes.map { it.label() },
                    selected = modes.indexOf(viewMode),
                    onSelect = { i ->
                        viewMode = modes[i]
                        if (modes[i] != ViewMode.LIST) {
                            focusDate = kotlin.time.Clock.System.now()
                                .toLocalDateTime(tz).date
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
                NightIconButton(
                    Icons.Default.Search,
                    contentDescription = "予定を検索",
                    onClick = {
                        searchOpen = !searchOpen
                        if (!searchOpen) searchQuery = ""
                    },
                    tint = if (searchOpen) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                NightIconButton(
                    Icons.Default.Refresh,
                    contentDescription = "同期",
                    onClick = {
                        SyncWorker.enqueueNow(context)
                        refreshKey++
                    },
                )
            }
            if (searchOpen) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("タイトルで絞り込み") },
                    singleLine = true,
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "クリア")
                            }
                        }
                    },
                )
            }

            // ヘッダー天気 (元アプリ: 現在気温+時間別予報)。地点設定がある時だけ出す。
            val weatherLoc = settings?.weatherLocation.orEmpty()
            var nowForecast by remember { mutableStateOf<com.calendaralarm.shared.model.NowForecast?>(null) }
            LaunchedEffect(weatherLoc, settings?.weatherHeaderEnabled, refreshKey) {
                nowForecast = if (settings?.weatherHeaderEnabled == true && weatherLoc.isNotBlank()) {
                    runCatching { app.container.weather.nowForLocation(weatherLoc, hours = 9) }.getOrNull()
                } else {
                    null
                }
            }
            nowForecast?.let { nf -> WeatherHeaderRow(nf) }

            val list = items
            val filtered = list?.let { l ->
                if (searchQuery.isBlank()) l else l.filter {
                    it.event.title.contains(searchQuery, ignoreCase = true)
                }
            }
            when {
                filtered == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                filtered.isEmpty() -> AgendaEmptyState(searching = searchQuery.isNotBlank())
                else -> when (viewMode) {
                    ViewMode.LIST -> AgendaList(
                        items = filtered,
                        onSelect = { selected = it },
                        // 行の右端のスイッチ: その予定だけ鳴らす／鳴らさないを決める (#51 PR2)
                        onToggle = { item, on ->
                            scope.launch {
                                repository.setEventSwitch(item, on)
                                refreshKey++
                            }
                        },
                        showWeekNumbers = settings?.showWeekNumbers == true,
                    )
                    ViewMode.MONTH -> MonthView(
                        month = focusDate,
                        items = filtered,
                        focusDate = focusDate,
                        onSelectDay = { focusDate = it },
                        onSelectEvent = { selected = it },
                        firstWeekday = settings?.firstWeekday ?: WeekCalendar.DEFAULT_FIRST_WEEKDAY,
                    )
                    ViewMode.THREE_DAY -> ThreeDayView(
                        startDate = focusDate,
                        items = filtered,
                        onSelectDay = { focusDate = it },
                        onSelectEvent = { selected = it },
                    )
                    ViewMode.TIMELINE -> DayTimelineView(
                        date = focusDate,
                        items = filtered,
                        onSelectEvent = { selected = it },
                    )
                }
            }
        }
    }

    selected?.let { item ->
        NightModalSheet(onDismissRequest = { selected = null }) {
            EventDetailSheet(
                item = item,
                weatherEnabled = settings?.weatherEnabled ?: true,
                onOverride = { action, minutes, extraOffsets ->
                    scope.launch {
                        repository.setEventOverride(item.event.instanceKey, action, minutes, extraOffsets)
                        selected = null
                        refreshKey++
                    }
                },
                onClearOverride = {
                    scope.launch {
                        repository.removeEventOverride(item.event.instanceKey)
                        selected = null
                        refreshKey++
                    }
                },
                weatherLoader = { loc ->
                    runCatching { app.container.weather.forecastForLocation(loc) }.getOrNull()
                },
            )
        }
    }
}

@Composable
internal fun NextAlarmBanner(title: String?, triggerAtMillis: Long?, statusLine: String, showEvent: Boolean = true) {
    val accent = MaterialTheme.colorScheme.primary
    Column(
        Modifier.fillMaxWidth()
            .clip(NightShapes.hero)
            .background(accent.copy(alpha = 0.15f))
            .nightHeroRings(NightTokens.accentRing)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // 「次の予定を出す」OFF の時は予定の欄だけ隠し、鳴動の状態の1行は残す (#151)
        if (showEvent) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "次のアラーム",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.sp,
                        color = accent,
                    )
                    Text(
                        title ?: "なし",
                        fontSize = 15.sp,
                        color = if (title == null) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        maxLines = 1,
                    )
                }
                if (triggerAtMillis != null) {
                    Text(
                        SimpleDateFormat("H:mm", Locale.JAPAN).format(Date(triggerAtMillis)),
                        fontSize = 36.sp,
                        fontFamily = com.calendaralarm.ui.theme.OutfitFontFamily,
                        fontWeight = FontWeight.Light,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
        // 鳴動の状態 (1行)
        Text(
            statusLine,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            modifier = Modifier.semantics { contentDescription = "鳴動の状態: $statusLine" },
        )
    }
}

@Composable
internal fun AgendaList(
    items: List<AlarmRepository.AgendaItem>,
    onSelect: (AlarmRepository.AgendaItem) -> Unit,
    onToggle: ((AlarmRepository.AgendaItem, Boolean) -> Unit)? = null,
    showWeekNumbers: Boolean = false,
) {
    val grouped = items.groupBy { eventDate(it.event) }
    LazyColumn {
        grouped.forEach { (date, dayItems) ->
            item(key = "d$date") {
                Column(Modifier.padding(bottom = 12.dp)) {
                    DayHeader(date, showWeekNumbers)
                    NightListCard {
                        dayItems.forEachIndexed { i, item ->
                            if (i > 0) NightDivider()
                            EventRow(
                                item,
                                onClick = { onSelect(item) },
                                onToggle = onToggle?.let { t -> { on: Boolean -> t(item, on) } },
                            )
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
    }
}

/** 予定がない時の画面。検索中は題だけ出す (板の .empty: 題 16/500、説明 13・行の高さ 20) */
@Composable
internal fun AgendaEmptyState(searching: Boolean) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            NightIconRings(
                Icons.Default.DateRange,
                ringColor = MaterialTheme.colorScheme.outline,
                iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                if (searching) "該当する予定はありません" else "この先2週間の予定はありません",
                style = MaterialTheme.typography.titleSmall.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (!searching) {
                // 予定が無い時の画面 (#51 PR2): 何をすれば鳴るようになるかを1行で
                Text(
                    "カレンダーに予定を入れると、ここに並んで前もって鳴ります",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 20.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun DayHeader(date: LocalDate, showWeekNumber: Boolean = false) {
    val today = kotlin.time.Clock.System.now().toLocalDateTime(tz).date
    // 言葉と、今日かどうか。色を言葉の文字で分けない
    val rel: Pair<String, Boolean>? = when (date) {
        today -> "今日" to true
        today + kotlinx.datetime.DatePeriod(days = 1) -> "明日" to false
        else -> null
    }
    Row(
        Modifier.padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "${date.monthNumber}/${date.dayOfMonth}(${date.dayOfWeek.jaShort()})",
            fontFamily = com.calendaralarm.ui.theme.OutfitFontFamily,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        rel?.let { (label, isToday) ->
            Spacer(Modifier.width(8.dp))
            // 板の .dh: 札の背景は無く、文字の色だけで今日 (テーマ色) と明日 (控えめ) を分ける
            Text(
                label,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                color = if (isToday) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (showWeekNumber) {
            Spacer(Modifier.weight(1f))
            Text(
                "第${WeekCalendar.isoWeekNumber(date)}週",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun EventRow(
    item: AlarmRepository.AgendaItem,
    onClick: () -> Unit,
    /** 渡された時は右端を鳴らす／鳴らさないのスイッチにする (予定一覧)。他の表示はアイコンのまま */
    onToggle: ((Boolean) -> Unit)? = null,
) {
    val ev = item.event
    // 長さゼロ・23時間超のイベントも実質「終日」扱いにして 0:00/~0:00 表記を消す
    val effectiveAllDay = ev.allDay ||
        ev.endMillis - ev.startMillis >= 23L * 3_600_000L ||
        ev.endMillis <= ev.startMillis
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 62.dp)
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // WHY: 幅は板の 50 を時刻の文字 (20sp) と同じ倍率で広げる。Android 14 以上は大きい sp ほど倍率が小さく、
        // 50.sp のままだと文字の伸びに足りずに切れる
        Column(Modifier.width(with(LocalDensity.current) { 20.sp.toDp() } * 2.5f)) {
            Text(
                if (effectiveAllDay) "終日" else timeLabel(ev.startMillis, false),
                fontSize = 20.sp,
                fontFamily = com.calendaralarm.ui.theme.OutfitFontFamily,
                fontWeight = FontWeight.Medium,
                // WHY: 既定の字間 0.5 が残ると「18:00」が 50 に収まらず折れる
                letterSpacing = 0.sp,
                maxLines = 1,
                softWrap = false,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (!effectiveAllDay) {
                Text(
                    "~" + timeLabel(ev.endMillis, false),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // カレンダー色ドット
        Box(
            Modifier.size(8.dp)
                .background(Color(item.calendarColor), CircleShape),
        )
        Column(Modifier.weight(1f)) {
            Text(
                ev.title.ifBlank { "(タイトルなし)" },
                style = MaterialTheme.typography.bodyLarge,
                color = if (item.muted) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
            )
            val reasonLine = item.silenceReason?.let { silenceReasonLine(it) }
            if (reasonLine != null) {
                Text(
                    reasonLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("event_reason_${ev.instanceKey}"),
                )
            } else {
                // 「○分前」の札は予定名の下の段 (カレンダー名の前) に置く (#227)。
                // 右端に並べると予定名が途中で切れるため
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // 「カレンダーの通知どおり」でアプリの何分前を使わない予定には札を出さない (#482)
                    val appOffsetUsed = item.ringTimes.isEmpty() ||
                        item.ringTimes.any { it.source == AlarmExpander.RingSource.APP_OFFSET }
                    if (!item.muted && item.minutesBefore > 0 && appOffsetUsed) {
                        Box(
                            Modifier.background(
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                                androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
                            ).padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text(
                                "${item.minutesBefore}分前" +
                                    if (item.effectiveExtraOffsets.isNotEmpty()) " +${item.effectiveExtraOffsets.size}" else "",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        listOfNotNull(
                            item.calendarName,
                            ev.location.takeIf { it.isNotBlank() },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            // この予定が何時に鳴るかと、どこから来た時刻か (#482)
            if (!item.muted) RingTimesLine(item)
        }
        // 鳴動状態アイコン (アラーム/通知のみ/鳴らさないの3状態)
        val (icon, iconTint) = when {
            item.startAction == EventAction.MUTE && item.reminderAction == EventAction.MUTE ->
                Icons.Default.NotificationsOff to
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
            item.startAction == EventAction.ALARM ->
                Icons.Default.Notifications to MaterialTheme.colorScheme.primary
            else ->
                Icons.Default.Notifications to MaterialTheme.colorScheme.tertiary
        }
        if (onToggle == null) {
            Icon(
                icon,
                contentDescription = stringResource(
                    when {
                        item.muted -> R.string.action_mute
                        item.startAction == EventAction.ALARM -> R.string.action_alarm
                        else -> R.string.action_notify
                    },
                ),
                tint = iconTint,
            )
        }
        if (onToggle != null) {
            // カレンダーごと・アカウントごと・終日の予定を鳴らさない設定・すべてミュート中の鳴らない行は、スイッチを入れても鳴らないので押せなくする
            // (すべてミュート中でも通知で鳴る行は切れる)
            NightSwitch(
                checked = !item.muted,
                onCheckedChange = onToggle,
                enabled = !item.switchLocked,
                modifier = Modifier.semantics {
                    contentDescription = when {
                        item.calendarOff -> "カレンダーが鳴らさない設定です。設定のカレンダー欄で変えられます"
                        item.accountOff -> "このアカウントは鳴らさない設定です。設定のカレンダー欄のアカウントで変えられます"
                        item.allDayOff -> "このカレンダーは終日の予定を鳴らさない設定です。設定のカレンダー欄で変えられます"
                        item.muteAll && item.muted -> "アラームをすべてミュート中です。設定で解除できます"
                        else -> "${ev.title.ifBlank { "予定" }}で鳴らす"
                    }
                },
            )
        }
    }
}

@Composable
internal fun EventDetailSheet(
    item: AlarmRepository.AgendaItem,
    weatherEnabled: Boolean,
    onOverride: (action: EventAction, minutesBefore: Int?, extraOffsets: List<Int>?) -> Unit,
    onClearOverride: () -> Unit,
    weatherLoader: suspend (String) -> List<DailyForecast>?,
) {
    val ev = item.event
    // 3状態。開始とリマインダーが混在する場合は開始側を初期値に
    var action by remember { mutableStateOf(item.startAction) }
    var minutes by remember { mutableIntStateOf(item.minutesBefore) }
    // 追加リマインダーのチップは実際に効く分 (共通リマインダー込み, #143) を選択済みで出す。
    // チップを触った時だけ予定ごとの指定として書き、時刻や動作だけ変えた時は null (今の指定のまま) を渡す。
    // 触っていないのに一覧を書くと、共通リマインダーが焼き付く/消えるため
    var extras by remember { mutableStateOf(item.effectiveExtraOffsets) }
    var extrasEdited by remember { mutableStateOf(false) }
    fun extrasArg(): List<Int>? = if (extrasEdited) extras else null
    var forecast by remember { mutableStateOf<List<DailyForecast>?>(null) }
    // 「HH:mm の予報」に出す取得時刻。日ごとの予報なので、予定の時刻ではなくいつ取った予報かを出す
    var forecastAtMillis by remember { mutableStateOf(0L) }

    LaunchedEffect(ev.location, weatherEnabled) {
        if (weatherEnabled && ev.location.isNotBlank()) {
            forecast = weatherLoader(ev.location)
            forecastAtMillis = System.currentTimeMillis()
        }
    }

    Column(
        Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, bottom = 26.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column {
            // 予定詳細はタイトルを主役にする (#51 PR3: 28〜34 の太字)
            Text(
                ev.title.ifBlank { "(タイトルなし)" },
                fontSize = 30.sp,
                lineHeight = 36.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 3,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            Text(
                "${eventDate(ev).let { "${it.monthNumber}/${it.dayOfMonth}(${it.dayOfWeek.jaShort()})" }}  ${timeLabel(ev.startMillis, ev.allDay)}" +
                    (if (ev.allDay) "" else "〜${timeLabel(ev.endMillis, false)}") +
                    "  ${item.calendarName}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // 今の設定でこの予定が何時に鳴るか (#482)。詳細では全部見えるよう折り返す
        if (!item.muted) RingTimesLine(item, maxLines = 4)
        if (ev.location.isNotBlank()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Default.LocationOn,
                    contentDescription = "場所",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    ev.location,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (ev.description.isNotBlank()) {
            Text(
                ev.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // 予定の日の天気を小さいカードで出す (#51 PR3: 84 の大きい気温はやめる)
        forecast?.let { fc ->
            val day = eventDate(ev)
            fc.firstOrNull { it.date == day }?.let { f ->
                EventWeatherCard(f, ev.location, forecastAtMillis)
            }
        }

        // アクション3択: アラーム鳴動 / 通知のみ / 鳴らさない
        val actions = listOf(
            EventAction.ALARM to "アラーム",
            EventAction.NOTIFY to "通知のみ",
            EventAction.MUTE to "鳴らさない",
        )
        NightSegment(
            labels = actions.map { it.second },
            selected = actions.indexOfFirst { it.first == action },
            onSelect = { i ->
                val a = actions[i].first
                action = a
                onOverride(a, if (a == EventAction.MUTE) null else minutes,
                    if (a == EventAction.MUTE) null else extrasArg())
            },
        )
        if (action != EventAction.MUTE) {
            val options = listOf(0 to "開始時", 5 to "5分前", 10 to "10分前", 15 to "15分前", 30 to "30分前", 60 to "1時間前")
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                options.chunked(3).forEach { row ->
                    NightSegment(
                        labels = row.map { it.second },
                        selected = row.indexOfFirst { it.first == minutes },
                        onSelect = { i ->
                            minutes = row[i].first
                            onOverride(action, minutes, extrasArg())
                        },
                    )
                }
            }
            // 追加リマインダー: 「+」付きチップ = その時刻にも鳴らす
            // 共通リマインダーなどで受け継いだ、決まった候補に無い時刻 (20分前・1日前 など) もチップに出す。
            // 出さないと、その予定だけ外すことができない (#143)
            val extraChoices = (options.map { it.first } + extras).distinct().sorted()
                .filter { it != minutes }
                .map { v -> v to (options.firstOrNull { it.first == v }?.second ?: reminderOffsetLabel(v)) }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                extraChoices.forEach { (v, label) ->
                    NightChip(
                        "+$label",
                        selected = v in extras,
                        onClick = {
                            extras = if (v in extras) extras - v else (extras + v).sorted()
                            extrasEdited = true
                            onOverride(action, minutes, extras)
                        },
                    )
                }
            }
        }
        if (item.hasOverride) {
            TextButton(
                onClick = onClearOverride,
                modifier = Modifier.heightIn(min = 44.dp),
                contentPadding = PaddingValues(horizontal = 6.dp),
            ) {
                Text("既定に戻す")
            }
        }
    }
}

// ---- 表示ヘルパ ----

private fun timeLabel(millis: Long, allDay: Boolean): String =
    if (allDay) "終日" else SimpleDateFormat("H:mm", Locale.getDefault()).format(Date(millis))

/** イベントの属する日付。終日イベントは UTC 0時基準なので UTC 解釈、それ以外はローカル。 */
internal fun eventDate(ev: CalendarEvent): LocalDate {
    val inst = Instant.fromEpochMilliseconds(ev.startMillis)
    return if (ev.allDay) inst.toLocalDateTime(TimeZone.UTC).date else inst.toLocalDateTime(tz).date
}

/** 予定詳細の小さい天気カード: アイコン40 + 気温34 + 天気・降水 + 「地点・HH:mm の予報」 */
@Composable
internal fun EventWeatherCard(f: DailyForecast, location: String, forecastAtMillis: Long) {
    Row(
        Modifier.fillMaxWidth()
            .testTag("event-weather-card")
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(weatherEmoji(f.weatherCode), fontSize = 40.sp)
        Text(
            "${f.tempMax.toInt()}°",
            fontFamily = com.calendaralarm.ui.theme.OutfitFontFamily,
            fontWeight = FontWeight.Light,
            fontSize = 34.sp,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Column(Modifier.weight(1f)) {
            Text(
                weatherText(f),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, letterSpacing = 0.sp),
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                "$location・${SimpleDateFormat("HH:mm", Locale.JAPAN).format(Date(forecastAtMillis))} の予報",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        }
    }
}

private fun weatherText(f: DailyForecast): String =
    "${WeatherApi.describe(f.weatherCode)} ${f.tempMax.toInt()}°/${f.tempMin.toInt()}°" +
        (f.precipitationProbability?.let { " 降水$it%" } ?: "")

internal fun kotlinx.datetime.DayOfWeek.jaShort(): String = when (this) {
    kotlinx.datetime.DayOfWeek.SUNDAY -> "日"
    kotlinx.datetime.DayOfWeek.MONDAY -> "月"
    kotlinx.datetime.DayOfWeek.TUESDAY -> "火"
    kotlinx.datetime.DayOfWeek.WEDNESDAY -> "水"
    kotlinx.datetime.DayOfWeek.THURSDAY -> "木"
    kotlinx.datetime.DayOfWeek.FRIDAY -> "金"
    kotlinx.datetime.DayOfWeek.SATURDAY -> "土"
}

/** WMO コード → 絵文字。アイコン依存を増やさず視認性優先。 */
private fun weatherEmoji(code: Int): String = when (code) {
    0 -> "☀️"
    1 -> "🌤️"
    2 -> "⛅"
    3 -> "☁️"
    45, 48 -> "🌫️"
    51, 53, 55, 56, 57 -> "🌦️"
    61, 63, 65, 66, 67, 80, 81, 82 -> "🌧️"
    71, 73, 75, 77, 85, 86 -> "❄️"
    95, 96, 99 -> "⛈️"
    else -> "—"
}

/** 現在気温 + 時間別予報チップの1行 (元アプリのヘッダー予報に相当)。 */
@Composable
private fun WeatherHeaderRow(f: com.calendaralarm.shared.model.NowForecast) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "${weatherEmoji(f.current.weatherCode)} ${f.current.temperature.toInt()}°",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.width(12.dp))
        Text(
            WeatherApi.describe(f.current.weatherCode),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(16.dp))
        val fmt = remember { SimpleDateFormat("H時", Locale.getDefault()) }
        f.hourly.take(9).forEach { h ->
            Text(
                "${fmt.format(Date(h.epochMillis))} ${weatherEmoji(h.weatherCode)} ${h.temperature.toInt()}°",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 12.dp),
            )
        }
    }
}

/**
 * 予定が鳴る時刻と出どころの一行 (#482)。例「鳴る: 9:55（カレンダーの通知）・10:00（開始時（通知なし））」。
 * 時刻は予約の展開と同じ規則で並べた [AlarmRepository.AgendaItem.ringTimes]。無ければ出さない
 */
@Composable
internal fun RingTimesLine(item: AlarmRepository.AgendaItem, maxLines: Int = 1) {
    if (item.ringTimes.isEmpty()) return
    val sources = mapOf(
        AlarmExpander.RingSource.APP_OFFSET to stringResource(R.string.agenda_ring_source_app),
        AlarmExpander.RingSource.EXTRA_REMINDER to stringResource(R.string.agenda_ring_source_extra),
        AlarmExpander.RingSource.CALENDAR_REMINDER to stringResource(R.string.agenda_ring_source_calendar),
        AlarmExpander.RingSource.START_WITHOUT_CALENDAR_REMINDER to stringResource(R.string.agenda_ring_source_start),
    )
    val itemFormat = stringResource(R.string.agenda_ring_time_item)
    val sep = stringResource(R.string.agenda_ring_time_sep)
    val text = item.ringTimes.joinToString(sep) { r ->
        String.format(itemFormat, timeLabel(r.triggerAtMillis, false), sources[r.source].orEmpty())
    }
    Text(
        stringResource(R.string.agenda_ring_times, text),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
        maxLines = maxLines,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        modifier = Modifier.testTag("agenda_ring_times"),
    )
}
