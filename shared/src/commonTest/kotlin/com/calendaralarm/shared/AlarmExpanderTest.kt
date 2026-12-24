package com.calendaralarm.shared

import com.calendaralarm.shared.logic.AlarmExpander
import com.calendaralarm.shared.logic.AlarmPlanner
import com.calendaralarm.shared.model.AlarmRule
import com.calendaralarm.shared.model.CalendarEvent
import com.calendaralarm.shared.model.EventAction
import com.calendaralarm.shared.model.EventOverride
import com.calendaralarm.shared.model.InviteFilter
import com.calendaralarm.shared.model.InviteStatus
import com.calendaralarm.shared.model.RepeatMode
import com.calendaralarm.shared.model.StandaloneAlarm
import com.calendaralarm.shared.model.TitleCodeSettings
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private val TZ = TimeZone.of("Asia/Tokyo")
private fun ldt(s: String) = LocalDateTime.parse(s).toInstant(TZ)

class AlarmExpanderTest {

    private val now: Instant = ldt("2026-10-05T08:00:00")
    private val horizon: Instant = ldt("2026-10-19T08:00:00")

    private fun event(
        id: String,
        calId: String = "c1",
        start: Instant,
        title: String = "会議",
    ) = CalendarEvent(
        id = id, calendarId = calId, title = title,
        startMillis = start.toEpochMilliseconds(),
        endMillis = start.toEpochMilliseconds() + 3_600_000,
        allDay = false,
    )

    @Test
    fun `題の無い予定は題を文字で埋めない`() {
        val out = AlarmExpander.expandEvents(
            events = listOf(
                event("blank", start = ldt("2026-10-06T10:00:00"), title = ""),
                event("spaces", start = ldt("2026-10-06T11:00:00"), title = "  "),
                event("titled", start = ldt("2026-10-06T12:00:00"), title = "会議"),
            ),
            calendarRules = mapOf("c1" to AlarmRule(minutesBefore = 0)),
            overrides = emptyMap(), disabledCalendarIds = emptySet(),
            now = now, horizon = horizon, zone = TZ,
        )
        assertEquals(listOf("", "", "会議"), out.map { it.title })
    }

    @Test
    fun `ラベルの無いアラームとタイマーは題を文字で埋めない`() {
        val alarm = StandaloneAlarm(id = 7, hour = 9, minute = 0, label = "")
        assertEquals("", AlarmExpander.expandStandalone(alarm, now = now, days = 14, zone = TZ).first().title)
        assertEquals("", AlarmExpander.timerInstance(60_000, now).title)
    }

    @Test
    fun `単発と繰り返しのアラームの id は日付と時刻を持つ`() {
        // 7:05 は now (8:00) の猶予 60 分の中なので、今日の回が先頭に出る
        val alarm = StandaloneAlarm(id = 7, hour = 7, minute = 5, daysOfWeek = DayOfWeek.entries.toSet())
        val out = AlarmExpander.expandStandalone(alarm, now = now, days = 14, zone = TZ)
        assertEquals("sa:7:2026-10-05:0705", out.first().id)
    }

    @Test
    fun `時刻を変えると同じ日でも id が変わる`() {
        val alarm = StandaloneAlarm(id = 7, hour = 7, minute = 5, daysOfWeek = DayOfWeek.entries.toSet())
        val before = AlarmExpander.expandStandalone(alarm, now = now, days = 14, zone = TZ)
        val after = AlarmExpander.expandStandalone(alarm.copy(hour = 21, minute = 0), now = now, days = 14, zone = TZ)
        assertEquals("sa:7:2026-10-05:0705", before.first().id)
        assertEquals("sa:7:2026-10-05:2100", after.first().id)
    }

    @Test
    fun `イベントが開始時刻ちょうどに展開される`() {
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"))
        val out = AlarmExpander.expandEvents(
            events = listOf(ev),
            calendarRules = mapOf("c1" to AlarmRule()),
            overrides = emptyMap(),
            disabledCalendarIds = emptySet(),
            now = now, horizon = horizon,
        )
        assertEquals(1, out.size)
        assertEquals(ldt("2026-10-05T10:00:00").toEpochMilliseconds(), out[0].triggerAtMillis)
    }

    @Test
    fun `X分前ルールが適用される`() {
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"))
        val out = AlarmExpander.expandEvents(
            listOf(ev),
            calendarRules = mapOf("c1" to AlarmRule(minutesBefore = 15)),
            overrides = emptyMap(), disabledCalendarIds = emptySet(),
            now = now, horizon = horizon,
        )
        assertEquals(ldt("2026-10-05T09:45:00").toEpochMilliseconds(), out[0].triggerAtMillis)
        assertEquals("ev:c1:e1:${ev.startMillis}:b15", out[0].id)
    }

    @Test
    fun `prefs行の無いカレンダーはグローバル既定ルールが効く`() {
        // UIは「15分前」と表示するので、エンジンも既定で15分前に鳴るべき
        // (calendar_prefs 行が無いカレンダーで開始時刻に鳴ってしまう退行防止)
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"))
        val out = AlarmExpander.expandEvents(
            listOf(ev),
            calendarRules = emptyMap(), // pref 行なし
            overrides = emptyMap(), disabledCalendarIds = emptySet(),
            now = now, horizon = horizon,
            defaultRule = AlarmRule(minutesBefore = 15),
        )
        assertEquals(ldt("2026-10-05T09:45:00").toEpochMilliseconds(), out[0].triggerAtMillis)
    }

    @Test
    fun `イベント上書きがカレンダールールに優先する`() {
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"))
        val out = AlarmExpander.expandEvents(
            listOf(ev),
            calendarRules = mapOf("c1" to AlarmRule(minutesBefore = 15)),
            overrides = mapOf(ev.instanceKey to EventOverride(minutesBefore = 5)),
            disabledCalendarIds = emptySet(),
            now = now, horizon = horizon,
        )
        assertEquals(ldt("2026-10-05T09:55:00").toEpochMilliseconds(), out[0].triggerAtMillis)
    }

