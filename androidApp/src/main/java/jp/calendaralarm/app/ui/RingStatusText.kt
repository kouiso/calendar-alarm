package jp.calendaralarm.app.ui

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import jp.calendaralarm.app.R
import jp.calendaralarm.app.shared.logic.RingStatus

/**
 * shared の RingStatus が返す種類と数を、予定画面・設定画面の1行の文言に変える (#291)。
 * shared には文字リソースが無いので、文言は Android の strings.xml (values / values-en) から引く。
 */
internal fun ringStatusLine(res: Resources, summary: RingStatus.Summary): String = when (summary.kind) {
    RingStatus.Kind.MISSING_PERMISSION -> res.getQuantityString(
        R.plurals.ring_status_missing_permission, summary.missingPermissions, summary.missingPermissions,
    )
    RingStatus.Kind.ALL_MUTED -> res.getString(R.string.ring_status_all_muted)
    RingStatus.Kind.ALARM_MUTED -> res.getString(R.string.ring_status_alarm_muted)
    RingStatus.Kind.MISSED_RECENTLY -> res.getQuantityString(
        R.plurals.ring_status_missed_recently, summary.recentMissed, summary.recentMissed,
    )
    RingStatus.Kind.NO_ALARM -> res.getString(R.string.ring_status_no_alarm)
    RingStatus.Kind.READY -> res.getString(R.string.ring_status_ready)
}

@Composable
internal fun ringStatusLine(summary: RingStatus.Summary): String =
    ringStatusLine(LocalResources.current, summary)

/** 状態の点を赤にするか (#403)。このままでは鳴らないか、鳴らなかった状態だけ */
internal fun ringStatusWarns(kind: RingStatus.Kind): Boolean = when (kind) {
    RingStatus.Kind.MISSING_PERMISSION, RingStatus.Kind.ALL_MUTED,
    RingStatus.Kind.ALARM_MUTED, RingStatus.Kind.MISSED_RECENTLY,
    -> true
    RingStatus.Kind.NO_ALARM, RingStatus.Kind.READY -> false
}
