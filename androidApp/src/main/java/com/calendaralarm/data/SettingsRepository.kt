package com.calendaralarm.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import com.calendaralarm.CrashReporter.retryAfterRecording
import com.calendaralarm.R
import com.calendaralarm.shared.logic.SnoozePresetChoices
import com.calendaralarm.shared.logic.WeekCalendar
import com.calendaralarm.shared.model.EventAction
import com.calendaralarm.shared.model.InviteFilter
import com.calendaralarm.shared.model.EventType
import com.calendaralarm.shared.model.EventTypeFilter
import com.calendaralarm.shared.model.InviteStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

// テストから旧キーの残存を確かめるため internal にしている
internal val Context.settingsDataStore by preferencesDataStore(
    name = "settings",
    produceMigrations = { ctx ->
        listOf(
            InviteDefaultMigration { ctx.isUpgradeInstall() },
            FollowCalendarDefaultMigration { ctx.isFreshInstall() },
        )
    },
)

/** 前の版から更新して入った端末か (新しく入れた端末なら最初の導入と最後の更新が同じ時刻)。読めなければ更新扱い */
internal fun Context.isUpgradeInstall(): Boolean = runCatching {
    val info = packageManager.getPackageInfo(packageName, 0)
    info.firstInstallTime != info.lastUpdateTime
}.getOrDefault(true)

/**
 * この端末で初めて入れたばかりか (最初の導入と最後の更新が同じ時刻で、時刻が読める)。
 * [isUpgradeInstall] と違い、読めない時や時刻が 0 の時は「前から使っている」側に倒す。
 * 新しい既定を入れる側の判定なので、迷ったら今の動きを変えない方を選ぶ (#482)
 */
internal fun Context.isFreshInstall(): Boolean = runCatching {
    val info = packageManager.getPackageInfo(packageName, 0)
    info.firstInstallTime > 0 && info.firstInstallTime == info.lastUpdateTime
}.getOrDefault(false)

/**
 * 「カレンダーの通知どおり」(#482) を新しく入れた人だけの既定にする移行。
 * 保存キーが無い人は今までどおり (アプリの「何分前」とカレンダーの通知の両方) で鳴る。
 * 新しく入れたばかりで何も保存していない人にだけ ON を書く。前から使っている人の鳴り方は変えない。
 * 判定は一度だけ (印のキーを書く)。他の移行が書いた印のキーは「保存済み」に数えない
 */
internal class FollowCalendarDefaultMigration(private val isFresh: () -> Boolean) : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        currentData[SettingsRepository.KEY_FOLLOW_CALENDAR_MIGRATED] == null

    override suspend fun migrate(currentData: Preferences): Preferences =
        currentData.toMutablePreferences().apply {
            val saved = currentData.asMap().keys.any { it !in MARKER_KEYS }
            if (this[SettingsRepository.KEY_FOLLOW_CALENDAR] == null && !saved && isFresh()) {
                this[SettingsRepository.KEY_FOLLOW_CALENDAR] = true
            }
            this[SettingsRepository.KEY_FOLLOW_CALENDAR_MIGRATED] = true
        }.toPreferences()

    override suspend fun cleanUp() = Unit

    private companion object {
        /** 移行の印。利用者の設定ではないので「何か保存済み」に数えない */
        val MARKER_KEYS = setOf<Preferences.Key<*>>(
            SettingsRepository.KEY_INVITE_DEFAULT_MIGRATED,
            SettingsRepository.KEY_FOLLOW_CALENDAR_MIGRATED,
        )
    }
}

/**
 * 招待フィルタの既定を「承諾のみ」に変えた時 (#155) の、前から使っている人の扱い。
 * 保存キーが無い人は今まで「全部オン」(7) で鳴っていたので、更新しただけで未定・未回答の予定が
 * 黙って鳴らなくならないよう、7 を保存して今までの動きを残す。iOS も保存済みの設定はそのまま残る。
 * 前からの利用者は「何か保存済み」か「前の版から更新して入った」で見分ける (設定を一度も変えていない人もいるため)。
 * 新しく入れた人は保存せず、新しい既定 (承諾のみ) になる。判定は一度だけ (印のキーを書く)
 */
internal class InviteDefaultMigration(private val isUpgrade: () -> Boolean) : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        currentData[SettingsRepository.KEY_INVITE_DEFAULT_MIGRATED] == null

    override suspend fun migrate(currentData: Preferences): Preferences =
        currentData.toMutablePreferences().apply {
            // 設定を一度も変えていない前からの利用者は保存が空なので、空かどうかだけでは新しい人と区別できない。
            // アプリの更新で入ったかも見る
            val existingUser = currentData.asMap().isNotEmpty() || isUpgrade()
            if (this[SettingsRepository.KEY_INVITE_MASK] == null && existingUser) {
                this[SettingsRepository.KEY_INVITE_MASK] = SettingsRepository.LEGACY_INVITE_MASK
            }
            this[SettingsRepository.KEY_INVITE_DEFAULT_MIGRATED] = true
        }.toPreferences()

    override suspend fun cleanUp() = Unit
}

/** アプリ全体設定。DataStore Preferences で保持する。 */
class SettingsRepository(private val context: Context) {

    /** タイマープリセット。90秒のような分未満の長さも表せるよう秒で持つ。 */
    data class TimerPreset(val label: String, val seconds: Int) {
        val minutes: Int get() = seconds / 60
    }

