package com.calendaralarm.shared.logic

import com.calendaralarm.shared.model.AlarmInstance
import com.calendaralarm.shared.model.AlarmKind
import com.calendaralarm.shared.model.AlarmRule
import com.calendaralarm.shared.model.Availability
import com.calendaralarm.shared.model.CalendarEvent
import com.calendaralarm.shared.model.EventAction
import com.calendaralarm.shared.model.EventOverride
import com.calendaralarm.shared.model.EventTypeFilter
import com.calendaralarm.shared.model.InviteFilter
import com.calendaralarm.shared.model.RepeatMode
import com.calendaralarm.shared.model.StandaloneAlarm
import com.calendaralarm.shared.model.TitleCodeSettings
import com.calendaralarm.shared.model.resolveEventType
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * カレンダーイベント・単発アラーム → AlarmInstance への展開ロジック。
 * 鳴動タイミングの全判断はここに集約し、OS 側は展開結果をそのまま予約するだけにする。
 */
object AlarmExpander {

    /**
     * 過去の鳴動時刻をどれだけ遡って「未鳴動のまま残すか」。
     * この幅より古い未鳴動インスタンスは MISSED 扱いにして再鳴動させない。
     */
    val FIRE_GRACE: Duration = 60.minutes

    /**
     * イベント群を AlarmInstance に展開する。
     *
     * @param events プラットフォーム側で期間内に展開済みのイベント（繰り返し回を含む）
     * @param calendarRules カレンダー単位の鳴動ルール
     * @param overrides イベント単位の上書き（ミュート/分数）
     * @param disabledCalendarIds 無効化されたカレンダー
     * @param now 現在時刻
     * @param horizon 展開の上限時刻（now より後）
     * @param zone 終日イベントの鳴動時刻を解決するローカルゾーン
     */
    fun expandEvents(
        events: List<CalendarEvent>,
        calendarRules: Map<String, AlarmRule>,
        overrides: Map<String, EventOverride>,
        disabledCalendarIds: Set<String>,
        now: Instant,
        horizon: Instant,
        zone: TimeZone = TimeZone.currentSystemDefault(),
        // calendar_prefs 行が無いカレンダー用の既定ルール。
        // グローバル設定の「N分前」をここで効かせ、UI表示と実際の鳴動を一致させる。
        defaultRule: AlarmRule = AlarmRule(),
        titleCodes: TitleCodeSettings = TitleCodeSettings(),
        inviteFilter: InviteFilter = InviteFilter(),
        /** イベント種別ごとの鳴動ON/OFF (誕生日/不在/勤務場所/タスク/予定)。 */
        eventTypeFilter: EventTypeFilter = EventTypeFilter(),
        /** true のときイベントがカレンダーに持つリマインダーも鳴動対象にする。 */
        importEventReminders: Boolean = false,
        /** 予定側リマインダーの負値 (CalendarContract の MINUTES_DEFAULT=-1) を
         *  解決する既定の分数 (グローバル設定の「N分前」)。#382 で、既定の通知を
         *  終日の鳴動時刻基点にまとめるために、生値を見て基点を分ける必要があるため
         *  解決を展開側へ寄せた。iOS の EventKit は負値を返さないので実質 Android 用。 */
        defaultReminderMinutes: Int = 0,
        /** 元アプリの「一括ミュート」: ALARM 鳴動を全て抑止する。
         *  NOTIFY (通知のみ) は鳴動ではないので残す。 */
        muteAll: Boolean = false,
        /** 全イベント共通の追加リマインダー (開始何分前かの分数リスト, #143)。
         *  カレンダー既定の extraOffsets と併合して効く。予定個別の extraOffsets を
         *  指定したイベントはそれが全体を置き換える (個別設定の上書き, #160 引継)。
         *  triggerAtMillis が同じ鳴動は開始オフセット側を優先して重複させない。 */
        commonExtraOffsets: List<Int> = emptyList(),
    ): List<AlarmInstance> {
        val result = mutableListOf<AlarmInstance>()
        for (event in events) {
            if (event.calendarId in disabledCalendarIds) continue
            val rule = calendarRules[event.calendarId] ?: defaultRule
            val override = overrides[event.instanceKey]
            if (!rule.enabled || override?.action == EventAction.MUTE) continue
            if (!passesEventFilters(event, override, inviteFilter, eventTypeFilter)) continue
            val plan = planRings(
                event, rule, override, titleCodes, commonExtraOffsets,
                importEventReminders, defaultReminderMinutes, zone,
            ) ?: continue
            val title = event.title.ifBlank { "" }
            // triggerAt 重複を避けるため時刻単位で集約 (並びの先、開始オフセットを優先)
            val seenTriggers = mutableSetOf<Long>()
            for (ring in plan.rings) {
                if (ring.action == EventAction.MUTE) continue
                if (muteAll && ring.action == EventAction.ALARM) continue
                val triggerAt = Instant.fromEpochMilliseconds(ring.triggerAtMillis)
                if (!inWindow(triggerAt, now, horizon)) continue
                if (!seenTriggers.add(ring.triggerAtMillis)) continue
                result += AlarmInstance(
                    id = "ev:${event.instanceKey}:${ring.idMark}${ring.minutesBefore}",
                    triggerAtMillis = ring.triggerAtMillis,
                    title = title,
                    kind = AlarmKind.EVENT,
                    eventId = event.instanceKey,
                    minutesBefore = ring.minutesBefore,
                    eventStartMillis = plan.eventStartMillis,
                    delivery = ring.action,
                )
            }
        }
        return result
    }