    @Test
    fun `ミュートと無効カレンダーと無効ルールが除外される`() {
        val ev1 = event("e1", calId = "mutedCal", start = ldt("2026-10-05T10:00:00"))
        val ev2 = event("e2", calId = "offCal", start = ldt("2026-10-05T10:00:00"))
        val ev3 = event("e3", calId = "ruleOff", start = ldt("2026-10-05T10:00:00"))
        val out = AlarmExpander.expandEvents(
            listOf(ev1, ev2, ev3),
            calendarRules = mapOf(
                "mutedCal" to AlarmRule(),
                "offCal" to AlarmRule(),
                "ruleOff" to AlarmRule(enabled = false),
            ),
            overrides = mapOf(ev1.instanceKey to EventOverride(action = EventAction.MUTE)),
            disabledCalendarIds = setOf("offCal"),
            now = now, horizon = horizon,
        )
        assertTrue(out.isEmpty())
    }

    @Test
    fun `過去のイベントはグレース幅だけ残る`() {
        val recent = event("e1", start = ldt("2026-10-05T07:30:00")) // 30分前 → 残る
        val stale = event("e2", start = ldt("2026-10-05T05:00:00"))  // 3時間前 → 捨てる
        val out = AlarmExpander.expandEvents(
            listOf(recent, stale),
            calendarRules = mapOf("c1" to AlarmRule()),
            overrides = emptyMap(), disabledCalendarIds = emptySet(),
            now = now, horizon = horizon,
        )
        assertEquals(listOf("e1"), out.map { it.eventId?.split(":")?.get(1) })
    }

    private fun allDayEvent(id: String, utcStartMillis: Long, calId: String = "c1") = CalendarEvent(
        id = id, calendarId = calId, title = "終日予定",
        startMillis = utcStartMillis, endMillis = utcStartMillis + 86_400_000,
        allDay = true,
    )

    @Test
    fun `終日イベントは深夜ではなくカレンダーの終日時刻に鳴る`() {
        // Google 同期の終日イベントは startMillis=UTC 0:00 (=JST 9:00)。
        // ルール 8:00 指定なら JST 8:00 に鳴るべき。既定 9:00 なら 9:00。
        val utcStart = Instant.parse("2026-10-08T00:00:00Z").toEpochMilliseconds()
        val ev = allDayEvent("ad1", utcStart)
        val out8 = AlarmExpander.expandEvents(
            listOf(ev), mapOf("c1" to AlarmRule(allDayMinutes = 480)),
            emptyMap(), emptySet(), now, horizon, zone = TZ,
        )
        assertEquals(ldt("2026-10-08T08:00:00").toEpochMilliseconds(), out8.single().triggerAtMillis)
        val outDefault = AlarmExpander.expandEvents(
            listOf(ev), mapOf("c1" to AlarmRule()),
            emptyMap(), emptySet(), now, horizon, zone = TZ,
        )
        assertEquals(ldt("2026-10-08T09:00:00").toEpochMilliseconds(), outDefault.single().triggerAtMillis)
    }

    private fun expandAllDayDefault(startMillis: Long): List<Long> =
        AlarmExpander.expandEvents(
            listOf(allDayEvent("ad", startMillis)), mapOf("c1" to AlarmRule()),
            // 月末ケースが窓に入るよう、既定の horizon ではなく 11月末までの窓で展開する
            emptyMap(), emptySet(), now, ldt("2026-11-30T08:00:00"), zone = TZ,
        ).map { it.triggerAtMillis }

    @Test
    fun `終日開始の契約を固定_UTC0時はその日付のローカル9時に展開される`() {
        // 契約: 終日の startMillis は日付の UTC 0時 (Android CalendarContract の形)。
        // 東京でも日付は UTC 側で読むので 10/08 の UTC 0時 → 10/08 JST 9:00 (既定 540分)。
        val utcMidnight = Instant.parse("2026-10-08T00:00:00Z").toEpochMilliseconds()
        assertEquals(
            listOf(ldt("2026-10-08T09:00:00").toEpochMilliseconds()),
            expandAllDayDefault(utcMidnight),
        )
    }

    @Test
    fun `終日開始の契約を固定_ローカル0時を渡すと前日に展開される`() {
        // 現状の挙動を固定するだけで、望ましい仕様という意味ではない。
        // JST 10/08 0:00 (= UTC 10/07 15:00) は UTC 日付が 10/07 なので 10/07 JST 9:00 になる。
        // 終日の開始をローカル0時で渡す実装が入ると日付が1日ずれる、という警告になる。
        val localMidnight = ldt("2026-10-08T00:00:00").toEpochMilliseconds()
        assertEquals(Instant.parse("2026-10-07T15:00:00Z").toEpochMilliseconds(), localMidnight)
        assertEquals(
            listOf(ldt("2026-10-07T09:00:00").toEpochMilliseconds()),
            expandAllDayDefault(localMidnight),
        )
    }

    @Test
    fun `終日開始の契約を固定_月末でも日付は UTC 日付どおりで月をまたいでずれる`() {
        // 月末の UTC 0時 (10/31) は 10/31 JST 9:00。
        val utcMonthEnd = Instant.parse("2026-10-31T00:00:00Z").toEpochMilliseconds()
        assertEquals(
            listOf(ldt("2026-10-31T09:00:00").toEpochMilliseconds()),
            expandAllDayDefault(utcMonthEnd),
        )
        // 翌月1日のローカル0時 (11/01 JST 0:00 = UTC 10/31 15:00) は前月末 10/31 に落ちる (現状の挙動)。
        val localMonthStart = ldt("2026-11-01T00:00:00").toEpochMilliseconds()
        assertEquals(
            listOf(ldt("2026-10-31T09:00:00").toEpochMilliseconds()),
            expandAllDayDefault(localMonthStart),
        )
    }

    @Test
    fun `複数日にまたがる終日予定は開始日だけ鳴る`() {
        // 仕様 §7.3: 3日間の終日予定 (end は4日目の0時・排他) も開始日の終日として1回だけ展開する
        val utcStart = Instant.parse("2026-10-08T00:00:00Z").toEpochMilliseconds()
        val threeDays = allDayEvent("ad3", utcStart).copy(endMillis = utcStart + 3 * 86_400_000L)
        val out = AlarmExpander.expandEvents(
            listOf(threeDays), mapOf("c1" to AlarmRule()),
            emptyMap(), emptySet(), now, horizon, zone = TZ,
        )
        assertEquals(listOf(ldt("2026-10-08T09:00:00").toEpochMilliseconds()), out.map { it.triggerAtMillis })
    }