    data class Settings(
        val defaultMinutesBefore: Int = 0,
        /** 「カレンダーの通知どおり」(#482)。true ならアプリの「何分前」は使わず、各予定のカレンダーの通知の時刻にだけ鳴らす。
         *  通知の無い予定は開始時刻に鳴る。保存キーが無い人は false (前から使っている人の鳴り方を変えない)。
         *  新しく入れた人には [FollowCalendarDefaultMigration] が true を書く */
        val followCalendarReminders: Boolean = false,
        val defaultSnoozeMinutes: Int = 10,
        val weatherEnabled: Boolean = true,
        val onboardingDone: Boolean = false,
        /** 既定の開始時アクション。 */
        val defaultStartAction: EventAction = EventAction.ALARM,
        /** 既定のリマインダーアクション。 */
        val defaultReminderAction: EventAction = EventAction.ALARM,
        /** 招待予定フィルタ。 */
        val inviteFilter: InviteFilter = InviteFilter(),
        val eventTypeFilter: EventTypeFilter = EventTypeFilter(),
        /** Googleカレンダー連携のアカウントメール (複数可, #74)。連携済みのアカウントごとに
         *  Calendar API の eventType を取りに行く。空ならタイトル判定にフォールバック。 */
        val googleAccountEmails: Set<String> = emptySet(),
        /** 連携したアカウントのうち、鍵が切れたか端末から消えた物。連携し直すか、読めたら外れる */
        val googleLinkBrokenEmails: Set<String> = emptySet(),
        /** アカウント単位の設定 (使う / 鳴らす / 何分前)。キーはカレンダーのアカウント名 (#74) */
        val accountSettings: Map<String, com.calendaralarm.shared.model.AccountSetting> = emptyMap(),
        /** 予定側リマインダーを鳴動対象にするか。既定は ON —
         *  このアプリは元カレンダー通知の「何分前」を正本として鳴らす仕様。 */
        val importEventReminders: Boolean = true,
        /** 全イベント共通の追加リマインダー (開始何分前かの分数リスト, #143)。 */
        val extraReminderOffsets: List<Int> = emptyList(),
        /** 鳴動画面のスヌーズプリセット (分)。 */
        val snoozePresets: List<Int> = SnoozePresetChoices.defaults,
        /** アラーム音量。0以下はシステムの音量に追従、1〜100はアプリ固定音量。 */
        val alarmVolumePercent: Int = 0,
        /** 徐々に音量を上げるか。 */
        val volumeCrescendo: Boolean = false,
        /** 鳴動中にバイブするか。 */
        val vibrateWhileRinging: Boolean = true,
        /** おやすみモード(DND)中でも鳴動通知を割り込ませるか。通知ポリシーへのアクセス許可が無いとOSが無視する。 */
        val ignoreDnd: Boolean = true,
        /** 予定のアラームを止めた直後に予定名と開始までの残りを出し、確認するまで少し後に鳴り直すか (#483)。
         *  慣れで無意識に止めてしまっても、もう一度気づけるようにする。既定 ON */
        val confirmAfterStop: Boolean = true,
        /** 鳴動の持続時間 (秒)。0=制限なし (従来どおり10分の安全上限で自動停止)。
         *  競合の Alarm Duration (5s〜infinite, #148) に対応。 */
        val ringDurationSec: Int = 0,
        /** 放置で自動スヌーズするか (競合の Auto-snooze, #145)。
         *  既定 OFF: ON にすると鳴動上限到達が「見逃し」ではなく既定分数の再鳴動になる
         *  挙動を黙って変えないため、利用者が明示して有効化する。 */
        val autoSnooze: Boolean = false,
        /** 自動スヌーズの回数上限 (2/3/4)。スヌーズ連鎖の snoozeSeq と比較する。 */
        val autoSnoozeMax: Int = 3,
        /** 一括ミュート: ALARM鳴動を全て止める (通知のみは残す)。 */
        val muteAll: Boolean = false,
        /** 既定の鳴動音 URI (カスタムMP3等)。null=システム既定。 */
        val defaultSoundUri: String? = null,
        /** 週番号を予定一覧に表示するか。 */
        val showWeekNumbers: Boolean = false,
        /** メイン画面に次の予定 (次のアラーム欄) を出すか。競合の Show upcoming event 相当。 */
        val showNextEvent: Boolean = true,
        /** 鳴動を常にフルスクリーン通知で出すか (競合の Force full-screen alarm, #153)。
         *  false ならヘッズアップ通知のみ。既定 true = 従来どおり常時FSI。 */
        val forceFullScreen: Boolean = true,
        /** 週の開始曜日 (1=月 … 7=日)。既定はこれまでの月表示と同じ日曜。 */
        val firstWeekday: Int = WeekCalendar.DEFAULT_FIRST_WEEKDAY,
        /** テーマ ID。 */
        val themeId: String = "default",
        /** 鳴動画面の停止UIを大ボタンにするか (競合の Large Button Mode, #154)。
         *  OFF=従来のスライド停止、ON=スヌーズと停止を同じ大きさの大ボタンにする（スヌーズ時間を選ぶ・チップは出さない）。 */
        val largeButtons: Boolean = false,
        /** カスタム背景画像 URI (鳴動画面/テーマ)。 */
        val backgroundImageUri: String? = null,
        /** 鳴動画面に天気を表示するか。 */
        val weatherOnAlarmScreen: Boolean = true,
        /** 予定一覧ヘッダーに現在の天気を出すか。 */
        val weatherHeaderEnabled: Boolean = true,
        /** 天気の地点 (地名)。空なら非表示にする (権限不要にするため現在地は取らない)。 */
        val weatherLocation: String = "",
        /** 停止後に次のアラームを表示するか。 */
        val showNextAlarmAfterDismiss: Boolean = false,
        /** タイマープリセット。 */
        val timerPresets: List<TimerPreset> = emptyList(),
        /** 通知アラーム (他アプリ通知→アラーム) の有効フラグ */
        val notificationAlarmEnabled: Boolean = false,
        /** 通知アラームのルール一覧 */
        val notificationRules: List<com.calendaralarm.shared.model.NotificationRuleSpec> = emptyList(),
    )