    /** 鳴る時刻の出どころ (#482)。予定一覧で「どこから来た時刻か」を出すのに使う */
    enum class RingSource {
        /** アプリの「何分前」(全体・アカウント・カレンダー・予定ごとの指定) */
        APP_OFFSET,
        /** 追加リマインダー (全体共通・カレンダー既定・予定ごとの指定) */
        EXTRA_REMINDER,
        /** 予定に付いたカレンダーの通知 */
        CALENDAR_REMINDER,
        /** 「カレンダーの通知どおり」で、予定にカレンダーの通知が無いので開始時刻に鳴らす分 */
        START_WITHOUT_CALENDAR_REMINDER,
    }

    /** 1つの予定で鳴らす候補の1件。動作が MUTE の物や窓の外の物も含む (落とすのは使う側) */
    data class PlannedRing(
        val minutesBefore: Int,
        val triggerAtMillis: Long,
        val action: EventAction,
        val source: RingSource,
        /** 予約の id の印。鳴動時刻基点は "b"、終日の予定側通知の現地 0 時基点は "d" (#382) */
        val idMark: String,
    )

    /** 1つの予定の鳴る時刻の候補。[rings] の並びは同じ時刻を1回にまとめる時の優先順 (先が勝つ) */
    data class EventRingPlan(
        /** 終日なら鳴動時刻 (allDayMinutes) に倒した開始 */
        val eventStartMillis: Long,
        val rings: List<PlannedRing>,
    ) {
        /** 開始の動作で鳴らす時刻があるか。「カレンダーの通知どおり」で通知の付いた予定には無い */
        val hasStartTrigger: Boolean
            get() = rings.any { it.source == RingSource.APP_OFFSET || it.source == RingSource.START_WITHOUT_CALENDAR_REMINDER }
    }

    /**
     * この予定を「カレンダーの通知どおり」で鳴らすか (#482)。
     * ルールが follow で、予定ごとに「何分前」を選んでいない時だけ。予定ごとに選んだ時刻はアプリの時刻として鳴らす
     */
    fun followsCalendarReminders(rule: AlarmRule, override: EventOverride?): Boolean =
        rule.followCalendarReminders && override?.minutesBefore == null

