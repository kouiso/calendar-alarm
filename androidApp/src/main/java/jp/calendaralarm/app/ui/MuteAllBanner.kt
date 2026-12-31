package jp.calendaralarm.app.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import jp.calendaralarm.app.R
import jp.calendaralarm.app.ui.theme.NightBanner
import jp.calendaralarm.app.ui.theme.StatusColors

/**
 * 「すべてのアラームをミュート」中に予定・アラームの両タブへ出す帯 (#272)。
 * 「解除」は設定を書き換えるだけで、再同期は設定の見張り (watchScheduleSettings, #255) が行う
 */
@Composable
internal fun MuteAllBanner(onUnmute: () -> Unit, modifier: Modifier = Modifier) {
    NightBanner(
        message = stringResource(R.string.mute_all_banner),
        containerColor = StatusColors.warnBackground,
        contentColor = StatusColors.warn,
        modifier = modifier.fillMaxWidth(),
        action = stringResource(R.string.mute_all_banner_unmute),
        onAction = onUnmute,
    )
}
