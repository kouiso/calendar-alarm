package com.calendaralarm.shared

import com.calendaralarm.shared.bridge.SharedBridge
import com.calendaralarm.shared.logic.AccountRules
import com.calendaralarm.shared.logic.AlarmExpander
import com.calendaralarm.shared.logic.AlarmExpander.RingSource
import com.calendaralarm.shared.model.AccountSetting
import com.calendaralarm.shared.model.AlarmRule
import com.calendaralarm.shared.model.CalendarEvent
import com.calendaralarm.shared.model.CalendarSource
import com.calendaralarm.shared.model.EventAction
import com.calendaralarm.shared.model.EventOverride
import com.calendaralarm.shared.model.TitleCodeSettings
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val TZ = TimeZone.of("Asia/Tokyo")
private fun ldt(s: String) = LocalDateTime.parse(s).toInstant(TZ)

/**
 * 「カレンダーの通知どおり」(#482) の鳴らし方。アプリの「何分前」は使わず、予定に付いたカレンダーの通知の
 * 時刻にだけ鳴る。通知が無い予定は開始時刻に鳴る。カレンダー・アカウント・予定ごとに選んだ「何分前」は今までどおり効く
 */
class FollowCalendarRemindersTest {

    private val now: Instant = ldt("2026-10-05T08:00:00")
    private val horizon: Instant = ldt("2026-10-19T08:00:00")
    private val follow = AlarmRule(minutesBefore = 10, followCalendarReminders = true)

    private fun event(reminders: List<Int> = emptyList(), calId: String = "c1") = CalendarEvent(
        id = "e1", calendarId = calId, title = "会議",
        startMillis = ldt("2026-10-05T10:00:00").toEpochMilliseconds(),
        endMillis = ldt("2026-10-05T11:00:00").toEpochMilliseconds(),
        allDay = false,
        calendarReminderMinutes = reminders,
    )

    private fun expand(
        ev: CalendarEvent,
        rule: AlarmRule = follow,
        overrides: Map<String, EventOverride> = emptyMap(),
        importEventReminders: Boolean = true,
        commonExtraOffsets: List<Int> = emptyList(),
    ) = AlarmExpander.expandEvents(
        listOf(ev), calendarRules = emptyMap(), overrides = overrides, disabledCalendarIds = emptySet(),
        now = now, horizon = horizon, zone = TZ, defaultRule = rule,
        importEventReminders = importEventReminders, commonExtraOffsets = commonExtraOffsets,
    )

    @Test
    fun `通知どおりではカレンダーの通知の時刻にだけ鳴り、アプリの何分前では鳴らない`() {
        val out = expand(event(listOf(5, 30)))
        assertEquals(listOf(5, 30), out.map { it.minutesBefore })
        assertEquals(
            listOf(ldt("2026-10-05T09:55:00"), ldt("2026-10-05T09:30:00")).map { it.toEpochMilliseconds() },
            out.map { it.triggerAtMillis },
        )
    }

    @Test
    fun `通知どおりでカレンダーの通知が無い予定は開始時刻に鳴る`() {
        val out = expand(event())
        assertEquals(listOf(0), out.map { it.minutesBefore })
        // 今までの開始時の予約と同じ id (設定を切り替えても予約が入れ替わらない)
        assertEquals("ev:c1:e1:${event().startMillis}:b0", out.single().id)
    }

    @Test
    fun `通知どおりでは取り込みのスイッチが切れていてもカレンダーの通知を使う`() {
        val out = expand(event(listOf(15)), importEventReminders = false)
        assertEquals(listOf(15), out.map { it.minutesBefore })
    }

    @Test
    fun `通知どおりでも足した追加リマインダーは鳴る`() {
        val out = expand(event(listOf(5)), commonExtraOffsets = listOf(60))
        assertEquals(setOf(5, 60), out.map { it.minutesBefore }.toSet())
    }