    /**
     * 1つの予定で鳴らす時刻の候補を、出どころ付きで並べる。予約の展開 ([expandEvents]) と予定一覧の
     * 「何時に鳴るか」の表示が同じ規則を使うため、ここに集める。絞り込み (カレンダー・招待・種類) は見ない。
     * 終日の予定を鳴らさないカレンダーの終日の予定は null。
     *
     * 並び: アプリの「何分前」→ 追加リマインダー → カレンダーの通知 → (通知どおりで通知が無い時) 開始時刻。
     * 「カレンダーの通知どおり」の時はアプリの「何分前」を出さず、カレンダーの通知は取り込みの設定に関わらず使う。
     * カレンダーの通知が1件も無ければ開始時刻 (0 分前) に鳴らし、予定が黙って鳴らなくならないようにする。
     * 追加リマインダーは利用者が明示して足した時刻なので、通知どおりでも鳴らす
     */
    fun planRings(
        event: CalendarEvent,
        rule: AlarmRule,
        override: EventOverride?,
        titleCodes: TitleCodeSettings,
        commonExtraOffsets: List<Int>,
        importEventReminders: Boolean,
        defaultReminderMinutes: Int,
        zone: TimeZone,
    ): EventRingPlan? {
        // 終日イベントは startMillis が UTC 0時。深夜に鳴らさないため
        // イベント日のローカル allDayMinutes (既定9:00) に倒す。負数なら鳴らさない。
        // allDayDayStart: その日のローカル 0 時。終日の予定側リマインダーの基点にだけ使う (#382)
        var allDayDayStart: Instant? = null
        val eventStart = if (event.allDay) {
            if (allDaySuppressed(event, rule)) return null
            val day = Instant.fromEpochMilliseconds(event.startMillis)
                .toLocalDateTime(TimeZone.UTC).date
            allDayDayStart = LocalDateTime(day.year, day.month, day.dayOfMonth, 0, 0)
                .toInstant(zone)
            LocalDateTime(
                day.year, day.month, day.dayOfMonth,
                rule.allDayMinutes / 60, rule.allDayMinutes % 60,
            ).toInstant(zone).toEpochMilliseconds()
        } else {
            event.startMillis
        }
        val startInstant = Instant.fromEpochMilliseconds(eventStart)
        val follow = followsCalendarReminders(rule, override)
        val minutesBefore = override?.minutesBefore ?: rule.minutesBefore
        val extras = effectiveExtraOffsets(override?.extraOffsets, rule, commonExtraOffsets)
        val (startAction, reminderAction) = resolveActions(event, rule, override, titleCodes)
        val rings = mutableListOf<PlannedRing>()
        fun add(minutes: Int, action: EventAction, source: RingSource, anchor: Instant = startInstant, mark: String = "b") {
            rings += PlannedRing(
                minutesBefore = minutes,
                triggerAtMillis = (anchor - minutes.minutes).toEpochMilliseconds(),
                action = action,
                source = source,
                idMark = mark,
            )
        }
        if (!follow) add(minutesBefore, startAction, RingSource.APP_OFFSET)
        extras.sorted().forEach { add(it, reminderAction, RingSource.EXTRA_REMINDER) }
        // カレンダー側リマインダーの取り込み (アプリ追加分と同じ trigger は使う側で重複除外)
        var calendarCount = 0
        if (importEventReminders || follow) {
            event.calendarReminderMinutes.sorted().forEach { raw ->
                // 負値 (CalendarContract の MINUTES_DEFAULT=-1) はここで既定分数に解決する。
                // #382 で明示の通知と基点を分けるため、解決前の生値を見る必要がある
                val m = if (raw < 0) defaultReminderMinutes else raw
                // 解決後も負なら「開始N分後」を意味してしまうので防御的に捨てる
                if (m < 0) return@forEach
                calendarCount++
                // 終日の予定側通知で 0 分より大きい明示のものは、Google が「その日の現地 0 時の
                // 何分前」で持つため現地 0 時から数える (#382)。鳴動時刻 (allDayMinutes)
                // から引くと、540 分前 (前日15時) の通知が当日 0:00 に鳴ってしまう。
                // 0 分と既定値は「開始時・システム既定」なので鳴動時刻にまとめる
                // (0 時基点に倒すと真夜中の鳴動を新たに作る)。基点が違うので id の印も
                // ":b" とは別にする (同じ分数で別時刻の予約が id 衝突して消えるのを防ぐ)
                val dayStart = allDayDayStart
                if (dayStart != null && raw > 0) {
                    add(m, reminderAction, RingSource.CALENDAR_REMINDER, dayStart, "d")
                } else {
                    add(m, reminderAction, RingSource.CALENDAR_REMINDER)
                }
            }
        }
        // 通知どおりでカレンダーの通知が無い予定は開始時刻に鳴らす。id は今までの開始時と同じ "b0"
        // (設定を切り替えても同じ予約のまま残り、鳴り直しや取り消しが起きない)
        if (follow && calendarCount == 0) add(0, startAction, RingSource.START_WITHOUT_CALENDAR_REMINDER)
        return EventRingPlan(eventStart, rings)
    }