    @Test
    fun `終日イベントの鳴動OFFは展開しない`() {
        val ev = allDayEvent("ad1", Instant.parse("2026-10-08T00:00:00Z").toEpochMilliseconds())
        val out = AlarmExpander.expandEvents(
            listOf(ev), mapOf("c1" to AlarmRule(allDayMinutes = -1)),
            emptyMap(), emptySet(), now, horizon, zone = TZ,
        )
        assertTrue(out.isEmpty())
    }

    @Test
    fun `終日の鳴動OFFは予定ごとのアラーム指定があっても展開せず、一覧の判定も外れる側になる`() {
        val ev = allDayEvent("ad1", Instant.parse("2026-10-08T00:00:00Z").toEpochMilliseconds())
        val rule = AlarmRule(allDayMinutes = -1)
        val out = AlarmExpander.expandEvents(
            listOf(ev), mapOf("c1" to rule),
            mapOf(ev.instanceKey to EventOverride(action = EventAction.ALARM)),
            emptySet(), now, horizon, zone = TZ,
        )
        assertTrue(out.isEmpty())
        assertTrue(AlarmExpander.allDaySuppressed(ev, rule))
        // 時刻のある予定と、終日の時刻が決まっているカレンダーは外さない
        assertEquals(false, AlarmExpander.allDaySuppressed(event("e1", start = ldt("2026-10-05T10:00:00")), rule))
        assertEquals(false, AlarmExpander.allDaySuppressed(ev, AlarmRule(allDayMinutes = 540)))
    }

    @Test
    fun `追加リマインダーが個別インスタンスになる`() {
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"))
        val out = AlarmExpander.expandEvents(
            listOf(ev),
            calendarRules = mapOf("c1" to AlarmRule(minutesBefore = 15, extraOffsets = listOf(30, 60))),
            overrides = emptyMap(), disabledCalendarIds = emptySet(),
            now = now, horizon = horizon, zone = TZ,
        )
        assertEquals(listOf(15, 30, 60), out.map { it.minutesBefore })
        assertEquals(3, out.size)
        assertEquals(ldt("2026-10-05T09:45:00").toEpochMilliseconds(), out[0].triggerAtMillis)
        assertEquals(ldt("2026-10-05T09:00:00").toEpochMilliseconds(), out[2].triggerAtMillis)
    }

    @Test
    fun `イベント個別の追加リマインダーがカレンダー既定を置き換える`() {
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"))
        val out = AlarmExpander.expandEvents(
            listOf(ev),
            calendarRules = mapOf("c1" to AlarmRule(minutesBefore = 15, extraOffsets = listOf(30))),
            overrides = mapOf(ev.instanceKey to EventOverride(extraOffsets = listOf(60))),
            disabledCalendarIds = emptySet(), now = now, horizon = horizon, zone = TZ,
        )
        assertEquals(listOf(15, 60), out.map { it.minutesBefore })
    }

    @Test
    fun `共通リマインダーが全予定に効きカレンダー既定と併合される`() {
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"))
        val ev2 = event("e2", start = ldt("2026-10-05T14:00:00"))
        val out = AlarmExpander.expandEvents(
            listOf(ev, ev2),
            calendarRules = mapOf("c1" to AlarmRule(minutesBefore = 15, extraOffsets = listOf(30))),
            overrides = emptyMap(), disabledCalendarIds = emptySet(),
            now = now, horizon = horizon, zone = TZ,
            commonExtraOffsets = listOf(60),
        )
        // 両方の予定に カレンダー既定30 + 共通60 が効く
        assertEquals(6, out.size)
        assertEquals(listOf(15, 30, 60), out.filter { it.eventId == ev.instanceKey }.map { it.minutesBefore })
        assertEquals(listOf(15, 30, 60), out.filter { it.eventId == ev2.instanceKey }.map { it.minutesBefore })
    }

    @Test
    fun `共通リマインダーは個別予定の指定で上書きできる`() {
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"))
        val out = AlarmExpander.expandEvents(
            listOf(ev),
            calendarRules = mapOf("c1" to AlarmRule(minutesBefore = 15, extraOffsets = listOf(30))),
            overrides = mapOf(ev.instanceKey to EventOverride(extraOffsets = listOf(45))),
            disabledCalendarIds = emptySet(), now = now, horizon = horizon, zone = TZ,
            commonExtraOffsets = listOf(60),
        )
        // 個別指定があるイベントは共通もカレンダー既定も効かない (上書き, #160 引継)
        assertEquals(listOf(15, 45), out.map { it.minutesBefore })
    }

    @Test
    fun `共通リマインダーが開始や既存オフセットと同時刻なら重複しない`() {
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"))
        val out = AlarmExpander.expandEvents(
            listOf(ev),
            calendarRules = mapOf("c1" to AlarmRule(minutesBefore = 15, extraOffsets = listOf(30))),
            overrides = emptyMap(), disabledCalendarIds = emptySet(),
            now = now, horizon = horizon, zone = TZ,
            commonExtraOffsets = listOf(30, 15),
        )
        assertEquals(listOf(15, 30), out.map { it.minutesBefore })
    }

    @Test
    fun `開始が14日より先でも共通リマインダーで14日以内に鳴るなら展開される`() {
        // horizon は now+14日。開始は 20日後、共通リマインダー 7日前 → 鳴動は 13日後で窓に入る
        val ev = event("far", start = ldt("2026-10-21T10:00:00"))
        val out = AlarmExpander.expandEvents(
            listOf(ev),
            calendarRules = mapOf("c1" to AlarmRule(minutesBefore = 0)),
            overrides = emptyMap(), disabledCalendarIds = emptySet(),
            now = now, horizon = horizon, zone = TZ,
            commonExtraOffsets = listOf(7 * 24 * 60),
        )
        // 開始そのものは窓の外、共通リマインダーの分だけ予約される
        assertEquals(listOf(7 * 24 * 60), out.map { it.minutesBefore })
    }