    val flow: Flow<Settings> = context.settingsDataStore.data.map { p ->
        Settings(
            defaultMinutesBefore = p[KEY_MINUTES] ?: 0,
            followCalendarReminders = p[KEY_FOLLOW_CALENDAR] ?: false,
            defaultSnoozeMinutes = p[KEY_SNOOZE] ?: 10,
            weatherEnabled = p[KEY_WEATHER] ?: true,
            onboardingDone = p[KEY_ONBOARDED] ?: false,
            defaultStartAction = p[KEY_DEF_START_ACTION]
                ?.let { runCatching { EventAction.valueOf(it) }.getOrNull() } ?: EventAction.ALARM,
            defaultReminderAction = p[KEY_DEF_REM_ACTION]
                ?.let { runCatching { EventAction.valueOf(it) }.getOrNull() } ?: EventAction.ALARM,
            // キー未保存 (一度も触っていない) 人の既定は元アプリと同じ「承諾した招待のみ」(#155)。
            // 保存済みの選択はそのまま残る
            inviteFilter = InviteFilter(
                accepted = (p[KEY_INVITE_MASK] ?: DEFAULT_INVITE_MASK) and 1 != 0,
                tentative = (p[KEY_INVITE_MASK] ?: DEFAULT_INVITE_MASK) and 2 != 0,
                needsAction = (p[KEY_INVITE_MASK] ?: DEFAULT_INVITE_MASK) and 4 != 0,
                declined = (p[KEY_INVITE_MASK] ?: DEFAULT_INVITE_MASK) and 8 != 0,
            ),
            eventTypeFilter = eventTypeFilterOf(p),
            googleAccountEmails = googleAccountsOf(p),
            googleLinkBrokenEmails = googleLinkBrokenOf(p),
            accountSettings = accountSettingsOf(p),
            importEventReminders = p[KEY_IMPORT_REMINDERS] ?: true,
            extraReminderOffsets = p[KEY_COMMON_REMINDERS].toCsvIntList(),
            // WHY: キーがあって空なのは、全部外した人。既定に戻すと、外した選択肢が鳴動画面に出る (#217)
            snoozePresets = p[KEY_SNOOZE_PRESETS]?.toCsvIntList() ?: SnoozePresetChoices.defaults,
            alarmVolumePercent = p[KEY_ALARM_VOLUME] ?: 0,
            volumeCrescendo = p[KEY_VOL_CRESCENDO] ?: false,
            vibrateWhileRinging = p[KEY_VIBRATE] ?: true,
            ignoreDnd = p[KEY_IGNORE_DND] ?: true,
            confirmAfterStop = p[KEY_CONFIRM_AFTER_STOP] ?: true,
            // 鳴動持続時間 (#148)。負数は来ないはずだが、来ても「制限なし」と同じ扱いに倒す
            ringDurationSec = (p[KEY_RING_DURATION] ?: 0).coerceAtLeast(0),
            autoSnooze = p[KEY_AUTO_SNOOZE] ?: false,
            // 自動スヌーズ上限 (#145) は競合の選択肢 2/3/4 に丸める。それ以外は既定3
            autoSnoozeMax = (p[KEY_AUTO_SNOOZE_MAX] ?: 3).coerceIn(2, 4),
            muteAll = p[KEY_MUTE_ALL] ?: false,
            defaultSoundUri = p[KEY_SOUND_URI],
            showWeekNumbers = p[KEY_WEEK_NUMBERS] ?: false,
            firstWeekday = WeekCalendar.normalize(p[KEY_FIRST_WEEKDAY] ?: WeekCalendar.DEFAULT_FIRST_WEEKDAY),
            // 競合の「Show upcoming event」相当 (#151)。既定は競合に合わせて表示
            showNextEvent = p[KEY_SHOW_NEXT_EVENT] ?: true,
            // 「フルスクリーンを強制」(#153)。既定ON=従来どおり常にFSIを付ける
            forceFullScreen = p[KEY_FORCE_FSI] ?: true,
            themeId = p[KEY_THEME_ID] ?: "default",
            largeButtons = p[KEY_LARGE_BUTTONS] ?: false,
            backgroundImageUri = p[KEY_BG_IMAGE_URI],
            weatherOnAlarmScreen = p[KEY_WEATHER_ALARM] ?: true,
            weatherHeaderEnabled = p[KEY_WEATHER_HEADER] ?: true,
            weatherLocation = p[KEY_WEATHER_LOCATION] ?: "",
            showNextAlarmAfterDismiss = p[KEY_NEXT_ALARM_MSG] ?: false,
            timerPresets = (p[KEY_TIMER_PRESETS]
                ?: defaultTimerPresets(context).joinToString(";") { "${it.label}|sec:${it.seconds}" })
                .split(';').mapNotNull { part ->
                    val (label, num) = part.split('|').let {
                        it.getOrNull(0) to it.getOrNull(1)
                    }
                    // 旧形式 `label|分` は分として、新形式 `label|sec:N` は秒として読む
                    label?.let { l ->
                        when {
                            num?.startsWith("sec:") == true ->
                                num.removePrefix("sec:").toIntOrNull()
                                    ?.let { s -> TimerPreset(l, s) }
                            else -> num?.toIntOrNull()?.let { m -> TimerPreset(l, m * 60) }
                        }
                    }
                }.ifEmpty { defaultTimerPresets(context) },
            notificationAlarmEnabled = p[KEY_NOTIF_ALARM] ?: false,
            notificationRules = runCatching {
                rulesJson.decodeFromString<List<com.calendaralarm.shared.model.NotificationRuleSpec>>(
                    p[KEY_NOTIF_RULES] ?: "[]",
                ).also { lastGoodRules = it }
            }.getOrElse {
                // 書き込み途中の壊れたJSONで全ルールが黙って消えるのを防ぐ。
                // 直前に読めた値を使い、無ければ空に倒す
                lastGoodRules ?: emptyList()
            },
        )
    }

