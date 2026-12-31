package jp.calendaralarm.app

import android.content.Context
import android.content.Intent
import jp.calendaralarm.app.ui.CheckState
import jp.calendaralarm.app.ui.TroubleshootChecks
import jp.calendaralarm.app.ui.TroubleshootItem

/** 板 p153.dc.html の列1・列2 と同じ8つの点検 (要対応は正確なアラーム、参考はバッテリー、ほかは OK) */
internal fun troubleshootBoardItems(context: Context): List<TroubleshootItem> {
    val board = mapOf(
        "calendar" to (R.string.trouble_calendar_ok to CheckState.OK),
        "notifications" to (R.string.trouble_notif_ok to CheckState.OK),
        "channel" to (R.string.trouble_channel_ok to CheckState.OK),
        "battery" to (R.string.trouble_battery_ng to CheckState.INFO),
        "background" to (R.string.trouble_bg_ok to CheckState.OK),
        "exact" to (R.string.trouble_exact_ng to CheckState.NG),
        "fullscreen" to (R.string.trouble_fsi_ok to CheckState.OK),
        "dnd" to (R.string.trouble_dnd_ok to CheckState.OK),
    )
    return TroubleshootChecks.collect(context, vibrate = true).mapNotNull { item ->
        board[item.key]?.let { (title, state) ->
            item.copy(state = state, title = context.getString(title), fix = Intent("x"))
        }
    }
}