    @Test
    fun `取得の前倒し幅は設定で分かっている最大の何分前`() {
        assertEquals(0, AlarmExpander.fetchLeadMinutes(emptyList(), emptyList(), emptyList()))
        assertEquals(
            30 * 24 * 60,
            AlarmExpander.fetchLeadMinutes(
                rules = listOf(AlarmRule(minutesBefore = 15, extraOffsets = listOf(60))),
                overrides = listOf(EventOverride(minutesBefore = 120, extraOffsets = listOf(240))),
                commonExtraOffsets = listOf(30 * 24 * 60),
            ),
        )
        // 予定ごとの指定が一番大きければそれを使う
        assertEquals(
            2 * 24 * 60,
            AlarmExpander.fetchLeadMinutes(
                rules = listOf(AlarmRule(minutesBefore = 15)),
                overrides = listOf(EventOverride(extraOffsets = listOf(2 * 24 * 60))),
                commonExtraOffsets = listOf(60),
            ),
        )
    }

    @Test
    fun `一覧と展開は同じ規則で追加リマインダーを決める`() {
        val rule = AlarmRule(extraOffsets = listOf(30))
        assertEquals(listOf(30, 60), AlarmExpander.effectiveExtraOffsets(null, rule, listOf(60, 30)))
        // 予定ごとの指定 (空リスト含む) は共通もカレンダー既定も置き換える
        assertEquals(listOf(45), AlarmExpander.effectiveExtraOffsets(listOf(45), rule, listOf(60)))
        assertEquals(emptyList<Int>(), AlarmExpander.effectiveExtraOffsets(emptyList(), rule, listOf(60)))
    }

