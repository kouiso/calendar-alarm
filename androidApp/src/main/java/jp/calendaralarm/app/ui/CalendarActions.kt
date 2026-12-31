package jp.calendaralarm.app.ui

import android.accounts.AccountManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import jp.calendaralarm.app.R
import jp.calendaralarm.app.data.ManualSyncStatus
import jp.calendaralarm.app.data.ManualSyncStatus.Phase
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * カレンダーの欄の最後に置く3つの操作 (#218)。
 * @param nowMillis 今日の回かを決める今の時刻
 */
@Composable
internal fun CalendarActionsCard(
    status: ManualSyncStatus,
    nowMillis: Long,
    onAddAccount: () -> Unit,
    onResync: () -> Unit,
    onAbout: () -> Unit,
) {
    val resyncing = status.phase == Phase.RUNNING
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(vertical = 6.dp)) {
            ActionRow(
                Icons.Default.PersonAdd,
                stringResource(R.string.settings_calendar_add_account),
                note = stringResource(R.string.settings_calendar_add_account_note),
                onClick = onAddAccount,
            )
            ActionRow(
                Icons.Default.Refresh,
                stringResource(if (resyncing) R.string.settings_calendar_resyncing else R.string.settings_calendar_resync),
                note = resyncNote(status, nowMillis),
                noteColor = if (status.phase == Phase.DONE) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                running = resyncing,
                // WHY: 結果は押した後に遅れて出る。読み上げを使う人には、行の言葉が変わった事を知らせないと伝わらない
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                onClick = onResync,
            )
            ActionRow(Icons.Default.Info, stringResource(R.string.settings_calendar_about), onClick = onAbout)
        }
    }
}

// WHY: 走っている間に前の回の結果が残っていると、もう終わったように見えるので、RUNNING では何も出さない
@Composable
private fun resyncNote(status: ManualSyncStatus, nowMillis: Long): String? {
    val finishedAt = status.finishedAtMillis
    if (status.phase != Phase.DONE || finishedAt == null) return manualSyncMessageRes(status)?.let { stringResource(it) }
    val context = LocalContext.current
    val tz = TimeZone.currentSystemDefault()
    fun day(millis: Long) = Instant.fromEpochMilliseconds(millis).toLocalDateTime(tz).date
    val at = if (day(finishedAt) == day(nowMillis)) {
        DateTimeText.format(context, DatePattern.TIME, finishedAt)
    } else {
        DateTimeText.dateTime(context, DatePattern.SHORT_DATE, finishedAt)
    }
    return stringResource(R.string.settings_calendar_resync_done, at)
}

@Composable
private fun ActionRow(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    note: String? = null,
    noteColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    running: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        modifier
            .fillMaxWidth()
            .clickable(enabled = !running, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (running) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        } else {
            // NOTE: 隣に同じ意味の言葉があるので、印は読み上げない
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = noteColor)
        }
    }
}

@Composable
internal fun AboutImportDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) } },
        title = { Text(stringResource(R.string.settings_calendar_about)) },
        text = {
            // WHY: 大きい文字では説明が画面の高さを超える。流せないと後ろの Microsoft の手順が読めない
            Text(
                stringResource(R.string.settings_calendar_about_body),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
    )
}

internal val ADD_ACCOUNT_TYPES: Array<String> = arrayOf(
    "com.microsoft.exchange",
    // NOTE: ここから3つは AOSP の連絡先アプリの ExchangeAccountType と同じ。Gmail アプリの Exchange は最後の型を名乗る
    "com.android.exchange",
    "com.google.android.exchange",
    "com.google.android.gm.exchange",
    "com.exchange",
    "com.google",
    // NOTE: Outlook アプリの型。公開されている端末の dumpsys account の記録2つに、この名前で出ている
    // https://github.com/MatheusNeves119/LogForensic/blob/9ee17c9c3ba7b439c8fb8e9e63fc32dd44e73805/logs/account.txt
    // https://github.com/faztricknew-cyber/dekcah/blob/b75e7e7f0994c59a58d4331ba1a6a1e515131fbe/evidence/realme_dumpsys_account_user0.txt
    "com.microsoft.office.outlook.USER_ACCOUNT",
    "com.microsoft.office.outlook.account",
)

/** 端末の「アカウントを追加」を、Exchange・Google・Outlook に絞って開く intent */
internal fun addAccountIntent(): Intent = Intent(Settings.ACTION_ADD_ACCOUNT)
    .putExtra(Settings.EXTRA_ACCOUNT_TYPES, ADD_ACCOUNT_TYPES)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

/** アカウントを足す画面が無いか、足せる種類が1つも無い端末では、端末の設定のトップを開く */
internal fun openAddAccount(context: Context) {
    // WHY: 合う種類が無くても Settings の画面は開き、空のまま残る。startActivity は成功するので、開く前に数える
    val addable = AccountManager.get(context).authenticatorTypes.any { it.type in ADD_ACCOUNT_TYPES }
    if (addable && runCatching { context.startActivity(addAccountIntent()) }.isSuccess) return
    runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        // WHY: 設定を閉じた端末 (管理された端末など) では、これも開けない。押しただけでアプリを落とさない
        .onFailure { Log.w("CalendarActions", "端末の設定を開けない: ${it.javaClass.simpleName}") }
}
