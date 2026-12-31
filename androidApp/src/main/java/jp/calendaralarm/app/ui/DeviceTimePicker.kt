package jp.calendaralarm.app.ui

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.platform.LocalContext

/** 端末の12/24時間の設定に従う時計。開いたまま設定が変わっても、選んだ時刻は [state] に残る (#293) */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DeviceTimePicker(state: TimePickerState) {
    val is24Hour = DateTimeText.is24Hour(LocalContext.current)
    // WHY: is24hour は Compose が見張らず、書き換えるだけでは時計が描き直されないので、部品ごと作り直す
    key(is24Hour) {
        state.is24hour = is24Hour
        TimePicker(state = state)
    }
}