    @Test
    fun `曜日繰り返しと例外日`() {
        val alarm = StandaloneAlarm(
            id = 7, hour = 7, minute = 30,
            daysOfWeek = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY),
            exceptions = setOf(LocalDate(2026, 10, 7)),
        )
        val out = AlarmExpander.expandStandalone(alarm, now = now, days = 8, zone = TZ)
        // 10-05(Mon) 7:30 は30分前=グレース幅60分内→残る。10-07(Wed)は例外。10-09(Fri), 10-12(Mon) も残る
        assertEquals(
            listOf(LocalDate(2026, 10, 5), LocalDate(2026, 10, 9), LocalDate(2026, 10, 12)),
            out.map {
                Instant.fromEpochMilliseconds(it.triggerAtMillis)
                    .toLocalDateTime(TZ).date
            },
        )
    }

    @Test
    fun `単発アラームは当日が過ぎたら翌日に繰り越す`() {
        val alarm = StandaloneAlarm(id = 1, hour = 6, minute = 0) // now=08:00 → 当日分はグレース超過
        val out = AlarmExpander.expandStandalone(alarm, now = now, days = 14, zone = TZ)
        // 10-05T06:00 は2時間前(グレース60分超)→翌10-06T06:00が最初の回
        assertEquals(1, out.size)
        assertEquals(LocalDate(2026, 10, 6), Instant.fromEpochMilliseconds(out[0].triggerAtMillis).toLocalDateTime(TZ).date)
    }

    @Test
    fun `タイムゾーン変更でローカル時刻が動いてもUTC絶対時刻が正しい`() {
        val ny = TimeZone.of("America/New_York")
        val alarm = StandaloneAlarm(id = 1, hour = 9, minute = 0, daysOfWeek = DayOfWeek.entries.toSet())
        val outTokyo = AlarmExpander.expandStandalone(alarm, now = now, days = 1, zone = TZ)
        val outNy = AlarmExpander.expandStandalone(alarm, now = now, days = 1, zone = ny)
        // 東京 9:00 = UTC 0:00、NY 9:00 = UTC 13:00(EDT)。同じ wall-clock でも絶対時刻は別
        assertTrue(outTokyo[0].triggerAtMillis < outNy[0].triggerAtMillis)
    }

    // ---- 条件ドメイン (元アプリのタイトルコード/招待フィルタ/3状態アクション) ----

    @Test
    fun `アクションが NOTIFY のインスタンスは delivery に残る`() {
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"))
        val out = AlarmExpander.expandEvents(
            listOf(ev),
            calendarRules = mapOf("c1" to AlarmRule(startAction = EventAction.NOTIFY)),
            overrides = emptyMap(), disabledCalendarIds = emptySet(),
            now = now, horizon = horizon, zone = TZ,
        )
        assertEquals(EventAction.NOTIFY, out.single().delivery)
    }

    @Test
    fun `リマインダーだけ通知のみにできる`() {
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"))
        val out = AlarmExpander.expandEvents(
            listOf(ev),
            calendarRules = mapOf(
                "c1" to AlarmRule(
                    minutesBefore = 15, extraOffsets = listOf(30),
                    reminderAction = EventAction.NOTIFY,
                ),
            ),
            overrides = emptyMap(), disabledCalendarIds = emptySet(),
            now = now, horizon = horizon, zone = TZ,
        )
        // 開始15分前=アラーム、30分前=通知のみ
        assertEquals(
            listOf(EventAction.ALARM, EventAction.NOTIFY),
            out.sortedBy { it.minutesBefore }.map { it.delivery },
        )
    }

    @Test
    fun `タイトルコードの必ず鳴らすがルール MUTE を上書く`() {
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"), title = "朝会 -w")
        val out = AlarmExpander.expandEvents(
            listOf(ev),
            calendarRules = mapOf("c1" to AlarmRule(startAction = EventAction.MUTE)),
            overrides = emptyMap(), disabledCalendarIds = emptySet(),
            now = now, horizon = horizon, zone = TZ,
            titleCodes = TitleCodeSettings(alwaysCodes = listOf("-w")),
        )
        assertEquals(1, out.size)
        assertEquals(EventAction.ALARM, out[0].delivery)
    }

    @Test
    fun `タイトルコードの鳴らさないが必ず鳴らすより優先される`() {
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"), title = "朝会 -w -x")
        val out = AlarmExpander.expandEvents(
            listOf(ev),
            calendarRules = mapOf("c1" to AlarmRule()),
            overrides = emptyMap(), disabledCalendarIds = emptySet(),
            now = now, horizon = horizon, zone = TZ,
            titleCodes = TitleCodeSettings(
                alwaysCodes = listOf("-w"), neverCodes = listOf("-x"),
            ),
        )
        assertTrue(out.isEmpty())
    }

    @Test
    fun `コードの適用範囲が開始のみなら追加リマインダーは強制しない`() {
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"), title = "朝会 -w")
        val out = AlarmExpander.expandEvents(
            listOf(ev),
            calendarRules = mapOf(
                "c1" to AlarmRule(
                    minutesBefore = 15, extraOffsets = listOf(30),
                    startAction = EventAction.MUTE,
                    reminderAction = EventAction.MUTE,
                ),
            ),
            overrides = emptyMap(), disabledCalendarIds = emptySet(),
            now = now, horizon = horizon, zone = TZ,
            titleCodes = TitleCodeSettings(
                alwaysCodes = listOf("-w"),
                applyToStart = true, applyToReminders = false,
            ),
        )
        // 開始だけ強制ALARM。リマインダーはルール MUTE のまま
        assertEquals(1, out.size)
        assertEquals(15, out[0].minutesBefore)
    }

    @Test
    fun `招待予定フィルタが拒否ステータスを落とす`() {
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"))
            .copy(inviteStatus = InviteStatus.DECLINED)
        val out = AlarmExpander.expandEvents(
            listOf(ev),
            calendarRules = mapOf("c1" to AlarmRule()),
            overrides = emptyMap(), disabledCalendarIds = emptySet(),
            now = now, horizon = horizon, zone = TZ,
            inviteFilter = InviteFilter(declined = false),
        )
        assertTrue(out.isEmpty())
    }

    @Test
    fun `既定の招待フィルタは承諾と状態不明だけを鳴らし、選んだ状態は鳴らす`() {
        // #155 の受入条件: 承諾／未定／辞退で鳴り方が変わること。状態が読めない予定 (null) は鳴らす側に倒す
        fun rings(status: InviteStatus?, filter: InviteFilter): Boolean {
            val ev = event("e1", start = ldt("2026-10-05T10:00:00")).copy(inviteStatus = status)
            return AlarmExpander.expandEvents(
                listOf(ev),
                calendarRules = mapOf("c1" to AlarmRule()),
                overrides = emptyMap(), disabledCalendarIds = emptySet(),
                now = now, horizon = horizon, zone = TZ,
                inviteFilter = filter,
            ).isNotEmpty()
        }
        val default = InviteFilter()
        assertTrue(rings(InviteStatus.ACCEPTED, default), "承諾は既定で鳴る")
        assertFalse(rings(InviteStatus.TENTATIVE, default), "仮承諾は既定で鳴らない")
        assertFalse(rings(InviteStatus.NEEDS_ACTION, default), "未回答は既定で鳴らない")
        assertFalse(rings(InviteStatus.DECLINED, default), "辞退は既定で鳴らない")
        assertTrue(rings(null, default), "招待状態が読めない予定は鳴る")
        // 設定で選んだ状態は鳴り、外した状態は鳴らない
        val tentativeToo = InviteFilter(accepted = true, tentative = true)
        assertTrue(rings(InviteStatus.TENTATIVE, tentativeToo))
        assertFalse(rings(InviteStatus.NEEDS_ACTION, tentativeToo))
        assertFalse(rings(InviteStatus.ACCEPTED, InviteFilter(accepted = false)), "承諾を外せば承諾も鳴らない")
    }

    @Test
    fun `明示的なアラーム指定は招待フィルタより優先する`() {
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"))
            .copy(inviteStatus = InviteStatus.DECLINED)
        val out = AlarmExpander.expandEvents(
            listOf(ev),
            calendarRules = mapOf("c1" to AlarmRule()),
            overrides = mapOf(ev.instanceKey to EventOverride(action = EventAction.ALARM)),
            disabledCalendarIds = emptySet(),
            now = now, horizon = horizon, zone = TZ,
            inviteFilter = InviteFilter(declined = false),
        )
        assertEquals(1, out.size)
    }

    @Test
    fun `予定側リマインダーが取り込まれる`() {
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"))
            .copy(calendarReminderMinutes = listOf(10, 60))
        val out = AlarmExpander.expandEvents(
            listOf(ev),
            calendarRules = mapOf("c1" to AlarmRule(minutesBefore = 0)),
            overrides = emptyMap(), disabledCalendarIds = emptySet(),
            now = now, horizon = horizon, zone = TZ,
            importEventReminders = true,
        )
        assertEquals(listOf(0, 10, 60), out.map { it.minutesBefore })
    }

    @Test
    fun `取込リマインダーの分数と実予約時刻が一致する`() {
        // 受入条件: カレンダー通知の「何分前」→ minutesBefore → triggerAt = start - N分
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"))
            .copy(calendarReminderMinutes = listOf(45))
        val out = AlarmExpander.expandEvents(
            listOf(ev),
            calendarRules = mapOf("c1" to AlarmRule(minutesBefore = 0)),
            overrides = emptyMap(), disabledCalendarIds = emptySet(),
            now = now, horizon = horizon, zone = TZ,
            importEventReminders = true,
        )
        val imported = out.single { it.minutesBefore == 45 }
        assertEquals(ldt("2026-10-05T09:15:00").toEpochMilliseconds(), imported.triggerAtMillis)
        assertEquals("ev:c1:e1:${ev.startMillis}:b45", imported.id)
    }

    @Test
    fun `MINUTES_DEFAULT(-1)は既定分数に解決して取り込む`() {
        // CalendarContract の METHOD_DEFAULT 行は MINUTES=-1。#382 で明示の通知と基点を
        // 分けるため、解決は展開側で行う (生値が来る)。既定分数に置き換わって鳴動時刻基点
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"))
            .copy(calendarReminderMinutes = listOf(-1, 45))
        val out = AlarmExpander.expandEvents(
            listOf(ev),
            calendarRules = mapOf("c1" to AlarmRule(minutesBefore = 0)),
            overrides = emptyMap(), disabledCalendarIds = emptySet(),
            now = now, horizon = horizon, zone = TZ,
            importEventReminders = true,
            defaultReminderMinutes = 20,
        )
        // -1 は既定の 20 分に解決されて追加される (生値で整列するので -1→20 が先)
        assertEquals(listOf(0, 20, 45), out.map { it.minutesBefore })
        assertEquals(ldt("2026-10-05T09:40:00").toEpochMilliseconds(), out.single { it.minutesBefore == 20 }.triggerAtMillis)
    }

    @Test
    fun `予定側リマインダー取込OFFでは出ない`() {
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"))
            .copy(calendarReminderMinutes = listOf(10))
        val out = AlarmExpander.expandEvents(
            listOf(ev),
            calendarRules = mapOf("c1" to AlarmRule(minutesBefore = 0)),
            overrides = emptyMap(), disabledCalendarIds = emptySet(),
            now = now, horizon = horizon, zone = TZ,
            importEventReminders = false,
        )
        assertEquals(1, out.size)
    }

    @Test
    fun `終日の予定側通知は鳴動時刻ではなく現地0時から数える`() {
        // #382: Google は終日の通知を「その日の現地0時の何分前」で持つ (540分前 = 前日15時)。
        // 鳴動時刻 (既定9:00) から引くと当日 0:00 に鳴ってしまうバグがあった
        val utcStart = Instant.parse("2026-10-08T00:00:00Z").toEpochMilliseconds()
        val ev = allDayEvent("ad1", utcStart).copy(calendarReminderMinutes = listOf(540))
        val out = AlarmExpander.expandEvents(
            listOf(ev), mapOf("c1" to AlarmRule()),
            emptyMap(), emptySet(), now, horizon, zone = TZ,
            importEventReminders = true,
        )
        // 開始 (9:00) と通知 (前日15:00 = 現地0時の540分前) の2件。0:00 には鳴らない
        assertEquals(2, out.size)
        assertEquals(ldt("2026-10-08T09:00:00").toEpochMilliseconds(), out.single { it.minutesBefore == 0 }.triggerAtMillis)
        val reminder = out.single { it.minutesBefore == 540 }
        assertEquals(ldt("2026-10-07T15:00:00").toEpochMilliseconds(), reminder.triggerAtMillis)
        // 基点が違うので id の印は ":b" ではなく ":d" (同じ分数の別時刻予約と衝突しない)
        assertEquals("ev:c1:ad1:${utcStart}:d540", reminder.id)
    }

    @Test
    fun `終日の0分通知は鳴動時刻にまとまる`() {
        // 0 分は「開始時」。0 時基点に倒すと真夜中の鳴動を新たに作るため鳴動時刻にまとめる (#382)
        val utcStart = Instant.parse("2026-10-08T00:00:00Z").toEpochMilliseconds()
        val ev = allDayEvent("ad1", utcStart).copy(calendarReminderMinutes = listOf(0))
        val out = AlarmExpander.expandEvents(
            listOf(ev), mapOf("c1" to AlarmRule()),
            emptyMap(), emptySet(), now, horizon, zone = TZ,
            importEventReminders = true,
        )
        assertEquals(listOf(ldt("2026-10-08T09:00:00").toEpochMilliseconds()), out.map { it.triggerAtMillis })
    }

    @Test
    fun `終日の既定の通知(-1)は鳴動時刻にまとまる`() {
        // #382 の判断: MINUTES_DEFAULT は「システム既定」で明示ではないため、
        // 解決後も鳴動時刻基点にする。0 時基点に倒すと既定 10 分の通知が前日 23:50 に
        // 鳴り、直すことで真夜中の鳴動を新たに作ってしまう
        val utcStart = Instant.parse("2026-10-08T00:00:00Z").toEpochMilliseconds()
        val ev = allDayEvent("ad1", utcStart).copy(calendarReminderMinutes = listOf(-1))
        val out = AlarmExpander.expandEvents(
            listOf(ev), mapOf("c1" to AlarmRule()),
            emptyMap(), emptySet(), now, horizon, zone = TZ,
            importEventReminders = true,
            defaultReminderMinutes = 10,
        )
        // 開始 (9:00) と、解決された 10 分前 = 鳴動時刻基点の 8:50 (id は ":b")
        assertEquals(2, out.size)
        assertEquals(ldt("2026-10-08T09:00:00").toEpochMilliseconds(), out.single { it.minutesBefore == 0 }.triggerAtMillis)
        val resolved = out.single { it.minutesBefore == 10 }
        assertEquals(ldt("2026-10-08T08:50:00").toEpochMilliseconds(), resolved.triggerAtMillis)
        assertEquals("ev:c1:ad1:${utcStart}:b10", resolved.id)
    }

    @Test
    fun `終日でアプリ側の追加リマインダーは今までどおり鳴動時刻から数える`() {
        // アプリが持つ「何分前」(カレンダー既定・共通・個別) は終日の鳴動時刻から引く仕様 (§7.4)。
        // 0 時基点に変えるのは Google 形式の予定側通知だけ (#382)
        val utcStart = Instant.parse("2026-10-08T00:00:00Z").toEpochMilliseconds()
        val ev = allDayEvent("ad1", utcStart)
        val out = AlarmExpander.expandEvents(
            listOf(ev), mapOf("c1" to AlarmRule(extraOffsets = listOf(60))),
            emptyMap(), emptySet(), now, horizon, zone = TZ,
        )
        assertEquals(ldt("2026-10-08T08:00:00").toEpochMilliseconds(), out.single { it.minutesBefore == 60 }.triggerAtMillis)
    }

    @Test
    fun `同時刻の開始と追加リマインダーは重複しない`() {
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"))
        val out = AlarmExpander.expandEvents(
            listOf(ev),
            calendarRules = mapOf(
                "c1" to AlarmRule(minutesBefore = 15, extraOffsets = listOf(15, 30)),
            ),
            overrides = emptyMap(), disabledCalendarIds = emptySet(),
            now = now, horizon = horizon, zone = TZ,
        )
        assertEquals(listOf(15, 30), out.map { it.minutesBefore })
    }

    // ---- 決定8: Google の通知時刻 + アプリの時刻で鳴らし、同じ時刻は1回 (#75) ----

    private fun expandWithReminders(rule: AlarmRule, googleMinutes: List<Int>) =
        AlarmExpander.expandEvents(
            listOf(event("e1", start = ldt("2026-10-05T10:00:00")).copy(calendarReminderMinutes = googleMinutes)),
            calendarRules = mapOf("c1" to rule),
            overrides = emptyMap(), disabledCalendarIds = emptySet(),
            now = now, horizon = horizon, zone = TZ,
            importEventReminders = true,
        )

    @Test
    fun `決定8 通知時刻のみ アプリ側の鳴動を切っても Google の通知時刻で鳴る`() {
        val out = expandWithReminders(AlarmRule(minutesBefore = 0, startAction = EventAction.MUTE), listOf(10))
        assertEquals(listOf(10), out.map { it.minutesBefore })
        assertEquals(ldt("2026-10-05T09:50:00").toEpochMilliseconds(), out.single().triggerAtMillis)
        assertEquals(EventAction.ALARM, out.single().delivery)
    }

    @Test
    fun `決定8 アプリ時刻のみ Google の通知が無い予定はアプリの時刻で鳴る`() {
        val out = expandWithReminders(AlarmRule(minutesBefore = 15), emptyList())
        assertEquals(listOf(15), out.map { it.minutesBefore })
        assertEquals(ldt("2026-10-05T09:45:00").toEpochMilliseconds(), out.single().triggerAtMillis)
    }

    @Test
    fun `決定8 両方で時刻が違えば両方の時刻で鳴る`() {
        val out = expandWithReminders(AlarmRule(minutesBefore = 15), listOf(30))
        assertEquals(listOf(15, 30), out.map { it.minutesBefore })
        assertEquals(
            listOf(ldt("2026-10-05T09:45:00"), ldt("2026-10-05T09:30:00")).map { it.toEpochMilliseconds() },
            out.map { it.triggerAtMillis },
        )
    }

    @Test
    fun `決定8 両方が同じ時刻なら1回だけ鳴る`() {
        val out = expandWithReminders(AlarmRule(minutesBefore = 15), listOf(15))
        assertEquals(1, out.size)
        assertEquals(ldt("2026-10-05T09:45:00").toEpochMilliseconds(), out.single().triggerAtMillis)
    }

    @Test
    fun `決定8 Google の通知が重複していても同じ時刻は1回`() {
        // いじわる: Google 側に同じ分数が2つ + アプリの時刻とも一致
        val out = expandWithReminders(AlarmRule(minutesBefore = 10, extraOffsets = listOf(10)), listOf(10, 10, 60))
        assertEquals(listOf(10, 60), out.map { it.minutesBefore })
    }

    @Test
    fun `iOS が通るブリッジ経由でも共通リマインダーが効く`() {
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"))
        val req = com.calendaralarm.shared.bridge.SharedBridge.ExpandRequest(
            events = listOf(ev),
            nowMillis = now.toEpochMilliseconds(),
            horizonMillis = horizon.toEpochMilliseconds(),
            zoneId = TZ.id,
            defaultMinutesBefore = 15,
            commonExtraOffsets = listOf(60),
        )
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val res = json.decodeFromString(
            com.calendaralarm.shared.bridge.SharedBridge.ExpandResult.serializer(),
            com.calendaralarm.shared.bridge.SharedBridge.expand(
                json.encodeToString(com.calendaralarm.shared.bridge.SharedBridge.ExpandRequest.serializer(), req),
            ),
        )
        assertEquals(listOf(15, 60), res.instances.map { it.minutesBefore })
    }

    @Test
    fun `決定8 iOS が通るブリッジ経由でも同じ時刻は1回`() {
        val ev = event("e1", start = ldt("2026-10-05T10:00:00")).copy(calendarReminderMinutes = listOf(15, 30))
        val req = com.calendaralarm.shared.bridge.SharedBridge.ExpandRequest(
            events = listOf(ev),
            nowMillis = now.toEpochMilliseconds(),
            horizonMillis = horizon.toEpochMilliseconds(),
            zoneId = TZ.id,
            defaultMinutesBefore = 15,
            importEventReminders = true,
        )
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val res = json.decodeFromString(
            com.calendaralarm.shared.bridge.SharedBridge.ExpandResult.serializer(),
            com.calendaralarm.shared.bridge.SharedBridge.expand(
                json.encodeToString(com.calendaralarm.shared.bridge.SharedBridge.ExpandRequest.serializer(), req),
            ),
        )
        assertEquals(listOf(15, 30), res.instances.map { it.minutesBefore })
    }
}

