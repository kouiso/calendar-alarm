package com.calendaralarm.ui

import android.content.Context
import android.util.Log
import androidx.annotation.StringRes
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.calendaralarm.CalendarAlarmApp
import com.calendaralarm.R
import com.calendaralarm.engine.alarmTitle
import com.calendaralarm.shared.logic.AlarmExpander
import com.calendaralarm.data.AlarmRepository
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
import androidx.compose.ui.text.TextStyle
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

// WHY: 時刻の文字は今の時間帯で書く。起動した時の値を持ち続けると、旅先で時間帯が変わった時に日付がずれる
private val tz get() = TimeZone.currentSystemDefault()

/** 予定画面のビュー種別 (元アプリ: 一覧/月/3日/日タイムライン)。 */
internal enum class ViewMode {
    LIST, MONTH, THREE_DAY, TIMELINE;

    fun icon(): ImageVector = when (this) {
        LIST -> Icons.Default.ViewAgenda
        MONTH -> Icons.Default.CalendarMonth
        THREE_DAY -> Icons.Default.ViewColumn
        TIMELINE -> Icons.Default.Schedule
    }

    @StringRes
    fun labelRes(): Int = when (this) {
        LIST -> R.string.agenda_view_list
        MONTH -> R.string.agenda_view_month
        THREE_DAY -> R.string.agenda_view_three_days
        // デザイン正本の推奨 (「タイムライン」は狭い幅で2行に折れる)
        TIMELINE -> R.string.agenda_view_timeline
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
    val resyncCount by repository.resyncCount.collectAsState()
    val manualSync by repository.manualSync.collectAsState()
    // 保存と再同期が終わるまで見せる、行のスイッチの押した後の値。キーは予定のキー (#222)
    val optimistic = remember { mutableStateMapOf<String, Boolean>() }
    // 保存が済んで、次に一覧を読み直したら [optimistic] から外してよいキー
    val settled = remember { mutableSetOf<String>() }
    val snackbar = LocalAppSnackbar.current
    LaunchedEffect(refreshKey, fetchDays, resyncCount) {
        // WHY: 読み直す前に外すと、古い一覧の値へ一度戻って見える
        val saved = settled.toSet()
        fun showSaved() {
            optimistic -= saved
            settled -= saved
        }
        val loaded = try {
            repository.upcomingEvents(days = fetchDays)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // WHY: 端末のカレンダーを読めない間も再同期のたびにここへ来る。投げると画面ごと落ちるので、前の一覧のまま次を待つ
            Log.w("AgendaScreen", "予定を読み直せない: ${e.javaClass.simpleName}")
            showSaved()
            return@LaunchedEffect
        }
        items = loaded
        showSaved()
        // WHY: 時刻が動くと予定のキーが変わる。古い予定の詳細で選んでも効かないので閉じる (#283)
        if (selected?.let { openedEventIsGone(it.event.instanceKey, loaded) } == true) selected = null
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
        NightPageTitle(DateTimeText.format(context, DatePattern.MONTH_DAY_WEEKDAY, System.currentTimeMillis()))
        // 板の .body: 上 6・左右 16・間 12
        Column(
            Modifier.weight(1f).padding(start = 16.dp, end = 16.dp, top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 次のアラーム欄は小さくし、その下に鳴動の状態を1行出す (#51 PR2)
            // 「メイン画面に次の予定を出す」OFF でも鳴動の状態の1行は残す (#151)
            NextAlarmBanner(
                nextAlarm?.let { alarmTitle(it) }, nextAlarm?.triggerAtMillis, ringStatusLine(ringStatus),
                showEvent = settings?.showNextEvent != false,
            )
            if (ringStatus.showPermissionBanner) {
                NightBanner(
                    pluralStringResource(
                        R.plurals.agenda_banner_missing_permissions,
                        ringStatus.missingPermissions,
                        ringStatus.missingPermissions,
                    ),
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.fillMaxWidth(),
                    action = stringResource(R.string.agenda_banner_fix),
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
                    pluralStringResource(R.plurals.ring_status_missed_recently, ringStatus.recentMissed, ringStatus.recentMissed),
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.fillMaxWidth(),
                    action = stringResource(R.string.agenda_banner_see_cause),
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
                    labels = modes.map { stringResource(it.labelRes()) },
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
                    contentDescription = stringResource(R.string.agenda_search),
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
                SyncIconButton(
                    manualSync,
                    onClick = {
                        repository.requestManualSync()
                        refreshKey++
                    },
                )
            }
            if (searchOpen) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(stringResource(R.string.agenda_search_hint)) },
                    singleLine = true,
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.agenda_search_clear))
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
                            val key = item.event.instanceKey
                            optimistic[key] = on
                            scope.launch {
                                val result = runCatching { repository.setEventSwitch(item, on) }
                                currentCoroutineContext().ensureActive()
                                result.onSuccess {
                                    settled += key
                                    refreshKey++
                                }.onFailure { e ->
                                    Log.w("AgendaScreen", "予定のスイッチを変えられない: ${e.javaClass.simpleName}")
                                    optimistic -= key
                                    snackbar?.showSnackbar(context.getString(R.string.agenda_switch_failed))
                                }
                            }
                        },
                        optimistic = optimistic,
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

/** 開いている予定が一覧から無くなったか。0件は「読めなかった」と区別できないので、無くなったとは決めない */
internal fun openedEventIsGone(instanceKey: String, loaded: List<AlarmRepository.AgendaItem>): Boolean =
    loaded.isNotEmpty() && loaded.none { it.event.instanceKey == instanceKey }

@Composable
internal fun NextAlarmBanner(title: String?, triggerAtMillis: Long?, statusLine: String, showEvent: Boolean = true) {
    val accent = MaterialTheme.colorScheme.primary
    val context = LocalContext.current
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
                        stringResource(R.string.agenda_next_alarm),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.sp,
                        color = accent,
                    )
                    Text(
                        title ?: stringResource(R.string.agenda_next_alarm_none),
                        fontSize = 15.sp,
                        color = if (title == null) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (triggerAtMillis != null) {
                    Text(
                        DateTimeText.format(context, DatePattern.TIME, triggerAtMillis),
                        // WHY: 12時間表記の「10:44 PM」を 36 で書くと、題の幅が半分も残らない
                        fontSize = if (DateTimeText.is24Hour(context)) 36.sp else 26.sp,
                        fontFamily = com.calendaralarm.ui.theme.OutfitFontFamily,
                        fontWeight = FontWeight.Light,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
        // 鳴動の状態 (1行)
        val statusDescription = stringResource(R.string.agenda_status_description, statusLine)
        Text(
            statusLine,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            modifier = Modifier.semantics { contentDescription = statusDescription },
        )
    }
}

@Composable
internal fun AgendaList(
    items: List<AlarmRepository.AgendaItem>,
    onSelect: (AlarmRepository.AgendaItem) -> Unit,
    onToggle: ((AlarmRepository.AgendaItem, Boolean) -> Unit)? = null,
    showWeekNumbers: Boolean = false,
    optimistic: Map<String, Boolean> = emptyMap(),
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
                                checked = switchChecked(item, optimistic),
                                saving = item.event.instanceKey in optimistic,
                            )
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
    }
}

/** 行のスイッチの値。保存の途中は押した後の値、それ以外は一覧の値 */
internal fun switchChecked(item: AlarmRepository.AgendaItem, optimistic: Map<String, Boolean>): Boolean =
    optimistic[item.event.instanceKey] ?: !item.muted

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
                stringResource(if (searching) R.string.agenda_search_no_match else R.string.agenda_empty_two_weeks),
                style = MaterialTheme.typography.titleSmall.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (!searching) {
                // 予定が無い時の画面 (#51 PR2): 何をすれば鳴るようになるかを1行で
                Text(
                    stringResource(R.string.agenda_empty_hint),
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
        today -> stringResource(R.string.agenda_today) to true
        today + kotlinx.datetime.DatePeriod(days = 1) -> stringResource(R.string.agenda_tomorrow) to false
        else -> null
    }
    Row(
        Modifier.padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            DateTimeText.format(LocalContext.current, DatePattern.SHORT_DATE_WEEKDAY, date),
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
                stringResource(R.string.agenda_week_number, WeekCalendar.isoWeekNumber(date)),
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
    checked: Boolean = !item.muted,
    /** スイッチの変更を保存している途中か。その間はスイッチを押せない */
    saving: Boolean = false,
) {
    val ev = item.event
    val context = LocalContext.current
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
        // WHY: 板の幅 50 は「18:00」の長さで、「20:00」や「10:44 PM」は入らずに切れる。行で題の左がそろうよう、
        // 一番長い時刻の幅を全部の行で取る。12時間表記は題の幅を残すため字も小さくする
        val is24Hour = DateTimeText.is24Hour(context)
        val timeSize = if (is24Hour) 20.sp else 16.sp
        val longest = listOf(0, 10, 20, 22).flatMap { h -> listOf(0, 44).map { DateTimeText.clock(context, h, it) } }
        // WHY: 大きい文字の設定では小さい字ほど大きく広がり、終わりの時刻の方が幅を取る
        val timeWidth = maxOf(
            widestText(
                longest,
                TextStyle(
                    fontSize = timeSize, fontFamily = com.calendaralarm.ui.theme.OutfitFontFamily,
                    fontWeight = FontWeight.Medium, letterSpacing = 0.sp,
                ),
            ),
            widestText(longest.map { "~$it" }, MaterialTheme.typography.labelSmall),
        )
        Column(Modifier.width(timeWidth)) {
            Text(
                timeLabel(context, ev.startMillis, effectiveAllDay),
                fontSize = timeSize,
                fontFamily = com.calendaralarm.ui.theme.OutfitFontFamily,
                fontWeight = FontWeight.Medium,
                // WHY: 既定の字間 0.5 が残ると「18:00」が 50 に収まらず折れる
                letterSpacing = 0.sp,
                // WHY: 英語の「All day」は 50 に収まらないので、終日だけ語の間で折る
                maxLines = if (effectiveAllDay) 2 else 1,
                softWrap = effectiveAllDay,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (!effectiveAllDay) {
                Text(
                    "~" + timeLabel(context, ev.endMillis, false),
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
                ev.title.ifBlank { stringResource(R.string.agenda_untitled) },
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
                    overflow = TextOverflow.Ellipsis,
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
                                stringResource(R.string.minutes_before, item.minutesBefore) +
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
            val switchDescription = when {
                item.calendarOff -> stringResource(R.string.agenda_switch_calendar_off)
                item.accountOff -> stringResource(R.string.agenda_switch_account_off)
                item.allDayOff -> stringResource(R.string.agenda_switch_all_day_off)
                item.muteAll && item.muted -> stringResource(R.string.agenda_switch_all_muted)
                else -> stringResource(
                    R.string.agenda_switch_ring_for,
                    ev.title.ifBlank { stringResource(R.string.agenda_switch_event_fallback) },
                )
            }
            NightSwitch(
                checked = checked,
                onCheckedChange = onToggle,
                enabled = !item.switchLocked && !saving,
                modifier = Modifier.semantics { contentDescription = switchDescription },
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
    val context = LocalContext.current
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
                ev.title.ifBlank { stringResource(R.string.agenda_untitled) },
                fontSize = 30.sp,
                lineHeight = 36.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            val start = timeLabel(context, ev.startMillis, ev.allDay)
            val range = if (ev.allDay) {
                start
            } else {
                stringResource(R.string.agenda_time_range, start, timeLabel(context, ev.endMillis, false))
            }
            Text(
                "${DateTimeText.format(context, DatePattern.SHORT_DATE_WEEKDAY, eventDate(ev))}  $range  ${item.calendarName}",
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
                    contentDescription = stringResource(R.string.agenda_location),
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
            EventAction.ALARM to stringResource(R.string.action_alarm),
            EventAction.NOTIFY to stringResource(R.string.action_notify),
            EventAction.MUTE to stringResource(R.string.action_mute),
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
            val options = listOf(0, 5, 10, 15, 30, 60).map { it to leadLabel(it) }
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
                Text(stringResource(R.string.agenda_reset_override))
            }
        }
    }
}

// ---- 表示ヘルパ ----

private fun timeLabel(context: Context, millis: Long, allDay: Boolean): String =
    if (allDay) context.getString(R.string.agenda_all_day) else DateTimeText.format(context, DatePattern.TIME, millis)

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
                weatherDailySummary(f),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, letterSpacing = 0.sp),
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                stringResource(
                    R.string.agenda_forecast_at,
                    location,
                    DateTimeText.format(LocalContext.current, DatePattern.TIME_PADDED, forecastAtMillis),
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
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
            weatherWord(f.current.weatherCode),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(16.dp))
        val context = LocalContext.current
        f.hourly.take(9).forEach { h ->
            Text(
                "${DateTimeText.format(context, DatePattern.HOUR, h.epochMillis)} ${weatherEmoji(h.weatherCode)} ${h.temperature.toInt()}°",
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
    val context = LocalContext.current
    val sources = mapOf(
        AlarmExpander.RingSource.APP_OFFSET to stringResource(R.string.agenda_ring_source_app),
        AlarmExpander.RingSource.EXTRA_REMINDER to stringResource(R.string.agenda_ring_source_extra),
        AlarmExpander.RingSource.CALENDAR_REMINDER to stringResource(R.string.agenda_ring_source_calendar),
        AlarmExpander.RingSource.START_WITHOUT_CALENDAR_REMINDER to stringResource(R.string.agenda_ring_source_start),
    )
    val itemFormat = stringResource(R.string.agenda_ring_time_item)
    val sep = stringResource(R.string.agenda_ring_time_sep)
    val text = item.ringTimes.joinToString(sep) { r ->
        String.format(itemFormat, timeLabel(context, r.triggerAtMillis, false), sources[r.source].orEmpty())
    }
    Text(
        stringResource(R.string.agenda_ring_times, text),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.testTag("agenda_ring_times"),
    )
}
