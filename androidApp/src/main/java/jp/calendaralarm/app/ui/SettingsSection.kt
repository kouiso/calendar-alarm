package jp.calendaralarm.app.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import jp.calendaralarm.app.R
import jp.calendaralarm.app.data.AlarmRepository
import jp.calendaralarm.app.data.SettingsRepository
import jp.calendaralarm.app.shared.model.EventAction
import jp.calendaralarm.app.shared.model.InviteFilter
import jp.calendaralarm.app.shared.model.InviteStatus
import jp.calendaralarm.app.ui.theme.AppPalette
import jp.calendaralarm.app.ui.theme.NightDivider
import jp.calendaralarm.app.ui.theme.NightListCard
import jp.calendaralarm.app.ui.theme.NightTopBar
import jp.calendaralarm.app.ui.theme.NightType

/** 設定のトップに並べる入口 (板 ⑤ の列1, #211)。並びは宣言の順 */
enum class SettingsSection(val key: String, @StringRes val titleRes: Int) {
    RING_TIMES("ring_times", R.string.settings_ring_time_title),
    RING_ACTIONS("ring_actions", R.string.settings_section_ring_actions),
    RING_TARGETS("ring_targets", R.string.settings_section_ring_targets),
    CALENDARS("calendars", R.string.settings_section_calendars),
    SNOOZE("snooze", R.string.settings_section_snooze),
    SOUND("sound", R.string.settings_section_sound),
    APPEARANCE("appearance", R.string.settings_section_appearance),
    NOTIFICATION_ALARM("notification_alarm", R.string.rules_title),
    ;

    val route: String get() = "settings/$key"

    companion object {
        const val ROUTE_PATTERN = "settings/{section}"
        fun fromKey(key: String?): SettingsSection? = entries.firstOrNull { it.key == key }
    }
}

internal enum class InviteSummary { ACCEPTED_ONLY, ALL, NONE, SOME }

internal fun inviteSummary(filter: InviteFilter): InviteSummary {
    val ringing = InviteStatus.entries.filter(filter::allows)
    return when {
        ringing.isEmpty() -> InviteSummary.NONE
        ringing == listOf(InviteStatus.ACCEPTED) -> InviteSummary.ACCEPTED_ONLY
        ringing.size == InviteStatus.entries.size -> InviteSummary.ALL
        else -> InviteSummary.SOME
    }
}

/** 入口に出す今の値。[accountCount] はアカウントのまとまりの数 */
@Composable
internal fun settingsSectionSummary(
    section: SettingsSection,
    prefs: SettingsRepository.Settings,
    accountCount: Int,
): String = when (section) {
    SettingsSection.RING_TIMES ->
        if (prefs.followCalendarReminders) {
            stringResource(R.string.settings_ring_timing_follow_calendar)
        } else {
            leadLabel(prefs.defaultMinutesBefore)
        }
    SettingsSection.RING_ACTIONS -> stringResource(
        when (prefs.defaultStartAction) {
            EventAction.ALARM -> R.string.action_alarm
            EventAction.NOTIFY -> R.string.action_notify
            EventAction.MUTE -> R.string.action_mute
        },
    )
    SettingsSection.RING_TARGETS -> stringResource(
        when (inviteSummary(prefs.inviteFilter)) {
            InviteSummary.ACCEPTED_ONLY -> R.string.settings_summary_invite_accepted_only
            InviteSummary.ALL -> R.string.settings_summary_invite_all
            InviteSummary.NONE -> R.string.settings_summary_invite_none
            InviteSummary.SOME -> R.string.settings_summary_invite_some
        },
    )
    SettingsSection.CALENDARS ->
        if (accountCount == 0) {
            stringResource(R.string.settings_summary_none)
        } else {
            pluralStringResource(R.plurals.settings_summary_accounts, accountCount, accountCount)
        }
    SettingsSection.SNOOZE -> stringResource(R.string.unit_minutes_value, prefs.defaultSnoozeMinutes)
    SettingsSection.SOUND -> stringResource(
        if (prefs.defaultSoundUri == null) R.string.settings_summary_sound_default else R.string.settings_summary_sound_custom,
    )
    SettingsSection.APPEARANCE -> AppPalette.byId(prefs.themeId.takeIf { it != "default" }).label
    SettingsSection.NOTIFICATION_ALARM -> stringResource(
        if (prefs.notificationAlarmEnabled) R.string.settings_summary_on else R.string.settings_summary_off,
    )
}

/** 入口の一覧。設定を読む前も入口は出し、今の値だけ空にする */
@Composable
internal fun SettingsEntriesCard(
    prefs: SettingsRepository.Settings?,
    accountCount: Int,
    onOpen: (SettingsSection) -> Unit,
) {
    NightListCard(Modifier.testTag(SETTINGS_ENTRIES_TAG)) {
        SettingsSection.entries.forEachIndexed { i, section ->
            if (i > 0) NightDivider()
            SettingsEntryRow(
                title = stringResource(section.titleRes),
                summary = prefs?.let { settingsSectionSummary(section, it, accountCount) }.orEmpty(),
                onClick = { onOpen(section) },
            )
        }
    }
}

internal const val SETTINGS_ENTRIES_TAG = "settings_entries"

/** 入口の1行。大きい文字で題と値が並びきらない時は、値を次の行へ送る */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsEntryRow(title: String, summary: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FlowRow(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title,
                style = NightType.rowTitle,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(end = 12.dp),
            )
            if (summary.isNotEmpty()) {
                Text(summary, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** 入口を押した先の画面 (#211) */
@Composable
internal fun SettingsSectionScreen(
    section: SettingsSection,
    repository: AlarmRepository,
    settings: SettingsRepository,
    onBack: () -> Unit,
    onOpenSection: (SettingsSection) -> Unit = {},
) {
    val prefs by settings.flow.collectAsState(initial = null)
    Column(Modifier.fillMaxSize()) {
        NightTopBar(stringResource(section.titleRes), onBack)
        LazyColumn(
            Modifier.fillMaxSize().testTag(SETTINGS_SECTION_LIST_TAG),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 32.dp),
        ) {
            item {
                if (section == SettingsSection.CALENDARS) {
                    // 設定を読む前もカレンダーの操作は使える
                    CalendarSettings(prefs, settings, repository)
                    return@item
                }
                val p = prefs ?: return@item
                when (section) {
                    SettingsSection.RING_TIMES -> RingTimesSettings(p, settings)
                    SettingsSection.RING_ACTIONS -> RingActionSettings(p, settings) { onOpenSection(SettingsSection.CALENDARS) }
                    SettingsSection.RING_TARGETS -> RingTargetSettings(p, settings, repository)
                    SettingsSection.CALENDARS -> Unit
                    SettingsSection.SNOOZE -> SnoozeSettings(p, settings)
                    SettingsSection.SOUND -> SoundSettings(p, settings)
                    SettingsSection.APPEARANCE -> AppearanceSettings(p, settings)
                    SettingsSection.NOTIFICATION_ALARM -> NotificationRulesCard(settings, p)
                }
            }
        }
    }
}

internal const val SETTINGS_SECTION_LIST_TAG = "settings_section_list"