    @Test
    fun `通知どおりで通知が無く追加リマインダーだけある予定も開始時刻に鳴る`() {
        val out = expand(event(), commonExtraOffsets = listOf(60))
        assertEquals(setOf(0, 60), out.map { it.minutesBefore }.toSet())
    }

    @Test
    fun `予定ごとに何分前を選んだ予定はその時刻で鳴る`() {
        val ev = event(listOf(5))
        val out = expand(ev, overrides = mapOf(ev.instanceKey to EventOverride(minutesBefore = 20)))
        assertEquals(setOf(5, 20), out.map { it.minutesBefore }.toSet())
    }

    @Test
    fun `通知どおりでないルールは今までどおりアプリの何分前とカレンダーの通知の両方で鳴る`() {
        val out = expand(event(listOf(5)), rule = follow.copy(followCalendarReminders = false))
        assertEquals(listOf(10, 5), out.map { it.minutesBefore })
    }

    @Test
    fun `通知どおりの開始時刻の鳴動は予定の開始の鳴らし方、通知はリマインダーの鳴らし方で鳴る`() {
        val rule = follow.copy(startAction = EventAction.NOTIFY, reminderAction = EventAction.ALARM)
        assertEquals(listOf(EventAction.NOTIFY), expand(event(), rule = rule).map { it.delivery })
        assertEquals(listOf(EventAction.ALARM), expand(event(listOf(5)), rule = rule).map { it.delivery })
    }

    @Test
    fun `アカウントで何分前を選んだカレンダーは通知どおりの既定でもその時刻で鳴る`() {
        val cal = CalendarSource(id = "c1", name = "仕事", accountName = "a@example.com", color = 0)
        val applied = AccountRules.apply(
            listOf(cal), mapOf("a@example.com" to AccountSetting(minutesBefore = 15)), emptyMap(), follow,
        )
        val rule = applied.calendarRules.getValue("c1")
        assertEquals(false, rule.followCalendarReminders)
        assertEquals(15, rule.minutesBefore)
    }

    @Test
    fun `鳴る時刻の一覧は出どころ付きで時刻順に並び同じ時刻は1回`() {
        val ev = event(listOf(10, 30))
        val plan = AlarmExpander.planRings(
            ev, AlarmRule(minutesBefore = 10), null, TitleCodeSettings(), listOf(60),
            importEventReminders = true, defaultReminderMinutes = 0, zone = TZ,
        )
        val times = AlarmExpander.ringTimes(plan, muteAll = false)
        assertEquals(listOf(60, 30, 10), times.map { it.minutesBefore })
        // 10 分前はアプリの何分前とカレンダーの通知が重なる。先に並ぶアプリの何分前が残る
        assertEquals(
            listOf(RingSource.EXTRA_REMINDER, RingSource.CALENDAR_REMINDER, RingSource.APP_OFFSET),
            times.map { it.source },
        )
    }

    @Test
    fun `通知どおりで通知が無い予定の鳴る時刻は開始時刻で出どころはその旨`() {
        val plan = AlarmExpander.planRings(
            event(), follow, null, TitleCodeSettings(), emptyList(),
            importEventReminders = true, defaultReminderMinutes = 0, zone = TZ,
        )
        val times = AlarmExpander.ringTimes(plan, muteAll = false)
        assertEquals(listOf(RingSource.START_WITHOUT_CALENDAR_REMINDER), times.map { it.source })
        assertEquals(event().startMillis, times.single().triggerAtMillis)
    }

    @Test
    fun `鳴る時刻の一覧はすべてミュート中のアラームを出さない`() {
        val plan = AlarmExpander.planRings(
            event(listOf(5)), follow, null, TitleCodeSettings(), emptyList(),
            importEventReminders = true, defaultReminderMinutes = 0, zone = TZ,
        )
        assertTrue(AlarmExpander.ringTimes(plan, muteAll = true).isEmpty())
    }