    private val ringSnapshot by lazy { RingSettingsSnapshot(context) }

    /** 鳴動の経路用。ロック解除済みなら [flow] の今の値、最初のロック解除の前は写し (#266) */
    suspend fun forRing(): Settings =
        if (DeviceStorage.isUserUnlocked(context)) flow.first() else ringSnapshot.read()

    /** 鳴動画面用。ロック解除済みなら [flow] と同じ。最初のロック解除の前は写しを 1 回だけ流す */
    val ringFlow: Flow<Settings> = flow {
        if (DeviceStorage.isUserUnlocked(context)) emitAll(this@SettingsRepository.flow) else emit(ringSnapshot.read())
    }

    /** 鳴動に要る欄が変わるたびに写しを書く。最初の値も書く。読み取りに失敗したら記録して読み直す */
    fun watchRingSnapshot(scope: CoroutineScope): Job = scope.launch(Dispatchers.IO) {
        flow.map { RingSettingsSnapshot.Fields.of(it) }
            .distinctUntilChanged()
            .onEach { check(ringSnapshot.write(it)) { "ring settings snapshot was not written" } }
            .retryAfterRecording("SettingsRepository.watchRingSnapshot")
            .collect()
    }

    /** アプリの「何分前」を選ぶ。選んだら「カレンダーの通知どおり」は外す (同じ行の選択肢なので, #482) */
    suspend fun setDefaultMinutesBefore(v: Int) = edit {
        // WHY: 「通知どおり」の間は取り込みが OFF でも通知で鳴り、スイッチも入って見える。外した途端に通知が鳴らなくなるのを防ぐ (#207)
        if (it[KEY_FOLLOW_CALENDAR] == true) it[KEY_IMPORT_REMINDERS] = true
        it[KEY_MINUTES] = v
        it[KEY_FOLLOW_CALENDAR] = false
    }

    /** 「カレンダーの通知どおり」を選ぶ・外す (#482)。保存済みの「何分前」は残す (外した時に戻る) */
    suspend fun setFollowCalendarReminders(v: Boolean) = edit {
        it[KEY_FOLLOW_CALENDAR] = v
        // WHY: 「何分前」を選んだカレンダーは「通知どおり」でも取り込みの値を見る。OFF のまま残すと、スイッチは入って見えるのに通知で鳴らない (#207)
        if (v) it[KEY_IMPORT_REMINDERS] = true
    }

    /**
     * 設定の「カレンダーの通知に従う」(#207)。
     * WHY: 「カレンダーの通知どおり」は取り込みの保存値を見ないので、残すと切ってもカレンダーの通知で鳴る。
     * 入れ直しても「通知どおり」には戻さない。切っている間に見えていた「何分前」の札が、黙って外れるため
     */
    suspend fun setUseCalendarNotifications(v: Boolean) = edit {
        it[KEY_IMPORT_REMINDERS] = v
        if (!v) it[KEY_FOLLOW_CALENDAR] = false
    }

