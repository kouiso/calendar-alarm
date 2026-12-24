package com.calendaralarm.data

import android.content.Context
import com.calendaralarm.data.SettingsRepository.Companion.toCsvIntList

/**
 * 鳴動に要る設定だけの写し。端末保護領域に置き、最初のロック解除の前に鳴る時に読む (#266)。
 * 設定そのものは移さない。連携したアカウントのメールアドレスと通知の規則を、解除の前に読める所へ出さないため。
 * 鳴動の経路 ([SettingsRepository.forRing]・[SettingsRepository.ringFlow]) が新しい欄を読むなら、[Fields] にも足す
 */
internal class RingSettingsSnapshot(context: Context) {
    private val prefs = DeviceStorage.deviceContext(context).getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    data class Fields(
        val defaultSnoozeMinutes: Int,
        val snoozePresets: List<Int>,
        val alarmVolumePercent: Int,
        val volumeCrescendo: Boolean,
        val vibrateWhileRinging: Boolean,
        val ringDurationSec: Int,
        val autoSnooze: Boolean,
        val autoSnoozeMax: Int,
        val muteAll: Boolean,
        val defaultSoundUri: String?,
        val forceFullScreen: Boolean,
        val largeButtons: Boolean,
        val themeId: String,
        val weatherOnAlarmScreen: Boolean,
        val weatherLocation: String,
        val ignoreDnd: Boolean,
        val confirmAfterStop: Boolean,
    ) {
        fun applyTo(base: SettingsRepository.Settings): SettingsRepository.Settings = base.copy(
            defaultSnoozeMinutes = defaultSnoozeMinutes,
            snoozePresets = snoozePresets,
            alarmVolumePercent = alarmVolumePercent,
            volumeCrescendo = volumeCrescendo,
            vibrateWhileRinging = vibrateWhileRinging,
            ringDurationSec = ringDurationSec,
            autoSnooze = autoSnooze,
            autoSnoozeMax = autoSnoozeMax,
            muteAll = muteAll,
            defaultSoundUri = defaultSoundUri,
            forceFullScreen = forceFullScreen,
            largeButtons = largeButtons,
            themeId = themeId,
            weatherOnAlarmScreen = weatherOnAlarmScreen,
            weatherLocation = weatherLocation,
            ignoreDnd = ignoreDnd,
            confirmAfterStop = confirmAfterStop,
        )

        companion object {
            fun of(s: SettingsRepository.Settings) = Fields(
                defaultSnoozeMinutes = s.defaultSnoozeMinutes,
                snoozePresets = s.snoozePresets,
                alarmVolumePercent = s.alarmVolumePercent,
                volumeCrescendo = s.volumeCrescendo,
                vibrateWhileRinging = s.vibrateWhileRinging,
                ringDurationSec = s.ringDurationSec,
                autoSnooze = s.autoSnooze,
                autoSnoozeMax = s.autoSnoozeMax,
                muteAll = s.muteAll,
                defaultSoundUri = s.defaultSoundUri,
                forceFullScreen = s.forceFullScreen,
                largeButtons = s.largeButtons,
                themeId = s.themeId,
                weatherOnAlarmScreen = s.weatherOnAlarmScreen,
                weatherLocation = s.weatherLocation,
                ignoreDnd = s.ignoreDnd,
                confirmAfterStop = s.confirmAfterStop,
            )
        }
    }