class AlarmPlannerTest {
    private val now: Instant = ldt("2026-10-05T08:00:00")

    private fun inst(id: String, trigger: Instant) = com.calendaralarm.shared.model.AlarmInstance(
        id = id, triggerAtMillis = trigger.toEpochMilliseconds(),
        title = id, kind = com.calendaralarm.shared.model.AlarmKind.EVENT,
    )

    @Test
    fun `新規・変更・削除・即時鳴動が正しく分類される`() {
        val scheduled = mapOf(
            "same" to ldt("2026-10-05T09:00:00").toEpochMilliseconds(),
            "moved" to ldt("2026-10-05T09:00:00").toEpochMilliseconds(),
            "gone" to ldt("2026-10-05T09:00:00").toEpochMilliseconds(),
        )
        val desired = listOf(
            inst("same", ldt("2026-10-05T09:00:00")),      // 変化なし
            inst("moved", ldt("2026-10-05T10:00:00")),    // 時刻変更→再予約
            inst("new", ldt("2026-10-05T11:00:00")),      // 新規
            inst("overdue", ldt("2026-10-05T07:30:00")),  // 過去(グレース内)→即鳴動
        )
        val plan = AlarmPlanner.plan(scheduled, desired, now)
        assertEquals(setOf("moved", "new", "overdue"), plan.toSchedule.map { it.id }.toSet())
        assertEquals(listOf("gone"), plan.toCancel)
        assertEquals(listOf("overdue"), plan.toFireNow.map { it.id })
    }
}