    /**
     * 予定一覧に出す「この予定が鳴る時刻」(#482)。[planRings] の候補から、展開と同じく鳴らさない動作 (MUTE と、
     * すべてミュート中のアラーム) を外し、同じ時刻を1回にまとめて時刻順に並べる。窓 (過去・14日先) では切らない
     */
    fun ringTimes(plan: EventRingPlan?, muteAll: Boolean): List<PlannedRing> {
        if (plan == null) return emptyList()
        val seen = mutableSetOf<Long>()
        return plan.rings
            .filter { it.action != EventAction.MUTE && !(muteAll && it.action == EventAction.ALARM) }
            .filter { seen.add(it.triggerAtMillis) }
            .sortedBy { it.triggerAtMillis }
    }

    /**
     * カレンダーの「終日の予定は鳴らさない」で外れる予定か。予定ごとの個別指定より強い
     * (展開が個別指定を見る前に外すため)。予定一覧のスイッチもこれで押せなくする
     */
    fun allDaySuppressed(event: CalendarEvent, rule: AlarmRule): Boolean =
        event.allDay && rule.allDayMinutes < 0

    /**
     * 予定の絞り込み (招待・種類・予定あり／なし) を通るか。予約の展開と予定一覧の表示が同じ判定を使う (#79)。
     * 判定の順番: 予定一つへの個別指定 → 招待 → 種類 → 予定あり／なし。
     * 個別に「アラーム」を選んだ予定は、絞り込みに関係なく通す (一つの予定への指定が最も具体的な意思表示のため)。
     */
    fun passesEventFilters(
        event: CalendarEvent,
        override: EventOverride?,
        inviteFilter: InviteFilter,
        eventTypeFilter: EventTypeFilter,
    ): Boolean =
        filterReason(event, override, inviteFilter, eventTypeFilter) == null

    /** [passesEventFilters] を通らない理由。通るなら null */
    fun filterReason(
        event: CalendarEvent,
        override: EventOverride?,
        inviteFilter: InviteFilter,
        eventTypeFilter: EventTypeFilter,
    ): SilenceReason? = when {
        override?.action == EventAction.MUTE -> SilenceReason.EVENT_OFF
        override?.action == EventAction.ALARM -> null
        !inviteFilter.allows(event.inviteStatus) -> SilenceReason.INVITE
        !eventTypeFilter.allows(resolveEventType(event)) -> SilenceReason.EVENT_TYPE
        event.availability == Availability.FREE && !eventTypeFilter.free -> SilenceReason.FREE_TIME
        else -> null
    }

