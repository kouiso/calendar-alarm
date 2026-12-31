package jp.calendaralarm.app.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.EventBusy
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Snooze
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import jp.calendaralarm.app.R
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import jp.calendaralarm.app.data.AlarmRepository
import jp.calendaralarm.app.data.SettingsRepository
import jp.calendaralarm.app.shared.model.StandaloneAlarm
import jp.calendaralarm.app.ui.theme.NightButton
import jp.calendaralarm.app.ui.theme.NightCard
import jp.calendaralarm.app.ui.theme.NightChip
import jp.calendaralarm.app.ui.theme.NightDayCircle
import jp.calendaralarm.app.ui.theme.NightDivider
import jp.calendaralarm.app.ui.theme.NightIconButton
import jp.calendaralarm.app.ui.theme.NightListCard
import jp.calendaralarm.app.ui.theme.NightSwitch
import jp.calendaralarm.app.ui.theme.NightTopBar
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import jp.calendaralarm.app.shared.model.RepeatMode
import kotlin.time.Clock
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime

/**
 * アラーム編集。時刻・曜日繰り返し・休止日・ラベル・音・スヌーズを一画面で。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AlarmEditScreen(
    repository: AlarmRepository,
    settings: SettingsRepository,
    alarmId: Long,
    onDone: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val alarms by repository.standaloneAlarmsFlow().collectAsState(initial = emptyList())
    val existing = alarms.firstOrNull { it.id == alarmId }

    var loaded by remember { mutableStateOf(alarmId == 0L) }
    var hour by remember { mutableIntStateOf(7) }
    var minute by remember { mutableIntStateOf(0) }
    var label by remember { mutableStateOf("") }
    var days by remember { mutableStateOf(setOf<DayOfWeek>()) }
    var repeatMode by remember { mutableStateOf(RepeatMode.ONCE) }
    var repeatInterval by remember { mutableIntStateOf(1) }
    var anchorDate by remember {
        mutableStateOf(
            Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date,
        )
    }
    var exceptions by remember { mutableStateOf(setOf<LocalDate>()) }
    var snooze by remember { mutableIntStateOf(10) }
    var soundUri by remember { mutableStateOf<String?>(null) }
    var soundSelectionFailed by remember { mutableStateOf(false) }
    var muteUntilUnlock by remember { mutableStateOf(false) }
    var enabled by remember { mutableStateOf(true) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showAnchorPicker by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (alarmId == 0L) {
            snooze = settings.flow.first().defaultSnoozeMinutes
        }
    }

    val timeState = rememberTimePickerState(initialHour = hour, initialMinute = minute, is24Hour = DateTimeText.is24Hour(context))

    LaunchedEffect(existing?.id) {
        if (!loaded && existing != null) {
            hour = existing.hour
            minute = existing.minute
            label = existing.label
            days = existing.daysOfWeek
            repeatMode = existing.effectiveRepeatMode()
            repeatInterval = existing.repeatInterval
            existing.repeatAnchorMillis?.let {
                anchorDate = Instant.fromEpochMilliseconds(it)
                    .toLocalDateTime(TimeZone.UTC).date
            }
            exceptions = existing.exceptions
            snooze = existing.snoozeMinutes
            muteUntilUnlock = existing.muteUntilUnlock
            soundUri = existing.soundUri
            enabled = existing.enabled
            // TimePicker は remember の初期値しか見ないため、
            // 既存アラームの読み込み後に明示的に同期する
            timeState.hour = existing.hour
            timeState.minute = existing.minute
            loaded = true
        }
    }

    val soundPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val picked = persistPickedSound(uri) {
                context.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (picked != null) soundUri = picked
            soundSelectionFailed = picked == null
        }
    }

    LaunchedEffect(timeState.hour, timeState.minute) {
        hour = timeState.hour
        minute = timeState.minute
    }

    Scaffold(
        // WHY: 端末の帯の余白は外側の Scaffold (MainScaffold) が入れているので、ここで重ねない
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            NightTopBar(
                stringResource(if (alarmId == 0L) R.string.alarm_edit_new else R.string.alarm_edit_title),
                onBack = onDone,
            ) {
                NightSwitch(checked = enabled, onCheckedChange = { enabled = it }, modifier = Modifier.padding(end = 8.dp))
            }
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // WHY: 時計の針の向きは部品を作った時の時刻で決まるので、保存済みの時刻を読み込んだら作り直す
            key(loaded) { DeviceTimePicker(state = timeState) }

            OutlinedTextField(
                value = label,
                onValueChange = { label = it },
                label = { Text(stringResource(R.string.alarm_edit_label)) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            )

            // 繰り返しモード (元アプリ: 1回のみ/曜日/毎月/x日ごと/x週ごと/xヶ月ごと)
            val repeatDescription = stringResource(R.string.alarm_edit_repeat)
            NightCard(Modifier.semantics { contentDescription = repeatDescription }, spacing = 8.dp) {
                // WHY: 英語表記では6枚が1行に収まらず末尾が描画されないため、折り返して全部を選べるようにする
                ChipFlow {
                    listOf(
                        RepeatMode.ONCE to R.string.repeat_chip_once, RepeatMode.WEEKLY to R.string.repeat_chip_weekly,
                        RepeatMode.MONTHLY to R.string.repeat_monthly, RepeatMode.INTERVAL_DAYS to R.string.repeat_chip_days,
                        RepeatMode.INTERVAL_WEEKS to R.string.repeat_chip_weeks, RepeatMode.INTERVAL_MONTHS to R.string.repeat_chip_months,
                    ).forEach { (m, labelRes) ->
                        NightChip(stringResource(labelRes), selected = repeatMode == m, onClick = { repeatMode = m })
                    }
                }
                if (repeatMode == RepeatMode.WEEKLY) {
                    // WHY: 丸7つは 288 要り、幅 320 の画面では1行に入らない。折り返さないと「土」がつぶれて選べない
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val order = listOf(
                            DayOfWeek.SUNDAY, DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
                            DayOfWeek.THURSDAY, DayOfWeek.FRIDAY, DayOfWeek.SATURDAY,
                        )
                        order.forEach { d ->
                            NightDayCircle(
                                weekdayShort(d),
                                selected = d in days,
                                onClick = { days = if (d in days) days - d else days + d },
                            )
                        }
                    }
                }
                if (repeatMode in setOf(
                        RepeatMode.MONTHLY, RepeatMode.INTERVAL_DAYS,
                        RepeatMode.INTERVAL_WEEKS, RepeatMode.INTERVAL_MONTHS,
                    )
                ) {
                    // 起点日: 毎月=この日付の「日」、周期=この日から数える
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (repeatMode == RepeatMode.MONTHLY) stringResource(R.string.repeat_monthly_day, anchorDate.day)
                            else stringResource(R.string.alarm_edit_anchor, DateTimeText.format(context, DatePattern.SHORT_DATE, anchorDate)),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { showAnchorPicker = true }) { Text(stringResource(R.string.alarm_edit_change)) }
                    }
                }
                if (repeatMode in setOf(
                        RepeatMode.INTERVAL_DAYS, RepeatMode.INTERVAL_WEEKS,
                        RepeatMode.INTERVAL_MONTHS,
                    )
                ) {
                    ChipFlow {
                        listOf(1, 2, 3, 5, 7, 10, 14, 30).forEach { n ->
                            NightChip("$n", selected = repeatInterval == n, onClick = { repeatInterval = n })
                        }
                    }
                }
            }

            NightListCard {
                // 休止日 (例外)
                EditRow(Icons.Default.EventBusy, stringResource(R.string.alarm_edit_skip_days)) {
                    EditRowText(stringResource(R.string.alarm_edit_skip_dates))
                    NightIconButton(
                        Icons.Default.Add,
                        stringResource(R.string.alarm_edit_add_skip_date),
                        onClick = { showDatePicker = true },
                    )
                }
                if (exceptions.isNotEmpty()) {
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        exceptions.sorted().forEach { d ->
                            InputChip(
                                selected = false,
                                onClick = { exceptions -= d },
                                label = { Text(DateTimeText.format(context, DatePattern.SHORT_DATE, d)) },
                                trailingIcon = {
                                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.common_delete), Modifier.width(16.dp))
                                },
                            )
                        }
                    }
                }
                NightDivider()
                EditRow(Icons.Default.Snooze, stringResource(R.string.alarm_edit_snooze)) {
                    FlowRow(
                        Modifier.weight(1f).padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(5, 10, 15).forEach { m ->
                            NightChip(
                                stringResource(R.string.unit_minutes_value, m),
                                selected = snooze == m,
                                onClick = { snooze = m },
                                height = 36.dp,
                            )
                        }
                    }
                }
                NightDivider()
                EditRow(Icons.Default.MusicNote, stringResource(R.string.alarm_edit_sound)) {
                    EditRowText(
                        stringResource(if (soundUri == null) R.string.alarm_edit_sound_default else R.string.alarm_edit_sound_selected),
                    )
                    if (soundUri != null) {
                        NightIconButton(
                            Icons.Default.Close,
                            stringResource(R.string.alarm_edit_sound_reset),
                            onClick = {
                                soundUri = null
                                soundSelectionFailed = false
                            },
                        )
                    }
                    NightIconButton(
                        Icons.Default.Add,
                        stringResource(R.string.alarm_edit_sound_pick),
                        onClick = { soundPicker.launch(arrayOf("audio/*")) },
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                SoundSelectionFailedBanner(soundSelectionFailed, Modifier.padding(bottom = 8.dp))
                NightDivider()
                // 「ロック解除までミュート」: 寝ている間に鳴らしたくない用途
                EditRow(Icons.Default.Lock, iconDescription = null) {
                    EditRowText(stringResource(R.string.alarm_edit_mute_until_unlock))
                    NightSwitch(checked = muteUntilUnlock, onCheckedChange = { muteUntilUnlock = it })
                }
            }

            NightButton(
                stringResource(R.string.common_save),
                onClick = {
                    scope.launch {
                        val alarm = StandaloneAlarm(
                            id = alarmId,
                            enabled = enabled,
                            hour = hour, minute = minute,
                            daysOfWeek = if (repeatMode == RepeatMode.WEEKLY) days else emptySet(),
                            label = label.trim(),
                            soundUri = soundUri,
                            snoozeMinutes = snooze,
                            exceptions = exceptions,
                            muteUntilUnlock = muteUntilUnlock,
                            repeatMode = repeatMode,
                            repeatInterval = repeatInterval,
                            repeatAnchorMillis = when (repeatMode) {
                                RepeatMode.MONTHLY, RepeatMode.INTERVAL_DAYS,
                                RepeatMode.INTERVAL_WEEKS, RepeatMode.INTERVAL_MONTHS ->
                                    anchorDate.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
                                else -> null
                            },
                        )
                        val id = repository.upsertStandaloneAlarm(alarm)
                        val notice = AlarmSavedNotice.of(
                            enabled = alarm.enabled,
                            muteAll = settings.flow.first().muteAll,
                            nextTriggerAtMillis = repository.nextStandaloneTriggerAt(id),
                            hasOccurrence = repository.hasStandaloneOccurrence(id),
                            nowMillis = System.currentTimeMillis(),
                        )
                        // WHY: この画面は直後に閉じるので、画面をまたいで残る Toast で知らせる
                        Toast.makeText(
                            context.applicationContext,
                            alarmSavedNoticeText(context, notice),
                            Toast.LENGTH_LONG,
                        ).show()
                        onDone()
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    if (showAnchorPicker) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = anchorDate.atStartOfDayIn(TimeZone.UTC)
                .toEpochMilliseconds(),
        )
        DatePickerDialog(
            onDismissRequest = { showAnchorPicker = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { millis ->
                        anchorDate = Instant.fromEpochMilliseconds(millis)
                            .toLocalDateTime(TimeZone.UTC).date
                    }
                    showAnchorPicker = false
                }) { Text(stringResource(R.string.common_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { showAnchorPicker = false }) { Text(stringResource(R.string.common_cancel)) }
            },
        ) {
            DatePicker(state = state)
        }
    }

    if (showDatePicker) {
        val state = rememberDatePickerState()
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { millis ->
                        val d = Instant.fromEpochMilliseconds(millis)
                            .toLocalDateTime(TimeZone.UTC).date
                        exceptions += d
                    }
                    showDatePicker = false
                }) { Text(stringResource(R.string.common_add)) }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) { Text(stringResource(R.string.common_cancel)) }
            },
        ) {
            DatePicker(state = state)
        }
    }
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

/** .r48: 高さ 48 以上・中の間 10・印 22 */
@Composable
private fun EditRow(icon: ImageVector, iconDescription: String?, content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, iconDescription, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

@Composable
private fun RowScope.EditRowText(text: String) {
    Text(
        text,
        modifier = Modifier.weight(1f),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

/** 続けて読む許可が取れた時だけ URI の文字列を返す。許可を出さない提供元のファイルは null (#146) */
internal fun persistPickedSound(uri: Uri, grantReadPermission: (Uri) -> Unit): String? =
    // WHY: 許可を出さない提供元は例外を投げる。受けないと画面ごと落ち、編集中の内容も消える
    if (runCatching { grantReadPermission(uri) }.isSuccess) uri.toString() else null
