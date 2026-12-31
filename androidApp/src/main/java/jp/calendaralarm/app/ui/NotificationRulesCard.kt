package jp.calendaralarm.app.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import jp.calendaralarm.app.R
import kotlinx.datetime.DayOfWeek
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.app.NotificationManagerCompat
import jp.calendaralarm.app.data.SettingsRepository
import jp.calendaralarm.app.engine.NotificationRuleTemplates
import jp.calendaralarm.app.shared.ai.NotificationRuleGenerator
import jp.calendaralarm.app.ai.AiConfig
import jp.calendaralarm.app.shared.model.NotificationRuleSpec
import jp.calendaralarm.app.ui.theme.NightSwitch
import kotlinx.coroutines.launch

/**
 * 通知アラームの設定カード: 有効化・権限誘導・ルール一覧・追加
 * (手動/テンプレート/AI生成の3経路。元アプリと同じ導線。AI はキーを渡したビルドだけ)。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NotificationRulesCard(settings: SettingsRepository, prefs: SettingsRepository.Settings) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val listenerGranted = NotificationManagerCompat
        .getEnabledListenerPackages(context).contains(context.packageName)

    var editDraft by remember { mutableStateOf<NotificationRuleSpec?>(null) }
    /** 編集中のルールの一覧上の位置。null (追加時) は保存で末尾に足し、index ありは同じ位置を上書きする */
    var editIndex by remember { mutableStateOf<Int?>(null) }
    var aiText by remember { mutableStateOf<String?>(null) }
    // 連続する AI 生成を区別する番号。古い結果が開き直したダイアログを上書きしないため (#424)
    var aiRequestId by remember { mutableIntStateOf(0) }

    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
            // 有効化 + 権限状態
            IconSettingRow(Icons.Default.Notifications) {
                Text(
                    stringResource(if (listenerGranted) R.string.rules_title else R.string.rules_title_needs_permission),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                NightSwitch(
                    checked = prefs.notificationAlarmEnabled,
                    onCheckedChange = {
                        scope.launch { settings.setNotificationAlarmEnabled(it) }
                    },
                    modifier = Modifier.minimumInteractiveComponentSize(),
                )
            }
            if (!listenerGranted) {
                TextButton(onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }) { Text(stringResource(R.string.rules_grant_access)) }
            }

            // ルール一覧。行を押すと中身が入った状態でダイアログが開き、上書き・削除できる (#226)
            prefs.notificationRules.forEachIndexed { index, rule ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { editIndex = index; editDraft = rule },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(rule.name, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            listOfNotNull(
                                rule.packageName,
                                rule.requiredKeywords.joinToString("+").ifBlank { null },
                                rule.anyKeywords.joinToString("/").ifBlank { null },
                            ).joinToString("  "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    IconButton(onClick = {
                        scope.launch {
                            settings.setNotificationRules(
                                prefs.notificationRules - rule,
                            )
                        }
                    }) { Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.common_delete)) }
                }
            }

            // 追加ボタン群
            Row(Modifier.fillMaxWidth()) {
                TextButton(onClick = { editIndex = null; editDraft = NotificationRuleSpec(name = "") }) {
                    Text(stringResource(R.string.rules_add))
                }
                if (AiConfig.available) {
                    TextButton(onClick = { aiText = "" }) {
                        Text(stringResource(R.string.rules_ai_generate))
                    }
                }
            }
            // テンプレート。英語は名前が長く、3 個固定の行だと 1 文字ずつ折り返すので、幅に合わせて折り返す
            FlowRow(Modifier.fillMaxWidth()) {
                NotificationRuleTemplates.all(context).forEach { t ->
                    TextButton(onClick = {
                        scope.launch {
                            settings.setNotificationRules(
                                prefs.notificationRules + t,
                            )
                        }
                    }) { Text(t.name, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }

    // 手動/AI生成で埋めた下書きを編集する共通ダイアログ。
    // 既存ルールの編集 (editIndex あり) は「保存」で同じ位置を上書きし、「削除」もここに置く
    editDraft?.let { draft ->
        val index = editIndex
        RuleEditDialog(
            initial = draft,
            onDismiss = { editDraft = null; editIndex = null },
            onSave = { rule ->
                scope.launch {
                    settings.setNotificationRules(
                        if (index == null) {
                            prefs.notificationRules + rule
                        } else {
                            prefs.notificationRules.mapIndexed { i, r -> if (i == index) rule else r }
                        },
                    )
                }
                editDraft = null
                editIndex = null
            },
            onDelete = index?.let { i ->
                {
                    scope.launch {
                        settings.setNotificationRules(
                            prefs.notificationRules.filterIndexed { j, _ -> j != i },
                        )
                    }
                    editDraft = null
                    editIndex = null
                }
            },
        )
    }

    // AI生成: 要望文を入れて生成→下書きに流し込む
    aiText?.let { text ->
        var working by remember { mutableStateOf(false) }
        var genError by remember { mutableStateOf<String?>(null) }
        // 生成は画面の外 (コルーチン) で終わるので、出す文言は先に引いておく
        val noAiMessage = stringResource(R.string.rules_ai_unavailable)
        val failedMessage = stringResource(R.string.rules_ai_failed)
        AlertDialog(
            onDismissRequest = { aiText = null },
            title = { Text(stringResource(R.string.rules_ai_title)) },
            text = {
                Column {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { aiText = it },
                        placeholder = { Text(stringResource(R.string.rules_ai_placeholder)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    genError?.let {
                        Spacer(Modifier.height(4.dp))
                        Text(it, color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !working && text.isNotBlank(),
                    onClick = {
                        working = true
                        val myRequest = ++aiRequestId
                        scope.launch {
                            val api = AiConfig.api()
                            if (api == null) {
                                genError = noAiMessage
                                working = false
                                return@launch
                            }
                            val spec = NotificationRuleGenerator(api).generate(text)
                            working = false
                            if (spec == null) genError = failedMessage
                            // 閉じた後・新しい生成の後に届いた結果で開いている編集を上書きしない
                            else if (aiText != null && aiRequestId == myRequest) { editIndex = null; editDraft = spec; aiText = null }
                        }
                    },
                ) { AiRunLabel(working) }
            },
            dismissButton = { TextButton(onClick = { aiText = null }) { Text(stringResource(R.string.common_back)) } },
        )
    }
}

/** 「生成」のボタンの中身。走っている間は言葉の左に輪を出す (#222) */
@Composable
internal fun AiRunLabel(working: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (working) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(stringResource(if (working) R.string.rules_ai_working else R.string.rules_ai_run))
    }
}

/**
 * ルールの手動編集ダイアログ。キーワードはカンマ区切り、曜日はチップ。
 * onDelete を渡すと既存ルールの編集扱いになり、ボタンは「削除・戻る・保存」(#226)。
 * null なら新規追加で「戻る・追加」。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RuleEditDialog(
    initial: NotificationRuleSpec,
    onDismiss: () -> Unit,
    onSave: (NotificationRuleSpec) -> Unit,
    onDelete: (() -> Unit)? = null,
) {
    var name by remember { mutableStateOf(initial.name) }
    var pkg by remember { mutableStateOf(initial.packageName.orEmpty()) }
    var req by remember { mutableStateOf(initial.requiredKeywords.joinToString(",")) }
    var any by remember { mutableStateOf(initial.anyKeywords.joinToString(",")) }
    var exc by remember { mutableStateOf(initial.excludeKeywords.joinToString(",")) }
    var days by remember { mutableStateOf(initial.daysOfWeek.toSet()) }
    // 時間帯は0時からの分 (null=終日)。開始=終了でも終日扱い
    var startMinute by remember { mutableStateOf(initial.startMinuteOfDay) }
    var endMinute by remember { mutableStateOf(initial.endMinuteOfDay) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rules_edit_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(value = name, onValueChange = { name = it },
                    label = { Text(stringResource(R.string.timer_preset_name)) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = pkg, onValueChange = { pkg = it },
                    label = { Text(stringResource(R.string.rules_target_apps)) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = req, onValueChange = { req = it },
                    label = { Text(stringResource(R.string.rules_required_keywords)) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = any, onValueChange = { any = it },
                    label = { Text(stringResource(R.string.rules_any_keywords)) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = exc, onValueChange = { exc = it },
                    label = { Text(stringResource(R.string.rules_exclude_keywords)) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RuleTimeField(
                        stringResource(R.string.rules_start_time), startMinute, { startMinute = it }, Modifier.weight(1f),
                    )
                    RuleTimeField(
                        stringResource(R.string.rules_end_time), endMinute, { endMinute = it }, Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(8.dp))
                // 曜日 (1=月..7=日)。英語の3文字表記だと1行に7枚収まらないため折り返す
                FlowRow(Modifier.fillMaxWidth()) {
                    listOf(
                        DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY,
                        DayOfWeek.FRIDAY, DayOfWeek.SATURDAY, DayOfWeek.SUNDAY,
                    ).map { weekdayShort(it) }.forEachIndexed { i, d ->
                        val dow = i + 1
                        FilterChip(
                            selected = dow in days,
                            onClick = {
                                days = if (dow in days) days - dow else days + dow
                            },
                            label = { Text(d, maxLines = 1) },
                            modifier = Modifier.padding(end = 2.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = {
                    onSave(
                        NotificationRuleSpec(
                            name = name.trim(),
                            packageName = pkg.trim().ifBlank { null },
                            requiredKeywords = req.split(',').map { it.trim() }.filter { it.isNotEmpty() },
                            anyKeywords = any.split(',').map { it.trim() }.filter { it.isNotEmpty() },
                            excludeKeywords = exc.split(',').map { it.trim() }.filter { it.isNotEmpty() },
                            daysOfWeek = days.sorted(),
                            startMinuteOfDay = startMinute,
                            endMinuteOfDay = endMinute,
                        ),
                    )
                },
            ) { Text(stringResource(if (onDelete == null) R.string.common_add else R.string.common_save)) }
        },
        dismissButton = {
            Row {
                onDelete?.let { delete ->
                    TextButton(onClick = delete) {
                        Text(
                            stringResource(R.string.common_delete),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_back)) }
            }
        },
    )
}

/** 時計を初めて開いた時の時刻 (9:00) */
private const val RULE_TIME_INITIAL_MINUTE = 9 * 60

/** 時間帯の開始・終了の欄。押すとアラームの編集と同じ時計が開き、「終日」で空 (null) に戻す (#293) */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RuleTimeField(label: String, minuteOfDay: Int?, onChange: (Int?) -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    var picking by remember { mutableStateOf(false) }
    val value = minuteOfDay?.let { DateTimeText.clock(context, it) }.orEmpty()
    // WHY: 空の欄は見た目では空のままにするが、読み上げでは値が無い理由が伝わらない
    val spokenValue = value.ifEmpty { stringResource(R.string.rules_time_all_day) }
    Box(modifier) {
        OutlinedTextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().focusProperties { canFocus = false }.clearAndSetSemantics {},
        )
        // WHY: 入力欄は自分で指の操作を受け取り、押した事を外へ渡さない
        Box(
            Modifier.matchParentSize()
                .clickable(role = Role.Button) { picking = true }
                .semantics { contentDescription = "$label $spokenValue" },
        )
    }
    if (picking) {
        val initial = minuteOfDay ?: RULE_TIME_INITIAL_MINUTE
        val state = rememberTimePickerState(initial / 60, initial % 60, is24Hour = DateTimeText.is24Hour(context))
        AlertDialog(
            onDismissRequest = { picking = false },
            // WHY: 既定の幅は画面より狭く、午前・午後の付いた時計が入りきらない
            properties = DialogProperties(usePlatformDefaultWidth = false),
            title = { Text(label) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) { DeviceTimePicker(state = state) }
            },
            confirmButton = {
                TextButton(onClick = { onChange(state.hour * 60 + state.minute); picking = false }) {
                    Text(stringResource(R.string.common_ok))
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { onChange(null); picking = false }) { Text(stringResource(R.string.rules_time_all_day)) }
                    TextButton(onClick = { picking = false }) { Text(stringResource(R.string.common_cancel)) }
                }
            },
        )
    }
}