    /**
     * 単発/曜日繰り返しアラームを [days] 日分展開する。
     * 例外日はスキップ、過去時刻はグレース幅だけ残す。
     */
    fun expandStandalone(
        alarm: StandaloneAlarm,
        now: Instant,
        days: Int = 14,
        zone: TimeZone = TimeZone.currentSystemDefault(),
    ): List<AlarmInstance> {
        if (!alarm.enabled) return emptyList()
        val mode = alarm.effectiveRepeatMode()
        return when (mode) {
            RepeatMode.ONCE, RepeatMode.WEEKLY -> expandWeeklyOrOnce(alarm, mode, now, days, zone)
            else -> expandInterval(alarm, mode, now, days, zone)
        }
    }

    /** 従来型: 日ループで曜日 (WEEKLY) または最初の1回 (ONCE) を拾う。 */
    private fun expandWeeklyOrOnce(
        alarm: StandaloneAlarm,
        mode: RepeatMode,
        now: Instant,
        days: Int,
        zone: TimeZone,
    ): List<AlarmInstance> {
        // WEEKLY なのに曜日が1つも選ばれていないと永遠に鳴らない。
        // 「毎週鳴らす意図に一番近いのは次の1回」として ONCE に倒す
        val effectiveMode = if (mode == RepeatMode.WEEKLY && alarm.daysOfWeek.isEmpty()) {
            RepeatMode.ONCE
        } else {
            mode
        }
        val nowLocal = now.toLocalDateTime(zone)
        val horizon = now + days.days
        val result = mutableListOf<AlarmInstance>()
        val today = nowLocal.date
        for (i in 0..days) {
            val date = today.plus(i, DateTimeUnit.DAY)
            if (date in alarm.exceptions) {
                if (effectiveMode == RepeatMode.ONCE) break // 単発: 例外日を超えても未来回は作らない
                continue
            }
            if (effectiveMode == RepeatMode.WEEKLY && date.dayOfWeek !in alarm.daysOfWeek) continue
            val triggerAt = triggerAt(alarm, date, zone) ?: continue
            if (!inWindow(triggerAt, now, horizon)) continue
            result += alarm.toInstance(date, triggerAt)
            if (effectiveMode == RepeatMode.ONCE) break
        }
        return result
    }

    /**
     * 周期型: 起点日から N日/N週/Nヶ月毎 (INTERVAL_*) または毎月同じ日 (MONTHLY) に展開。
     * 窓内に1回も無い場合でも「次の1回」を必ず出す (窓外の鳴動は消えないよう
     * スケジューラに渡す必要がある。例: 毎月15日で窓が14日の場合)。
     */
    private fun expandInterval(
        alarm: StandaloneAlarm,
        mode: RepeatMode,
        now: Instant,
        days: Int,
        zone: TimeZone,
    ): List<AlarmInstance> {
        val horizon = now + days.days
        val anchor = anchorDate(alarm, now, zone)
        val result = mutableListOf<AlarmInstance>()
        var date = firstOccurrenceOnOrAfter(alarm, mode, anchor, now.toLocalDateTime(zone).date)
        var guard = 0
        while (guard++ < 400) {
            if (date !in alarm.exceptions) {
                val triggerAt = triggerAt(alarm, date, zone)
                // グレース幅内の過去発生も残す (inWindow と同じ下限)。
                // 再起動直後の resync で周期アラームが無言 CANCEL されるのを防ぐ
                if (triggerAt != null && triggerAt > now - FIRE_GRACE) {
                    result += alarm.toInstance(date, triggerAt)
                    // 窓を超えた初回のみ emit して終わる (周期的に1件あれば十分)
                    if (triggerAt > horizon) break
                }
            }
            val next = nextOccurrence(mode, alarm.repeatInterval, anchor, date) ?: break
            if (next == date) break
            date = next
        }
        return result
    }