    @Test
    fun `終日を鳴らさないカレンダーの終日の予定は鳴る時刻が無い`() {
        val ev = event().copy(allDay = true, startMillis = Instant.parse("2026-10-08T00:00:00Z").toEpochMilliseconds())
        assertNull(
            AlarmExpander.planRings(
                ev, follow.copy(allDayMinutes = -1), null, TitleCodeSettings(), emptyList(),
                importEventReminders = true, defaultReminderMinutes = 0, zone = TZ,
            ),
        )
    }

    @Test
    fun `iOS の入口でも通知どおりが効き、何分前を選んだカレンダーは選んだ時刻で鳴る`() {
        val json = Json { encodeDefaults = true }
        val events = listOf(event(listOf(5), calId = "c1"), event(listOf(5), calId = "c2"))
        val req = SharedBridge.ExpandRequest(
            events = events,
            calendarRules = mapOf("c1" to AlarmRule(minutesBefore = 0), "c2" to AlarmRule(minutesBefore = 20)),
            nowMillis = now.toEpochMilliseconds(),
            horizonMillis = horizon.toEpochMilliseconds(),
            zoneId = TZ.id,
            importEventReminders = true,
            followCalendarReminders = true,
            appOffsetCalendarIds = setOf("c2"),
        )
        val out = json.decodeFromString(
            SharedBridge.ExpandResult.serializer(),
            SharedBridge.expand(json.encodeToString(SharedBridge.ExpandRequest.serializer(), req)),
        ).instances
        assertEquals(listOf(5), out.filter { it.id.startsWith("ev:c1:") }.map { it.minutesBefore })
        assertEquals(setOf(20, 5), out.filter { it.id.startsWith("ev:c2:") }.map { it.minutesBefore }.toSet())
    }

    @Test
    fun `iOS の鳴る時刻の入口は、展開と同じ規則で予定ごとの時刻と出どころを返す`() {
        val json = Json { encodeDefaults = true }
        val withReminder = event(listOf(5), calId = "c1")
        val noReminder = event(calId = "c1").copy(id = "e2")
        val chosen = event(listOf(5), calId = "c2").copy(id = "e3")
        val mutedCal = event(listOf(5), calId = "c3").copy(id = "e4")
        val req = SharedBridge.ExpandRequest(
            events = listOf(withReminder, noReminder, chosen, mutedCal),
            calendarRules = mapOf(
                "c2" to AlarmRule(minutesBefore = 20),
                "c3" to AlarmRule(enabled = false),
            ),
            nowMillis = now.toEpochMilliseconds(),
            horizonMillis = horizon.toEpochMilliseconds(),
            zoneId = TZ.id,
            importEventReminders = false,
            followCalendarReminders = true,
            appOffsetCalendarIds = setOf("c2"),
        )
        val out = json.decodeFromString(
            SharedBridge.RingTimesResult.serializer(),
            SharedBridge.ringTimes(json.encodeToString(SharedBridge.ExpandRequest.serializer(), req)),
        ).byInstanceKey
        // 通知どおり: カレンダーの通知 (5分前) だけ。取り込みのスイッチが切れていても使う
        assertEquals(
            listOf(5 to RingSource.CALENDAR_REMINDER),
            out.getValue(withReminder.instanceKey).map { it.minutesBefore to it.source },
        )
        // 通知の無い予定は開始時刻
        assertEquals(
            listOf(0 to RingSource.START_WITHOUT_CALENDAR_REMINDER),
            out.getValue(noReminder.instanceKey).map { it.minutesBefore to it.source },
        )
        // 何分前を選んだカレンダーはアプリの時刻。取り込みが切れているのでカレンダーの通知は使わない
        assertEquals(
            listOf(20 to RingSource.APP_OFFSET),
            out.getValue(chosen.instanceKey).map { it.minutesBefore to it.source },
        )
        // 鳴らさないカレンダーの予定は入れない
        assertNull(out[mutedCal.instanceKey])
    }

    @Test
    fun `iOS の鳴る時刻の入口は、読めない入力で空文字を返す`() {
        assertEquals("", SharedBridge.ringTimes("{"))
    }
}