    suspend fun setDefaultSnoozeMinutes(v: Int) = edit { it[KEY_SNOOZE] = v }
    suspend fun setWeatherEnabled(v: Boolean) = edit { it[KEY_WEATHER] = v }
    suspend fun setOnboardingDone(v: Boolean) = edit { it[KEY_ONBOARDED] = v }
    suspend fun setDefaultStartAction(v: EventAction) = edit { it[KEY_DEF_START_ACTION] = v.name }
    suspend fun setDefaultReminderAction(v: EventAction) = edit { it[KEY_DEF_REM_ACTION] = v.name }
    suspend fun setInviteFilter(v: InviteFilter) = edit {
        it[KEY_INVITE_MASK] =
            (if (v.accepted) 1 else 0) +
                (if (v.tentative) 2 else 0) +
                (if (v.needsAction) 4 else 0) +
                (if (v.declined) 8 else 0)
    }
    suspend fun toggleInviteStatus(status: InviteStatus) = edit { p ->
        val bit = when (status) {
            InviteStatus.ACCEPTED -> 1
            InviteStatus.TENTATIVE -> 2
            InviteStatus.NEEDS_ACTION -> 4
            InviteStatus.DECLINED -> 8
        }
        // 未保存の人は表示と同じ既定 (承諾のみ) から反転する。7 から反転すると
        // 初回タップで触っていない「未回答」まで ON になる (#155)
        p[KEY_INVITE_MASK] = (p[KEY_INVITE_MASK] ?: DEFAULT_INVITE_MASK) xor bit
    }
    suspend fun toggleEventType(type: EventType) = edit { p ->
        val current = eventTypeFilterOf(p)
        // 一度でも触ったら保存キーを全部書き、以後は既定値の変更に影響されないようにする
        p[KEY_EVENT_TYPE_FOCUS] = if (type == EventType.FOCUS_TIME) !current.focusTime else current.focusTime
        p[KEY_RING_FREE] = current.free
        val bit = typeBit(type) ?: run {
            p[KEY_EVENT_TYPE_MASK] = maskOf(current)
            return@edit
        }
        p[KEY_EVENT_TYPE_MASK] = maskOf(current) xor bit
    }
    suspend fun setRingFree(v: Boolean) = edit { p ->
        val current = eventTypeFilterOf(p)
        p[KEY_EVENT_TYPE_MASK] = maskOf(current)
        p[KEY_EVENT_TYPE_FOCUS] = current.focusTime
        p[KEY_RING_FREE] = v
    }
    suspend fun setImportEventReminders(v: Boolean) = edit { it[KEY_IMPORT_REMINDERS] = v }

    /** 全イベント共通の追加リマインダー (分リスト, #143)。重複は展開側で弾く。 */
    suspend fun setExtraReminderOffsets(v: List<Int>) = edit {
        it[KEY_COMMON_REMINDERS] = v.sorted().distinct().joinToString(",")
    }
    /** WHY: 画面の一覧から引いて保存すると、続けて消した時に先に消した物が戻る。保存してある値から引く */
    suspend fun removeExtraReminderOffset(minutes: Int) = edit {
        it[KEY_COMMON_REMINDERS] = (it[KEY_COMMON_REMINDERS].toCsvIntList() - minutes).joinToString(",")
    }
    suspend fun setSnoozePresets(v: List<Int>) = edit { it[KEY_SNOOZE_PRESETS] = v.joinToString(",") }
    suspend fun setAlarmVolumePercent(v: Int) = edit { it[KEY_ALARM_VOLUME] = v }
    suspend fun setVolumeCrescendo(v: Boolean) = edit { it[KEY_VOL_CRESCENDO] = v }
    suspend fun setVibrateWhileRinging(v: Boolean) = edit { it[KEY_VIBRATE] = v }
    suspend fun setIgnoreDnd(v: Boolean) = edit { it[KEY_IGNORE_DND] = v }
    /** 止めた後の確認と鳴り直し (#483) */
    suspend fun setConfirmAfterStop(v: Boolean) = edit { it[KEY_CONFIRM_AFTER_STOP] = v }
    /** 鳴動持続時間 (秒)。0=制限なし (#148)。 */
    suspend fun setRingDurationSec(v: Int) = edit { it[KEY_RING_DURATION] = v.coerceAtLeast(0) }
    /** 放置で自動スヌーズするか (#145)。 */
    suspend fun setAutoSnooze(v: Boolean) = edit { it[KEY_AUTO_SNOOZE] = v }
    /** 自動スヌーズの回数上限 (2/3/4, #145)。 */
    suspend fun setAutoSnoozeMax(v: Int) = edit { it[KEY_AUTO_SNOOZE_MAX] = v.coerceIn(2, 4) }
    suspend fun setMuteAll(v: Boolean) = edit { it[KEY_MUTE_ALL] = v }

    /** Googleカレンダー連携のアカウントを足す。旧版の1アカウントのキーはここで新しいキーへ移す */
    suspend fun addGoogleAccount(email: String) = edit {
        if (email.isBlank()) return@edit
        val current = googleAccountsOf(it)
        // メールは大文字小文字を区別しない。解除と同じ比べ方にし、同じアカウントを2回連携しない
        val next = if (current.any { e -> e.equals(email, ignoreCase = true) }) current else current + email
        it[KEY_GOOGLE_ACCOUNTS] = next.sorted().joinToString(",")
        it.remove(KEY_GOOGLE_ACCOUNT)
        setGoogleLinkBroken(it, googleLinkBrokenOf(it).without(setOf(email)))
        it[KEY_GOOGLE_LINK_GENERATION] = (it[KEY_GOOGLE_LINK_GENERATION] ?: 0) + 1
    }

    /** 連携するたびに変わる番号。読み取りの前に控え、[updateGoogleLinkBroken] へ渡す */
    suspend fun googleLinkGeneration(): Int = context.settingsDataStore.data.first()[KEY_GOOGLE_LINK_GENERATION] ?: 0

