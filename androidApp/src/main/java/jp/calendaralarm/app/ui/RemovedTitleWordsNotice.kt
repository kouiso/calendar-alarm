package jp.calendaralarm.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import jp.calendaralarm.app.R
import jp.calendaralarm.app.data.SettingsRepository
import jp.calendaralarm.app.engine.AlarmService
import kotlinx.coroutines.launch

/**
 * 消したタイトルコードの設定に言葉を登録していた人へ、1回だけ知らせる (#203)。
 * [next] は許可を頼むシート。知らせと重ねないよう、閉じるまで組まない。
 * [waits] は取り込みの確認が出ている間 true。その間と鳴動中は、知らせを出さずに待つ
 */
@Composable
internal fun RemovedTitleWordsGate(settings: SettingsRepository, waits: Boolean, next: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val saved by settings.removedTitleWords.collectAsState(initial = null)
    val ringing by AlarmService.ringingInstanceId.collectAsState()
    val words = saved ?: return
    if (words.isEmpty) {
        next()
    } else if (!waits && ringing == null) {
        RemovedTitleWordsDialog(words) { scope.launch { settings.clearRemovedTitleWords() } }
    }
}

@Composable
internal fun RemovedTitleWordsDialog(words: SettingsRepository.RemovedTitleWords, onClose: () -> Unit) {
    AlertDialog(
        // WHY: 一度しか出さない知らせなので、外側を触った時や戻るでは閉じない。読む前に言葉が消えてしまう
        onDismissRequest = {},
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.common_close)) } },
        title = { Text(stringResource(R.string.title_words_removed_title)) },
        text = {
            // WHY: 言葉は各15個まで登録できた。多い時と大きい文字では画面の高さを超える
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val style = MaterialTheme.typography.bodyMedium
                if (words.ringing.isNotEmpty()) {
                    Text(stringResource(R.string.title_words_removed_ringing, words.ringing.joinToString(" / ")), style = style)
                }
                if (words.silent.isNotEmpty()) {
                    Text(stringResource(R.string.title_words_removed_silent, words.silent.joinToString(" / ")), style = style)
                }
                Text(stringResource(R.string.title_words_removed_body), style = style)
            }
        },
    )
}
