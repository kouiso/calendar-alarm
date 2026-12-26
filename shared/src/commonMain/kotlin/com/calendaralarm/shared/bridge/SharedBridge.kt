package com.calendaralarm.shared.bridge

import com.calendaralarm.shared.logic.AlarmExpander
import com.calendaralarm.shared.logic.AlarmPlanner
import com.calendaralarm.shared.logic.DiagnosticReport
import com.calendaralarm.shared.logic.OverrideCarry
import com.calendaralarm.shared.logic.ScheduleReconciler
import com.calendaralarm.shared.logic.SilenceReason
import com.calendaralarm.shared.model.AlarmInstance
import com.calendaralarm.shared.model.AlarmKind
import com.calendaralarm.shared.model.AlarmRule
import com.calendaralarm.shared.model.CalendarEvent
import com.calendaralarm.shared.model.EventAction
import com.calendaralarm.shared.model.EventOverride
import com.calendaralarm.shared.model.EventTypeFilter
import com.calendaralarm.shared.model.InviteFilter
import com.calendaralarm.shared.model.StandaloneAlarm
import com.calendaralarm.shared.model.TitleCodeSettings
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * iOS (Swift) から共有ドメインを呼ぶための JSON ブリッジ。
 * Kotlin/Native の ObjC エクスポートでは kotlinx 型・Map/List の受け渡しが煩雑なため、
 * 出入力をすべて JSON 文字列に揃えて primitive のみの境界にする。
 */
object SharedBridge {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    // ---- expand ----

    @Serializable
    data class ExpandRequest(
        val events: List<CalendarEvent> = emptyList(),
        val standalone: List<StandaloneAlarm> = emptyList(),
        val calendarRules: Map<String, AlarmRule> = emptyMap(),
        val overrides: Map<String, EventOverride> = emptyMap(),
        val disabledCalendarIds: Set<String> = emptySet(),
        val nowMillis: Long,
        val horizonMillis: Long,
        val zoneId: String,
        /** グローバル設定の「N分前」。calendar_prefs が無いカレンダーの既定。 */
        val defaultMinutesBefore: Int = 0,
        /** グローバル既定の開始時アクション。 */
        val defaultStartAction: EventAction = EventAction.ALARM,
        /** グローバル既定のリマインダーアクション。 */
        val defaultReminderAction: EventAction = EventAction.ALARM,
        /** 展開されたイベントインスタンスに載せるスヌーズ既定 (分)。 */
        val defaultSnoozeMinutes: Int = 10,
        /** 単発アラームの展開日数。 */
        val standaloneDays: Int = 14,
        /** タイトルコード設定 (always/never + 適用スコープ)。 */
        val titleCodes: TitleCodeSettings = TitleCodeSettings(),
        /** 招待予定フィルタ。 */
        val inviteFilter: InviteFilter = InviteFilter(),
        /** イベント種別フィルタ。 */
        val eventTypeFilter: EventTypeFilter = EventTypeFilter(),
        /** 予定側リマインダーを展開に含めるか。 */
        val importEventReminders: Boolean = false,
        /** 一括ミュート: ALARM 鳴動を全て抑止 (NOTIFYとタイマーは残す)。 */
        val muteAll: Boolean = false,
        /** 全イベント共通の追加リマインダー (分リスト, #143)。 */
        val commonExtraOffsets: List<Int> = emptyList(),
        /** 「カレンダーの通知どおり」(#482)。アプリの「何分前」は使わず、カレンダーの通知の時刻にだけ鳴らす */
        val followCalendarReminders: Boolean = false,
        /**
         * カレンダーかアカウントで「何分前」を選んだカレンダー。[followCalendarReminders] でも、これらは選んだ時刻で鳴らす。
         * iOS の保存形式 (AlarmRuleDTO) に欄を足すと前の版の保存ファイルを読めなくなるため、ルールとは別に渡す
         */
        val appOffsetCalendarIds: Set<String> = emptySet(),
    )

    @Serializable
    data class ExpandResult(
        val instances: List<AlarmInstance>,
    )