    private fun triggerAt(alarm: StandaloneAlarm, date: LocalDate, zone: TimeZone): Instant? =
        runCatching {
            LocalDateTime(date.year, date.month, date.dayOfMonth, alarm.hour, alarm.minute)
                .toInstant(zone)
        }.getOrNull()

    // id は sa:<アラームの id>:<日付>:<HHmm> (時と分は2桁ずつ0埋め)。時刻を入れるので、鳴って止めた後に
    // 今日の後の時刻へ変えると別の回になり、今日その時刻に鳴る (#278)。止めた時刻の回は同じ id のまま残る
    private fun StandaloneAlarm.toInstance(date: LocalDate, triggerAt: Instant) = AlarmInstance(
        id = "sa:$id:$date:${hour.toString().padStart(2, '0')}${minute.toString().padStart(2, '0')}",
        triggerAtMillis = triggerAt.toEpochMilliseconds(),
        title = label.ifBlank { "" },
        kind = AlarmKind.STANDALONE,
        standaloneAlarmId = id,
        snoozeMinutes = snoozeMinutes,
        soundUri = soundUri,
        muteUntilUnlock = muteUntilUnlock,
    )

    /** 起点日。未設定なら「今日」を使う (MONTHLY はこの日付の日が毎月の鳴動日)。 */
    private fun anchorDate(alarm: StandaloneAlarm, now: Instant, zone: TimeZone): LocalDate =
        alarm.repeatAnchorMillis?.let {
            Instant.fromEpochMilliseconds(it).toLocalDateTime(TimeZone.UTC).date
        } ?: now.toLocalDateTime(zone).date

    /** [base] 以降の最初の発生日。過去の起点は周期分だけ前倒しする。 */
    private fun firstOccurrenceOnOrAfter(
        alarm: StandaloneAlarm,
        mode: RepeatMode,
        anchor: LocalDate,
        base: LocalDate,
    ): LocalDate {
        var d = anchor
        var guard = 0
        while (d < base && guard++ < 500) {
            val n = nextOccurrence(mode, alarm.repeatInterval, anchor, d) ?: break
            if (n <= d) break
            d = n
        }
        return d
    }

    /** 1ステップ先の発生日。MONTHLY は月末に丸める (31日設定でも2月に鳴る)。 */
    private fun nextOccurrence(mode: RepeatMode, interval: Int, anchor: LocalDate, from: LocalDate): LocalDate? =
        runCatching {
            when (mode) {
                RepeatMode.MONTHLY ->
                    plusMonthsClamped(from.plus(1, DateTimeUnit.MONTH), anchor.dayOfMonth)
                RepeatMode.INTERVAL_DAYS -> from.plus(interval.coerceAtLeast(1), DateTimeUnit.DAY)
                RepeatMode.INTERVAL_WEEKS -> from.plus(interval.coerceAtLeast(1) * 7, DateTimeUnit.DAY)
                RepeatMode.INTERVAL_MONTHS ->
                    plusMonthsClamped(from.plus(interval.coerceAtLeast(1), DateTimeUnit.MONTH), anchor.dayOfMonth)
                else -> null
            }
        }.getOrNull()

    /** [month] の中で dayOfMonth に丸めた日 (月末越えは月末日)。 */
    private fun plusMonthsClamped(month: LocalDate, dayOfMonth: Int): LocalDate {
        val lastDay = when (month.monthNumber) {
            1, 3, 5, 7, 8, 10, 12 -> 31
            4, 6, 9, 11 -> 30
            else -> if (month.year % 4 == 0 && (month.year % 100 != 0 || month.year % 400 == 0)) 29 else 28
        }
        return LocalDate(month.year, month.monthNumber, minOf(dayOfMonth, lastDay))
    }