class MuteAllTest {
    private val now: Instant = ldt("2026-10-05T08:00:00")
    private val horizon: Instant = ldt("2026-10-19T00:00:00")

    private fun event(id: String, start: Instant, title: String = "予定") = CalendarEvent(
        id = id, calendarId = "c1", title = title,
        startMillis = start.toEpochMilliseconds(),
        endMillis = start.toEpochMilliseconds() + 3_600_000,
        allDay = false,
    )

    @Test
    fun `一括ミュートはALARMだけ落とし NOTIFY は残る`() {
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"))
        val out = AlarmExpander.expandEvents(
            listOf(ev),
            calendarRules = mapOf(
                "c1" to AlarmRule(
                    minutesBefore = 15, extraOffsets = listOf(30),
                    reminderAction = EventAction.NOTIFY,
                ),
            ),
            overrides = emptyMap(), disabledCalendarIds = emptySet(),
            now = now, horizon = horizon, zone = TZ,
            muteAll = true,
        )
        // 開始15分前=ALARM→消える、30分前=NOTIFY→残る
        assertEquals(listOf(EventAction.NOTIFY), out.map { it.delivery })
    }

    @Test
    fun `一括ミュートでも開始時の NOTIFY は残る`() {
        val ev = event("e1", start = ldt("2026-10-05T10:00:00"))
        val out = AlarmExpander.expandEvents(
            listOf(ev),
            calendarRules = mapOf("c1" to AlarmRule(startAction = EventAction.NOTIFY)),
            overrides = emptyMap(), disabledCalendarIds = emptySet(),
            now = now, horizon = horizon, zone = TZ,
            muteAll = true,
        )
        assertEquals(1, out.size)
        assertEquals(EventAction.NOTIFY, out[0].delivery)
    }
}