    /** Googleカレンダー連携を1アカウントだけ外す (端末のアカウントは消さない) */
    suspend fun removeGoogleAccount(email: String) = edit {
        val next = googleAccountsOf(it).filterNot { e -> e.equals(email, ignoreCase = true) }
        if (next.isEmpty()) it.remove(KEY_GOOGLE_ACCOUNTS) else it[KEY_GOOGLE_ACCOUNTS] = next.sorted().joinToString(",")
        it.remove(KEY_GOOGLE_ACCOUNT)
        setGoogleLinkBroken(it, googleLinkBrokenOf(it).without(setOf(email)))
    }

    /** [broken] を切れた一覧に足し、[ok] を外す。どちらにも無いアドレスは前のまま */
    suspend fun updateGoogleLinkBroken(broken: Set<String>, ok: Set<String>, generation: Int) = edit {
        // WHY: 読み取りの間に連携し直されると、前の連携の結果で「切れた」に戻してしまう。連携の後は必ず読み直すので捨ててよい
        if ((it[KEY_GOOGLE_LINK_GENERATION] ?: 0) != generation) return@edit
        // WHY: 読み取りの間に連携を解除されると、もう無い連携が切れた一覧に残る
        val linked = googleAccountsOf(it)
        val added = broken.filter { e -> linked.any { l -> l.equals(e, ignoreCase = true) } }
        setGoogleLinkBroken(it, googleLinkBrokenOf(it).without(ok + added) + added)
    }

    private fun googleLinkBrokenOf(p: Preferences): Set<String> = p[KEY_GOOGLE_LINK_BROKEN].toCsvList().toSet()

    private fun setGoogleLinkBroken(p: androidx.datastore.preferences.core.MutablePreferences, emails: Set<String>) {
        if (emails.isEmpty()) p.remove(KEY_GOOGLE_LINK_BROKEN) else p[KEY_GOOGLE_LINK_BROKEN] = emails.sorted().joinToString(",")
    }

    private fun Set<String>.without(emails: Set<String>): Set<String> =
        filterNot { e -> emails.any { it.equals(e, ignoreCase = true) } }.toSet()

    /** アカウント単位の設定を1件書き換える (#74) */
    suspend fun setAccountSetting(accountName: String, setting: com.calendaralarm.shared.model.AccountSetting) = edit {
        val next = accountSettingsOf(it) + (accountName to setting)
        it[KEY_ACCOUNT_SETTINGS] = rulesJson.encodeToString(accountSettingsSerializer, next)
    }
    suspend fun setDefaultSoundUri(v: String?) = edit {
        if (v == null) it.remove(KEY_SOUND_URI) else it[KEY_SOUND_URI] = v
    }
    internal suspend fun selectDefaultSound(
        uri: Uri,
        grantReadPermission: (Uri) -> Unit = {
            context.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        },
    ): Boolean {
        if (runCatching { grantReadPermission(uri) }.isFailure) return false
        setDefaultSoundUri(uri.toString())
        return true
    }
    suspend fun setShowWeekNumbers(v: Boolean) = edit { it[KEY_WEEK_NUMBERS] = v }
    suspend fun setFirstWeekday(v: Int) = edit { it[KEY_FIRST_WEEKDAY] = v }

    /** メイン画面に次の予定欄を出すか (#151)。 */
    suspend fun setShowNextEvent(v: Boolean) = edit { it[KEY_SHOW_NEXT_EVENT] = v }

    /** 鳴動を常にフルスクリーン通知で出すか (#153)。 */
    suspend fun setForceFullScreen(v: Boolean) = edit { it[KEY_FORCE_FSI] = v }
    suspend fun setThemeId(v: String) = edit { it[KEY_THEME_ID] = v }
    /** 鳴動画面の停止UIを大ボタンにするか (#154)。 */
    suspend fun setLargeButtons(v: Boolean) = edit { it[KEY_LARGE_BUTTONS] = v }
    suspend fun setBackgroundImageUri(v: String?) = edit {
        if (v == null) it.remove(KEY_BG_IMAGE_URI) else it[KEY_BG_IMAGE_URI] = v
    }
    suspend fun setWeatherOnAlarmScreen(v: Boolean) = edit { it[KEY_WEATHER_ALARM] = v }
    suspend fun setWeatherHeaderEnabled(v: Boolean) = edit { it[KEY_WEATHER_HEADER] = v }
    suspend fun setWeatherLocation(v: String) = edit { it[KEY_WEATHER_LOCATION] = v.trim() }
    suspend fun setShowNextAlarmAfterDismiss(v: Boolean) = edit { it[KEY_NEXT_ALARM_MSG] = v }
    suspend fun setTimerPresets(v: List<TimerPreset>) = edit {
        // 旧版と同じキーで秒を保持。読み取り側は `sec:` 接頭辞で新形式と判別する
        it[KEY_TIMER_PRESETS] = v.joinToString(";") { p -> "${p.label}|sec:${p.seconds}" }
    }
    /** 消したタイトルコードの設定 (#203) に登録されていた言葉。知らせを閉じるまで残し、鳴らし方の判定には使わない */
    data class RemovedTitleWords(val ringing: List<String> = emptyList(), val silent: List<String> = emptyList()) {
        val isEmpty: Boolean get() = ringing.isEmpty() && silent.isEmpty()
    }

    val removedTitleWords: Flow<RemovedTitleWords> = context.settingsDataStore.data.map { p ->
        RemovedTitleWords(ringing = p[KEY_ALWAYS_CODES].toCsvList(), silent = p[KEY_NEVER_CODES].toCsvList())
    }.distinctUntilChanged()