    /**
     * イベントの開始/リマインダーそれぞれの鳴動アクションを解決する。
     * 優先順位: 明示上書き > neverコード > alwaysコード > ルール既定。
     * never を always より優先する (抑止を破る方が危ない)。
     * アジェンダ表示側も同じ解決を使い、UIと実鳴動を一致させる。
     */
    fun resolveActions(
        event: CalendarEvent,
        rule: AlarmRule,
        override: EventOverride?,
        titleCodes: TitleCodeSettings,
    ): Pair<EventAction, EventAction> {
        val startAction = override?.action
            ?: when {
                titleCodes.applyToStart && titleCodes.neverMatch(event.title) -> EventAction.MUTE
                titleCodes.applyToStart && titleCodes.alwaysMatch(event.title) -> EventAction.ALARM
                else -> rule.startAction
            }
        val reminderAction = override?.action
            ?: when {
                titleCodes.applyToReminders && titleCodes.neverMatch(event.title) -> EventAction.MUTE
                titleCodes.applyToReminders && titleCodes.alwaysMatch(event.title) -> EventAction.ALARM
                else -> rule.reminderAction
            }
        return startAction to reminderAction
    }

    /**
     * 予定ごとの指定を外した時に、何も鳴らない状態か。一覧の行のスイッチを ON にする時の分かれ目:
     * 鳴る側に戻る (false) なら指定を外すだけでよく、カレンダーの既定の動作 (通知だけ等) をそのまま使える。
     * 鳴らない (true) 時だけ「アラーム」の指定を書く。指定を常に ALARM にすると、通知だけのカレンダーの予定が
     * 全画面のアラームに格上げされてしまう。
     * [hasReminderTriggers] は指定を外した後のリマインダー側の時刻の有無 (追加の何分前・取り込んだカレンダーの通知)。
     * [muteAll] が true の時は、すべてミュートで外れるアラームも鳴らない側に数える (通知は残る)。
     * 行のスイッチを押せるかの判定に使う: ON で戻る動作がミュートで外れるなら、押しても鳴らないので押せなくする。
     * [hasStartTrigger] は [EventRingPlan.hasStartTrigger]
     */
    fun silencedWithoutOverride(
        event: CalendarEvent,
        rule: AlarmRule,
        titleCodes: TitleCodeSettings,
        inviteFilter: InviteFilter,
        eventTypeFilter: EventTypeFilter,
        hasReminderTriggers: Boolean,
        muteAll: Boolean = false,
        hasStartTrigger: Boolean = true,
    ): Boolean {
        if (!passesEventFilters(event, null, inviteFilter, eventTypeFilter)) return true
        val (start, reminder) = resolveActions(event, rule, null, titleCodes)
        fun EventAction.silenced() = this == EventAction.MUTE || (muteAll && this == EventAction.ALARM)
        return (start.silenced() || !hasStartTrigger) && (reminder.silenced() || !hasReminderTriggers)
    }