class RepeatModeTest {
    private val now: Instant = ldt("2026-10-05T08:00:00")

    private fun alarm(
        mode: RepeatMode? = null,
        interval: Int = 1,
        anchor: String? = null,
        days: Set<DayOfWeek> = emptySet(),
    ) = StandaloneAlarm(
        id = 1, enabled = true, hour = 7, minute = 30,
        daysOfWeek = days,
        repeatMode = mode,
        repeatInterval = interval,
        repeatAnchorMillis = anchor?.let { LocalDate.parse(it).atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds() },
    )

    @Test
    fun `旧形式は曜日なし=ONCE 曜日あり=WEEKLY`() {
        assertEquals(RepeatMode.ONCE, alarm().effectiveRepeatMode())
        assertEquals(RepeatMode.WEEKLY, alarm(days = setOf(DayOfWeek.MONDAY)).effectiveRepeatMode())
    }

    @Test
    fun `毎月モードは窓外の次回も1件出す`() {
        // 10/5 現在、毎月20日 → 14日窓には10/20が1件入る
        val out = AlarmExpander.expandStandalone(
            alarm(mode = RepeatMode.MONTHLY, anchor = "2026-10-01"),
            now = now, days = 14, zone = TZ,
        )
        assertTrue(out.isNotEmpty())
        // anchor=1日だと日付は「1日」になる (起点日の日を使う)
        val out20 = AlarmExpander.expandStandalone(
            alarm(mode = RepeatMode.MONTHLY, anchor = "2026-10-20"),
            now = now, days = 14, zone = TZ,
        )
        assertEquals(1, out20.size)
        assertTrue(out20[0].id.split(':')[2] == "2026-10-20")
    }

    @Test
    fun `毎月モードで窓を超える次回も拾う`() {
        // 毎月25日、now=10/5 → 10/25は窓内。窓外だけのケース: 毎月1日で now=10/5 だと
        // 次回 11/1 は窓(10/19)外でも1件出る
        val out = AlarmExpander.expandStandalone(
            alarm(mode = RepeatMode.MONTHLY, anchor = "2026-09-01"),
            now = now, days = 14, zone = TZ,
        )
        assertEquals(1, out.size)
        assertTrue(out[0].id.split(':')[2] == "2026-11-01")
    }

    @Test
    fun `月末をまたぐ毎月は短い月で丸める`() {
        // 起点31日: 10月31日は窓外(10/19まで)なので次回=10/31が1件
        val out = AlarmExpander.expandStandalone(
            alarm(mode = RepeatMode.MONTHLY, anchor = "2026-08-31"),
            now = now, days = 14, zone = TZ,
        )
        assertEquals(1, out.size)
        assertTrue(out[0].id.split(':')[2] == "2026-10-31")
    }

    @Test
    fun `日ごとモードは過去の起点から次回を出す`() {
        // 起点9/1の7日ごと → 10/5以降の最初の発生日を出す
        val out = AlarmExpander.expandStandalone(
            alarm(mode = RepeatMode.INTERVAL_DAYS, interval = 7, anchor = "2026-09-01"),
            now = now, days = 14, zone = TZ,
        )
        assertTrue(out.isNotEmpty())
        assertTrue(out[0].triggerAtMillis > now.toEpochMilliseconds())
        // 連続発生は7日周期のはず
        if (out.size >= 2) {
            val gap = out[1].triggerAtMillis - out[0].triggerAtMillis
            assertEquals(7L * 24 * 3600 * 1000, gap)
        }
    }

    @Test
    fun `繰返しアラームの発生日は例外日を飛ばす`() {
        val out = AlarmExpander.expandStandalone(
            alarm(mode = RepeatMode.INTERVAL_DAYS, interval = 1, anchor = "2026-10-05").copy(
                exceptions = setOf(LocalDate(2026, 10, 6)),
            ),
            now = now, days = 7, zone = TZ,
        )
        assertTrue(out.none { it.id.split(':')[2] == "2026-10-06" })
    }

    @Test
    fun `周期型はグレース幅内の過去発生も残す`() {
        // now=08:00、毎月5日 07:30 → 30分前の本日分がグレース(60分)内。
        // 旧実装では triggerAt>now で落として次回(11/5)に飛び、
        // resync で既存 pending 行が無言 CANCEL されて鳴らなかった
        val out = AlarmExpander.expandStandalone(
            alarm(mode = RepeatMode.MONTHLY, anchor = "2026-10-05"),
            now = now, days = 14, zone = TZ,
        )
        assertTrue(out.any { it.id.split(':')[2] == "2026-10-05" })
    }

    @Test
    fun `曜日空のWEEKLYはONCEとして次の1回を出す`() {
        // 曜日未選択のまま毎週保存すると旧実装では永遠に鳴らなかった。
        // 「毎週鳴らす意図に一番近いのは次の1回」なので ONCE に倒す
        val out = AlarmExpander.expandStandalone(
            alarm(mode = RepeatMode.WEEKLY, days = emptySet()),
            now = now, days = 14, zone = TZ,
        )
        // hour=7:30 は now=08:00 の30分前 = グレース内 → 当日分が即時鳴動対象で出る
        assertEquals(1, out.size)
        assertTrue(out[0].id.split(':')[2] == "2026-10-05")
    }
}
