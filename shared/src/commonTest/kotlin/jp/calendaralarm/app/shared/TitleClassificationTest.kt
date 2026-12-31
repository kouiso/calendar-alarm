package jp.calendaralarm.app.shared

import jp.calendaralarm.app.shared.bridge.SharedBridge
import jp.calendaralarm.app.shared.logic.AlarmExpander
import jp.calendaralarm.app.shared.model.CalendarEvent
import jp.calendaralarm.app.shared.model.EventType
import jp.calendaralarm.app.shared.model.classifyEventType
import kotlin.time.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * #306・#307: 題から種類を推定する規則は Android と iOS で同じ。
 * 終日は題に語を含めば分類し、時刻のある予定は題全体が語と一致した時だけ分類する。
 */
class TitleClassificationTest {

    private val tokyo = TimeZone.of("Asia/Tokyo")
    private val now = LocalDateTime(2026, 11, 5, 12, 0).toInstant(tokyo)
    private val horizon = Instant.fromEpochMilliseconds(now.toEpochMilliseconds() + 14 * 86_400_000L)

    private class Row(val title: String, val allDay: Boolean, val whole: EventType)

    @Test
    fun `題の分類の表_時刻付きは題全体の一致で終日は部分一致`() {
        val rows = listOf(
            Row("出社して面談", false, EventType.EVENT),
            Row("有休申請の締切", false, EventType.EVENT),
            Row("Microsoft Office 研修", false, EventType.EVENT),
            Row("Takeaway 発注締切", false, EventType.EVENT),
            Row("タスク整理ミーティング", false, EventType.EVENT),
            Row("田中さんの誕生日", false, EventType.EVENT),
            Row("田中さんの誕生日", true, EventType.BIRTHDAY),
            Row("不在", false, EventType.ABSENCE),
            Row("オフィス", false, EventType.WORKPLACE),
            Row("自宅", false, EventType.WORKPLACE),
            Row("在宅", true, EventType.WORKPLACE),
            Row("ＡＢＳＥＮＴ", false, EventType.ABSENCE),
            // Out と of の間は NBSP (U+00A0) をわざと入れている。題全体の一致は空白に畳むので「out of office」になる
            Row("Out\u00A0of office", false, EventType.ABSENCE),
            // ooo は語に無い。空の題はどの語とも一致しない
            Row("OOO", false, EventType.EVENT),
            Row("", false, EventType.EVENT),
            Row("   ", false, EventType.EVENT),
            // 分解済みの「バ」(「ハ」+ 結合の濁点 U+3099)。合成済みとは別とみなす (#307 決めた事 6)。
            // 終日なら部分一致で誕生日になるが、分解済みは「バースデー」を含まないので普通の予定
            Row("ハ\u3099ースデー", true, EventType.EVENT),
        )
        for (r in rows) {
            val label = "「${r.title}」 allDay=${r.allDay}"
            assertEquals(r.whole, classifyEventType(r.title, r.allDay), label)
        }
    }

    private fun timed(id: String, title: String): CalendarEvent {
        val start = LocalDateTime(2026, 11, 6, 10, 0).toInstant(tokyo).toEpochMilliseconds()
        return CalendarEvent(
            id = id, calendarId = "c1", title = title, startMillis = start, endMillis = start + 3_600_000L,
            allDay = false,
        )
    }

    private fun allDay(id: String, title: String): CalendarEvent {
        val start = LocalDateTime(2026, 11, 6, 0, 0).toInstant(TimeZone.UTC).toEpochMilliseconds()
        return CalendarEvent(
            id = id, calendarId = "c1", title = title, startMillis = start, endMillis = start + 86_400_000L,
            allDay = true,
        )
    }

    private val events = listOf(
        timed("mendan", "出社して面談"),
        timed("takeaway", "Takeaway 発注締切"),
        timed("office", "オフィス"),
        allDay("zaitaku", "在宅"),
        timed("teirei", "定例"),
    )

    private fun keysOf(vararg ids: String): Set<String> =
        events.filter { it.id in ids }.map { it.instanceKey }.toSet()

    @Test
    fun `iOSが通るSharedBridgeのexpandも時刻付きを題全体の一致で予約する`() {
        // 題全体の一致で勤務場所になる時刻付きの「オフィス」と、終日の「在宅」は
        // 既定の絞り込み (勤務場所は鳴らさない) で予約されず、
        // 普通の予定になった「出社して面談」「Takeaway 発注締切」は予約される
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val req = SharedBridge.ExpandRequest(
            events = events,
            nowMillis = now.toEpochMilliseconds(),
            horizonMillis = horizon.toEpochMilliseconds(),
            zoneId = tokyo.id,
        )
        val res = json.decodeFromString(
            SharedBridge.ExpandResult.serializer(),
            SharedBridge.expand(json.encodeToString(SharedBridge.ExpandRequest.serializer(), req)),
        )
        assertEquals(keysOf("mendan", "takeaway", "teirei"), res.instances.mapNotNull { it.eventId }.toSet())
    }

    @Test
    fun `Androidが通るexpandEventsは時刻付きを題全体の一致で予約する`() {
        val out = AlarmExpander.expandEvents(events, emptyMap(), emptyMap(), emptySet(), now, horizon, zone = tokyo)
        assertEquals(keysOf("mendan", "takeaway", "teirei"), out.mapNotNull { it.eventId }.toSet())
    }
}