    /**
     * イベント + 単発アラームを AlarmInstance に展開する。
     * Android 側 (AlarmRepository.resync) と同じ規則:
     * - 単発/曜日アラームは [standaloneDays] 日分
     * - イベントはカレンダールールと個別上書きを適用
     * - イベント由来インスタンスの snoozeMinutes はグローバル既定で上書き
     */
    fun expand(requestJson: String): String {
        val req = json.decodeFromString(ExpandRequest.serializer(), requestJson)
        val now = Instant.fromEpochMilliseconds(req.nowMillis)
        val horizon = Instant.fromEpochMilliseconds(req.horizonMillis)
        val zone = TimeZone.of(req.zoneId)

        val desired = mutableListOf<AlarmInstance>()
        desired += req.standalone.flatMap {
            AlarmExpander.expandStandalone(it, now = now, days = req.standaloneDays, zone = zone)
        }
        val expanded = AlarmExpander.expandEvents(
            events = req.events,
            calendarRules = calendarRules(req),
            overrides = req.overrides,
            disabledCalendarIds = req.disabledCalendarIds,
            now = now,
            horizon = horizon,
            zone = zone,
            defaultRule = defaultRule(req),
            titleCodes = req.titleCodes,
            inviteFilter = req.inviteFilter,
            eventTypeFilter = req.eventTypeFilter,
            importEventReminders = req.importEventReminders,
            // MINUTES_DEFAULT (-1) の解決値。EventKit の relativeOffset は負値を出さないので
            // 実質は Android 専用だが、同じ既定値を渡しておく (#382)
            defaultReminderMinutes = req.defaultMinutesBefore,
            muteAll = req.muteAll,
            commonExtraOffsets = req.commonExtraOffsets,
        )
        desired += expanded.map { it.copy(snoozeMinutes = req.defaultSnoozeMinutes) }
        // 一括ミュート: イベント側は expandEvents 内で ALARM を落としている。
        // 単発アラームは全て ALARM 鳴動なのでここでまとめて除外 (タイマーは別経路で残る)。
        if (req.muteAll) desired.removeAll { it.kind == AlarmKind.STANDALONE }
        return json.encodeToString(ExpandResult.serializer(), ExpandResult(desired))
    }

    /** 「カレンダーの通知どおり」を、何分前を選んでいないカレンダーのルールへ当てはめる (#482) */
    private fun calendarRules(req: ExpandRequest): Map<String, AlarmRule> =
        req.calendarRules.mapValues { (id, rule) ->
            rule.copy(followCalendarReminders = req.followCalendarReminders && id !in req.appOffsetCalendarIds)
        }

    /** ルールの無いカレンダーに効く既定のルール。展開と鳴る時刻の表示で同じ物を使う */
    private fun defaultRule(req: ExpandRequest) = AlarmRule(
        minutesBefore = req.defaultMinutesBefore,
        startAction = req.defaultStartAction,
        reminderAction = req.defaultReminderAction,
        followCalendarReminders = req.followCalendarReminders,
    )

    // ---- ringTimes ----

    /** 予定一覧に出す、予定が鳴る時刻1つ (#482)。source は [AlarmExpander.RingSource] の名前 */
    @Serializable
    data class RingTime(
        val triggerAtMillis: Long,
        val minutesBefore: Int,
        val source: AlarmExpander.RingSource,
    )

    @Serializable
    data class RingTimesResult(
        /** 予定の instanceKey → 鳴る時刻 (時刻順)。鳴らない予定は入れない */
        val byInstanceKey: Map<String, List<RingTime>>,
    )

    /**
     * 予定ごとの「この予定が鳴る時刻」と出どころ (#482)。入力は [expand] と同じ [ExpandRequest]。
     * 展開と同じ規則で外れる予定 (カレンダーを切った・予定を鳴らさない・絞り込みで外れる・終日を鳴らさない) は入れない。
     * Android の予定一覧 (AlarmRepository.upcomingEvents の ringTimes) と同じく、窓 (過去・14日先) では切らない。
     * 失敗した時は [overdue] と同じく空文字を返す (Swift 側は decode が nil になる)
     */
    fun ringTimes(requestJson: String): String = runCatching {
        val req = json.decodeFromString(ExpandRequest.serializer(), requestJson)
        val zone = TimeZone.of(req.zoneId)
        val rules = calendarRules(req)
        val default = defaultRule(req)
        val out = mutableMapOf<String, List<RingTime>>()
        for (event in req.events) {
            if (event.calendarId in req.disabledCalendarIds) continue
            val rule = rules[event.calendarId] ?: default
            val override = req.overrides[event.instanceKey]
            if (!rule.enabled || override?.action == EventAction.MUTE) continue
            if (!AlarmExpander.passesEventFilters(event, override, req.inviteFilter, req.eventTypeFilter)) continue
            val plan = AlarmExpander.planRings(
                event, rule, override, req.titleCodes, req.commonExtraOffsets,
                req.importEventReminders, req.defaultMinutesBefore, zone,
            ) ?: continue
            val times = AlarmExpander.ringTimes(plan, req.muteAll)
            if (times.isNotEmpty()) {
                out[event.instanceKey] = times.map { RingTime(it.triggerAtMillis, it.minutesBefore, it.source) }
            }
        }
        json.encodeToString(RingTimesResult.serializer(), RingTimesResult(out))
    }.getOrDefault("")

    // ---- eventFilters ----

    @Serializable
    data class FilterRequest(
        val events: List<CalendarEvent> = emptyList(),
        val overrides: Map<String, EventOverride> = emptyMap(),
        val inviteFilter: InviteFilter = InviteFilter(),
        val eventTypeFilter: EventTypeFilter = EventTypeFilter(),
    )

    @Serializable
    data class FilterResult(
        /** 絞り込みで外れる予定の instanceKey → 理由。通る予定は入れない */
        val blocked: Map<String, SilenceReason>,
        /** 予定ごとの指定が無ければ外れる予定の instanceKey */
        val blockedWithoutOverride: Set<String>,
    )