    suspend fun clearRemovedTitleWords() = edit {
        it.remove(KEY_ALWAYS_CODES)
        it.remove(KEY_NEVER_CODES)
        it.remove(KEY_CODE_SCOPE)
    }

    /** 入力欄を廃止した旧版で保存されたキーを端末に残さない。 */
    suspend fun dropLegacyAiKey() = edit {
        it.remove(KEY_OPENROUTER_KEY)
        it.remove(KEY_OPENROUTER_MODEL)
    }
    suspend fun setNotificationAlarmEnabled(v: Boolean) = edit { it[KEY_NOTIF_ALARM] = v }
    suspend fun setNotificationRules(
        v: List<com.calendaralarm.shared.model.NotificationRuleSpec>,
    ) = edit {
        it[KEY_NOTIF_RULES] = rulesJson.encodeToString(
            kotlinx.serialization.builtins.ListSerializer(
                com.calendaralarm.shared.model.NotificationRuleSpec.serializer(),
            ),
            v,
        )
    }

    /** 連携アカウントの集合。新しいキーが無ければ旧版の1アカウントのキーを読む (移行前の端末) */
    private fun googleAccountsOf(p: androidx.datastore.preferences.core.Preferences): Set<String> =
        p[KEY_GOOGLE_ACCOUNTS]?.toCsvList()?.toSet()
            ?: setOfNotNull(p[KEY_GOOGLE_ACCOUNT]?.takeIf { it.isNotBlank() })

    /** 壊れた保存値は空として読む (設定画面とエンジンを落とさない) */
    private fun accountSettingsOf(p: androidx.datastore.preferences.core.Preferences) =
        p[KEY_ACCOUNT_SETTINGS]?.let {
            runCatching { rulesJson.decodeFromString(accountSettingsSerializer, it) }.getOrNull()
        } ?: emptyMap()

    private suspend fun edit(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        context.settingsDataStore.edit(block)
    }

