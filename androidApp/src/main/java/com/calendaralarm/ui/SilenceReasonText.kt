package com.calendaralarm.ui

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.calendaralarm.R
import com.calendaralarm.shared.logic.SilenceReason

/** 鳴らない行の下の段に出す文言 (#315)。null の種類は行に出さない */
internal fun silenceReasonLine(res: Resources, reason: SilenceReason): String? = when (reason) {
    SilenceReason.CALENDAR_OFF -> res.getString(R.string.silence_reason_calendar_off)
    SilenceReason.ACCOUNT_OFF -> res.getString(R.string.silence_reason_account_off)
    SilenceReason.ALL_DAY_OFF -> res.getString(R.string.silence_reason_all_day_off)
    SilenceReason.EVENT_OFF -> res.getString(R.string.silence_reason_event_off)
    SilenceReason.INVITE -> res.getString(R.string.silence_reason_invite)
    SilenceReason.EVENT_TYPE -> res.getString(R.string.silence_reason_event_type)
    SilenceReason.FREE_TIME -> res.getString(R.string.silence_reason_free_time)
    SilenceReason.TITLE_CODE -> res.getString(R.string.silence_reason_title_code)
    SilenceReason.CALENDAR_ACTION_OFF -> res.getString(R.string.silence_reason_calendar_action_off)
    // WHY: 画面の上の帯が同じ事を知らせる (#315 の持ち主の決定)
    SilenceReason.MUTE_ALL -> null
}

@Composable
internal fun silenceReasonLine(reason: SilenceReason): String? =
    silenceReasonLine(LocalContext.current.resources, reason)
