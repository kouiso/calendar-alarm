package com.calendaralarm.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.calendaralarm.R
import com.calendaralarm.ui.theme.NightBanner

/**
 * 「すべてのアラームをミュート」中に予定・アラームの両タブへ出す帯 (#272)。
 * 「解除」は設定を書き換えるだけで、再同期は設定の見張り (watchScheduleSettings, #255) が行う
 */
@Composable
internal fun MuteAllBanner(onUnmute: () -> Unit, modifier: Modifier = Modifier) {
    NightBanner(
        message = stringResource(R.string.mute_all_banner),
        containerColor = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = modifier.fillMaxWidth(),
        action = stringResource(R.string.mute_all_banner_unmute),
        onAction = onUnmute,
    )
}