    /** 端末に書き終えるまで待つ。書けたら true */
    fun write(fields: Fields): Boolean = prefs.edit()
        .putInt(KEY_SNOOZE, fields.defaultSnoozeMinutes)
        .putString(KEY_PRESETS, fields.snoozePresets.joinToString(","))
        .putInt(KEY_VOLUME, fields.alarmVolumePercent)
        .putBoolean(KEY_CRESCENDO, fields.volumeCrescendo)
        .putBoolean(KEY_VIBRATE, fields.vibrateWhileRinging)
        .putInt(KEY_DURATION, fields.ringDurationSec)
        .putBoolean(KEY_AUTO_SNOOZE, fields.autoSnooze)
        .putInt(KEY_AUTO_SNOOZE_MAX, fields.autoSnoozeMax)
        .putBoolean(KEY_MUTE_ALL, fields.muteAll)
        // null を渡すとキーが消える
        .putString(KEY_SOUND, fields.defaultSoundUri)
        .putBoolean(KEY_FORCE_FSI, fields.forceFullScreen)
        .putBoolean(KEY_LARGE_BUTTONS, fields.largeButtons)
        .putString(KEY_THEME, fields.themeId)
        .putBoolean(KEY_WEATHER, fields.weatherOnAlarmScreen)
        .putString(KEY_WEATHER_LOCATION, fields.weatherLocation)
        .putBoolean(KEY_IGNORE_DND, fields.ignoreDnd)
        .putBoolean(KEY_CONFIRM, fields.confirmAfterStop)
        .commit()

    /** 写しを既定の設定に重ねて返す。写しが無ければ既定 */
    fun read(): SettingsRepository.Settings {
        val base = SettingsRepository.Settings()
        if (!prefs.contains(KEY_SNOOZE)) return base
        return Fields(
            defaultSnoozeMinutes = prefs.getInt(KEY_SNOOZE, base.defaultSnoozeMinutes),
            snoozePresets = prefs.getString(KEY_PRESETS, null).toCsvIntList().ifEmpty { base.snoozePresets },
            alarmVolumePercent = prefs.getInt(KEY_VOLUME, base.alarmVolumePercent),
            volumeCrescendo = prefs.getBoolean(KEY_CRESCENDO, base.volumeCrescendo),
            vibrateWhileRinging = prefs.getBoolean(KEY_VIBRATE, base.vibrateWhileRinging),
            ringDurationSec = prefs.getInt(KEY_DURATION, base.ringDurationSec),
            autoSnooze = prefs.getBoolean(KEY_AUTO_SNOOZE, base.autoSnooze),
            autoSnoozeMax = prefs.getInt(KEY_AUTO_SNOOZE_MAX, base.autoSnoozeMax),
            muteAll = prefs.getBoolean(KEY_MUTE_ALL, base.muteAll),
            defaultSoundUri = prefs.getString(KEY_SOUND, null),
            forceFullScreen = prefs.getBoolean(KEY_FORCE_FSI, base.forceFullScreen),
            largeButtons = prefs.getBoolean(KEY_LARGE_BUTTONS, base.largeButtons),
            themeId = prefs.getString(KEY_THEME, null) ?: base.themeId,
            weatherOnAlarmScreen = prefs.getBoolean(KEY_WEATHER, base.weatherOnAlarmScreen),
            weatherLocation = prefs.getString(KEY_WEATHER_LOCATION, null) ?: base.weatherLocation,
            ignoreDnd = prefs.getBoolean(KEY_IGNORE_DND, base.ignoreDnd),
            confirmAfterStop = prefs.getBoolean(KEY_CONFIRM, base.confirmAfterStop),
        ).applyTo(base)
    }

    companion object {
        const val PREFS = "ring_settings"
        private const val KEY_SNOOZE = "default_snooze_minutes"
        private const val KEY_PRESETS = "snooze_presets"
        private const val KEY_VOLUME = "alarm_volume"
        private const val KEY_CRESCENDO = "volume_crescendo"
        private const val KEY_VIBRATE = "vibrate"
        private const val KEY_DURATION = "ring_duration_sec"
        private const val KEY_AUTO_SNOOZE = "auto_snooze"
        private const val KEY_AUTO_SNOOZE_MAX = "auto_snooze_max"
        private const val KEY_MUTE_ALL = "mute_all"
        private const val KEY_SOUND = "sound_uri"
        private const val KEY_FORCE_FSI = "force_fsi"
        private const val KEY_LARGE_BUTTONS = "large_buttons"
        private const val KEY_THEME = "theme_id"
        private const val KEY_WEATHER = "weather_on_alarm"
        private const val KEY_WEATHER_LOCATION = "weather_location"
        private const val KEY_IGNORE_DND = "ignore_dnd"
        private const val KEY_CONFIRM = "confirm_after_stop"
    }
}