    internal companion object {
        val KEY_MINUTES = intPreferencesKey("default_minutes_before")
        val KEY_FOLLOW_CALENDAR = booleanPreferencesKey("follow_calendar_reminders")
        val KEY_FOLLOW_CALENDAR_MIGRATED = booleanPreferencesKey("follow_calendar_default_migrated")
        val KEY_SNOOZE = intPreferencesKey("default_snooze_minutes")
        val KEY_WEATHER = booleanPreferencesKey("weather_enabled")
        val KEY_ONBOARDED = booleanPreferencesKey("onboarding_done")
        val KEY_DEF_START_ACTION = stringPreferencesKey("default_start_action")
        val KEY_DEF_REM_ACTION = stringPreferencesKey("default_reminder_action")
        val KEY_ALWAYS_CODES = stringPreferencesKey("title_always_codes")
        val KEY_NEVER_CODES = stringPreferencesKey("title_never_codes")
        val KEY_CODE_SCOPE = intPreferencesKey("title_code_scope")
        val KEY_INVITE_MASK = intPreferencesKey("invite_mask")
        /** 招待フィルタの既定 = 承諾のみ (bit 1)。読み出しとトグルで同じ値を使う (#155) */
        const val DEFAULT_INVITE_MASK = 1
        /** 既定を変える前の招待フィルタ (承諾・未定・未回答)。前から使っている人に残す (#155) */
        const val LEGACY_INVITE_MASK = 7
        val KEY_INVITE_DEFAULT_MIGRATED = booleanPreferencesKey("invite_default_migrated")
        val KEY_EVENT_TYPE_MASK = intPreferencesKey("event_type_mask")
        // サイレントモードと予定なしは、旧版の event_type_mask と別のキーにする (#79)
        val KEY_EVENT_TYPE_FOCUS = booleanPreferencesKey("event_type_focus_time")
        val KEY_RING_FREE = booleanPreferencesKey("ring_free_events")

        private fun typeBit(type: EventType): Int? = when (type) {
            EventType.BIRTHDAY -> 1
            EventType.ABSENCE -> 2
            EventType.WORKPLACE -> 4
            EventType.TASK -> 8
            EventType.EVENT -> 16
            EventType.FOCUS_TIME -> null
        }

        private fun maskOf(f: EventTypeFilter): Int =
            listOf(
                f.birthday to 1, f.absence to 2, f.workplace to 4, f.task to 8, f.event to 16,
            ).sumOf { (on, bit) -> if (on) bit else 0 }

        /**
         * 保存値から種類ごとの設定を作る (#79)。
         * 一度も触っていない人 (旧キーが無い) は新しい既定値。
         * 前から設定を変えていた人 (旧キーがある) はその選択を保つ。サイレントモードは旧版では「予定」扱いだったので、
         * 新しいキーが無ければ「予定」と同じ値にする。予定なしは旧版では常に鳴っていたので、無ければ鳴らす
         */
        internal fun eventTypeFilterOf(p: androidx.datastore.preferences.core.Preferences): EventTypeFilter {
            val defaults = EventTypeFilter()
            val mask = p[KEY_EVENT_TYPE_MASK] ?: return defaults.copy(
                focusTime = p[KEY_EVENT_TYPE_FOCUS] ?: defaults.focusTime,
                free = p[KEY_RING_FREE] ?: defaults.free,
            )
            val event = mask and 16 != 0
            return EventTypeFilter(
                birthday = mask and 1 != 0,
                absence = mask and 2 != 0,
                workplace = mask and 4 != 0,
                task = mask and 8 != 0,
                event = event,
                focusTime = p[KEY_EVENT_TYPE_FOCUS] ?: event,
                free = p[KEY_RING_FREE] ?: true,
            )
        }
        /** 旧版 (1アカウントだけ) の連携キー。読むだけで、書く時は [KEY_GOOGLE_ACCOUNTS] へ移す */
        val KEY_GOOGLE_ACCOUNT = stringPreferencesKey("google_account_email")
        val KEY_GOOGLE_ACCOUNTS = stringPreferencesKey("google_account_emails")
        val KEY_GOOGLE_LINK_BROKEN = stringPreferencesKey("google_link_broken_emails")
        val KEY_GOOGLE_LINK_GENERATION = intPreferencesKey("google_link_generation")
        val KEY_ACCOUNT_SETTINGS = stringPreferencesKey("account_settings")
        private val accountSettingsSerializer = kotlinx.serialization.builtins.MapSerializer(
            kotlinx.serialization.serializer<String>(),
            com.calendaralarm.shared.model.AccountSetting.serializer(),
        )
        val KEY_IMPORT_REMINDERS = booleanPreferencesKey("import_event_reminders")
        val KEY_COMMON_REMINDERS = stringPreferencesKey("common_extra_reminders")
        val KEY_SNOOZE_PRESETS = stringPreferencesKey("snooze_presets")
        val KEY_ALARM_VOLUME = intPreferencesKey("alarm_volume_percent")
        val KEY_VOL_CRESCENDO = booleanPreferencesKey("volume_crescendo")
        val KEY_VIBRATE = booleanPreferencesKey("vibrate_while_ringing")
        val KEY_IGNORE_DND = booleanPreferencesKey("ignore_dnd")
        val KEY_CONFIRM_AFTER_STOP = booleanPreferencesKey("confirm_after_stop")
        val KEY_RING_DURATION = intPreferencesKey("ring_duration_sec")
        val KEY_AUTO_SNOOZE = booleanPreferencesKey("auto_snooze")
        val KEY_AUTO_SNOOZE_MAX = intPreferencesKey("auto_snooze_max")
        val KEY_MUTE_ALL = booleanPreferencesKey("mute_all")
        val KEY_SOUND_URI = stringPreferencesKey("default_sound_uri")
        val KEY_WEEK_NUMBERS = booleanPreferencesKey("show_week_numbers")
        val KEY_FIRST_WEEKDAY = intPreferencesKey("first_weekday")
        val KEY_SHOW_NEXT_EVENT = booleanPreferencesKey("show_next_event")
        val KEY_FORCE_FSI = booleanPreferencesKey("force_full_screen")
        val KEY_THEME_ID = stringPreferencesKey("theme_id")
        val KEY_LARGE_BUTTONS = booleanPreferencesKey("large_buttons")
        val KEY_BG_IMAGE_URI = stringPreferencesKey("background_image_uri")
        val KEY_WEATHER_ALARM = booleanPreferencesKey("weather_on_alarm_screen")
        val KEY_WEATHER_HEADER = booleanPreferencesKey("weather_header_enabled")
        val KEY_WEATHER_LOCATION = stringPreferencesKey("weather_location")
        val KEY_NEXT_ALARM_MSG = booleanPreferencesKey("show_next_alarm_after_dismiss")
        val KEY_TIMER_PRESETS = stringPreferencesKey("timer_presets")
        val KEY_OPENROUTER_KEY = stringPreferencesKey("openrouter_api_key")
        val KEY_OPENROUTER_MODEL = stringPreferencesKey("openrouter_model")
        val KEY_NOTIF_ALARM = booleanPreferencesKey("notif_alarm_enabled")
        val KEY_NOTIF_RULES = stringPreferencesKey("notif_alarm_rules")

        private val rulesJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

        /** 直近で正常に decode できた通知ルール。壊れたJSON時の退避先。 */
        private var lastGoodRules: List<com.calendaralarm.shared.model.NotificationRuleSpec>? = null

        /**
         * 元アプリの定型タイマー (ゆで卵/パスタ/紅茶/ピザ/仮眠/集中/筋トレ休憩)。名前は文字リソースで、秒は固定。
         * 保存する形 (`label|sec:N`) は変えない。保存済みの名前はその人のデータとしてそのまま読む。
         */
        private val DEFAULT_TIMER_PRESET_SPECS: List<Pair<Int, Int>> = listOf(
            R.string.timer_default_boiled_egg to 5 * 60,
            R.string.timer_default_pasta to 9 * 60,
            R.string.timer_default_tea to 4 * 60,
            R.string.timer_default_pizza to 12 * 60,
            R.string.timer_default_nap to 20 * 60,
            R.string.timer_default_focus to 25 * 60,
            R.string.timer_default_workout_break to 90,
        )

        /** 何も保存されていない時の既定プリセット。名前は今の言語で解決する。 */
        fun defaultTimerPresets(context: Context): List<TimerPreset> =
            DEFAULT_TIMER_PRESET_SPECS.map { (nameRes, seconds) -> TimerPreset(context.getString(nameRes), seconds) }

        fun String?.toCsvList(): List<String> =
            this?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()

        fun String?.toCsvIntList(): List<Int> =
            toCsvList().mapNotNull { it.toIntOrNull() }
    }
}