    /**
     * 予定の一覧の絞り込み (#303)。判定は [expand] と同じ [AlarmExpander.filterReason]。
     * 失敗した時は [overdue] と同じく空文字を返す
     */
    fun eventFilters(requestJson: String): String = runCatching {
        val req = json.decodeFromString(FilterRequest.serializer(), requestJson)
        fun reason(event: CalendarEvent, override: EventOverride?) =
            AlarmExpander.filterReason(event, override, req.inviteFilter, req.eventTypeFilter)
        val result = FilterResult(
            blocked = buildMap {
                for (event in req.events) {
                    reason(event, req.overrides[event.instanceKey])?.let { put(event.instanceKey, it) }
                }
            },
            blockedWithoutOverride = req.events.filter { reason(it, null) != null }.map { it.instanceKey }.toSet(),
        )
        json.encodeToString(FilterResult.serializer(), result)
    }.getOrDefault("")

    // ---- plan ----

    @Serializable
    data class PlanRequest(
        val desired: List<AlarmInstance>,
        /** 現行予約: instanceId -> triggerAtMillis (PENDING のみ)。 */
        val scheduled: Map<String, Long> = emptyMap(),
        val nowMillis: Long,
    )

    @Serializable
    data class PlanResult(
        val toSchedule: List<AlarmInstance>,
        val toCancel: List<String>,
        val toFireNow: List<AlarmInstance>,
    )

    fun plan(requestJson: String): String {
        val req = json.decodeFromString(PlanRequest.serializer(), requestJson)
        val p = AlarmPlanner.plan(
            scheduled = req.scheduled,
            desired = req.desired,
            now = Instant.fromEpochMilliseconds(req.nowMillis),
        )
        return json.encodeToString(
            PlanResult.serializer(),
            PlanResult(p.toSchedule, p.toCancel, p.toFireNow),
        )
    }

    // ---- carryOverrides ----

    @Serializable
    data class CarryRequest(
        val overrides: Map<String, EventOverride> = emptyMap(),
        val events: List<CalendarEvent> = emptyList(),
        val nowMillis: Long,
        val keepPastMillis: Long,
        val fromMillis: Long,
        val untilMillis: Long,
        val recurringSeries: Set<String> = emptySet(),
    )

    @Serializable
    data class CarryResult(
        val overrides: Map<String, EventOverride>,
        val moved: Map<String, String>,
        val dropped: Set<String>,
        /** TODO: 繰り返しの1回だけ動いた回の印を足したキー。OverrideCarry がまだ返さないので常に空 (#243) */
        val originAdded: Set<String> = emptySet(),
    )

    /**
     * NOTE: [OverrideCarry.reconcile] の入口 (#283)。カレンダーを読めた時だけ呼ぶ。
     * 失敗した時は [overdue] と同じく空文字を返す
     */
    fun carryOverrides(requestJson: String): String = runCatching {
        val req = json.decodeFromString(CarryRequest.serializer(), requestJson)
        val r = OverrideCarry.reconcile(
            req.overrides, req.events, req.nowMillis, req.keepPastMillis,
            fromMillis = req.fromMillis, untilMillis = req.untilMillis,
            recurringSeries = req.recurringSeries,
        )
        json.encodeToString(CarryResult.serializer(), CarryResult(r.overrides, r.moved, r.dropped))
    }.getOrDefault("")

    // ---- reconcile ----

    @Serializable
    data class OverdueRequest(val rows: List<ScheduleReconciler.Row>, val nowMillis: Long)

    @Serializable
    data class OverdueResult(val ids: List<String>)

    /**
     * 鳴動時刻が猶予より前の PENDING の id を返す (ScheduleReconciler.overdueIds)。
     * Kotlin の例外は @Throws が無いと Swift へ渡った所でアプリが落ちる (Kotlin/Native の決まり)。
     * 読めない JSON などの失敗は例外を外へ出さず、空文字を返す (Swift 側は decode が nil になる)
     */
    fun overdue(requestJson: String): String = runCatching {
        val req = json.decodeFromString(OverdueRequest.serializer(), requestJson)
        json.encodeToString(
            OverdueResult.serializer(),
            OverdueResult(ScheduleReconciler.overdueIds(req.rows, req.nowMillis)),
        )
    }.getOrDefault("")

    /**
     * 入力は ScheduleReconciler.Input、出力は ScheduleReconciler.Decision の JSON。
     * 失敗した時は [overdue] と同じく空文字を返す
     */
    fun reconcile(requestJson: String): String = runCatching {
        json.encodeToString(
            ScheduleReconciler.Decision.serializer(),
            ScheduleReconciler.reconcile(json.decodeFromString(ScheduleReconciler.Input.serializer(), requestJson)),
        )
    }.getOrDefault("")

    /**
     * 診断の記録の共有文字を作る (#286)。出力は平文なので JSON に包まず、そのまま返す。
     * JSON の読み違いや例外は Swift へ渡ると落ちるため、[overdue] と同じく空文字で返す
     */
    fun diagnosticReport(requestJson: String): String = runCatching {
        DiagnosticReport.build(json.decodeFromString(DiagnosticReport.Input.serializer(), requestJson))
    }.getOrDefault("")
}