    /**
     * 予定一覧で、この予定が鳴らない理由 (#315)。鳴るなら null。AgendaItem.muted と必ず一致する。
     * 2つ以上当てはまる時は [SilenceReason] の並びの強い方を返す。1〜7 は並びのとおり先に当たった物を返し、
     * 8〜10 は「1つ外すと鳴るか」で原因を切り分ける (すべてミュート → 題の言葉 → カレンダーの鳴らし方の順)。
     * 鳴る・鳴らないの判定は expandEvents・passesEventFilters・resolveActions と同じ
     */
    fun silenceReason(
        event: CalendarEvent,
        rule: AlarmRule,
        override: EventOverride?,
        titleCodes: TitleCodeSettings,
        inviteFilter: InviteFilter,
        eventTypeFilter: EventTypeFilter,
        hasReminderTriggers: Boolean,
        muteAll: Boolean,
        calendarOff: Boolean,
        accountOff: Boolean,
        hasStartTrigger: Boolean = true,
    ): SilenceReason? {
        if (calendarOff) return SilenceReason.CALENDAR_OFF
        if (accountOff) return SilenceReason.ACCOUNT_OFF
        if (allDaySuppressed(event, rule)) return SilenceReason.ALL_DAY_OFF
        filterReason(event, override, inviteFilter, eventTypeFilter)?.let { return it }
        // 何も鳴らないか。開始とリマインダーの動作は、それぞれの時刻がある時だけ鳴る
        fun silent(codes: TitleCodeSettings, mute: Boolean): Boolean {
            val (start, reminder) = resolveActions(event, rule, override, codes)
            fun EventAction.off() = this == EventAction.MUTE || (mute && this == EventAction.ALARM)
            return (start.off() || !hasStartTrigger) && (reminder.off() || !hasReminderTriggers)
        }
        if (!silent(titleCodes, muteAll)) return null
        // すべてミュートだけを外して鳴るなら、原因はすべてミュート
        if (muteAll && !silent(titleCodes, false)) return SilenceReason.MUTE_ALL
        // すべてミュートを外したまま、題の言葉の「鳴らさない」だけを空にして鳴るなら、原因は題の言葉。
        // 「鳴らす」の言葉は残す (鳴る側に上げた予定をカレンダーの既定へ戻して取り違えないため)
        if (!silent(titleCodes.copy(neverCodes = emptyList()), false)) return SilenceReason.TITLE_CODE
        return SilenceReason.CALENDAR_ACTION_OFF
    }

    /**
     * 予定に効く追加リマインダー (開始何分前のリスト, #143)。展開と予定一覧の表示で同じ規則を使う。
     * 予定個別の指定があればそれが全体を置き換える。無ければカレンダー既定と全イベント共通を併合する。
     */
    fun effectiveExtraOffsets(overrideExtras: List<Int>?, rule: AlarmRule, commonExtraOffsets: List<Int>): List<Int> =
        overrideExtras ?: (rule.extraOffsets + commonExtraOffsets).distinct()

    /** 予定側 (カレンダーの通知) のリマインダーの上限。Google カレンダーは 4 週前まで指定できる */
    const val MAX_EVENT_REMINDER_MINUTES = 4 * 7 * 24 * 60

    /**
     * 予定の取得を horizon より先へ伸ばす幅 (分, #143)。開始が horizon より後でも、
     * 「何分前」が大きいと鳴動が horizon 内に入る。設定で分かっている最大の前倒し分だけ伸ばす。
     * 展開の窓 (inWindow) は鳴動時刻で切るので、取得を伸ばしても予約の範囲は変わらない。
     */
    fun fetchLeadMinutes(
        rules: Collection<AlarmRule>,
        overrides: Collection<EventOverride>,
        commonExtraOffsets: List<Int>,
    ): Int {
        val all = commonExtraOffsets +
            rules.flatMap { it.extraOffsets + it.minutesBefore } +
            overrides.flatMap { o -> o.extraOffsets.orEmpty() + listOfNotNull(o.minutesBefore) }
        return all.maxOrNull()?.coerceAtLeast(0) ?: 0
    }

    /** 指定時刻が「今すぐ鳴らすべき／未来に予約すべき」窓に入るか。 */
    fun inWindow(triggerAt: Instant, now: Instant, horizon: Instant): Boolean {
        if (triggerAt > horizon) return false
        // 過去: グレース幅内なら即時鳴動させるため残す。それより古いものは捨てる
        return triggerAt > now - FIRE_GRACE
    }

    /** タイマー用の単発インスタンスを作る。 */
    fun timerInstance(durationMillis: Long, now: Instant, label: String = ""): AlarmInstance =
        AlarmInstance(
            id = "tm:${now.toEpochMilliseconds()}",
            triggerAtMillis = now.toEpochMilliseconds() + durationMillis,
            title = label,
            kind = AlarmKind.TIMER,
        )

    private val Int.days: Duration get() = Duration.parse("${this}d")
}
