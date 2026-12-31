package jp.calendaralarm.app.shared

import jp.calendaralarm.app.shared.bridge.SharedBridge
import jp.calendaralarm.app.shared.logic.DiagnosticReport
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DiagnosticReportTest {
    // 2026-11-16 08:00:05 JST
    private val generatedAt = 1794783605000L
    // 2026-11-16 07:05:09 JST
    private val at0705 = 1794780309000L
    // 2026-11-16 08:00:00 JST
    private val at0800 = 1794783600000L
    // 2026-11-16 08:30:00 JST
    private val at0830 = 1794785400000L
    // 2026-11-17 06:00:00 JST
    private val nextAt = 1794862800000L

    private fun input(
        platform: String = "android",
        log: List<DiagnosticReport.LogEntry> = emptyList(),
        knownTitles: List<String> = emptyList(),
        checks: List<DiagnosticReport.Check> = emptyList(),
    ) = DiagnosticReport.Input(
        platform = platform,
        appVersion = "0.1.0 (12)",
        osVersion = "Android 14 (API 34)",
        deviceModel = "Google Pixel 8",
        locale = "ja-JP",
        zoneId = "Asia/Tokyo",
        generatedAtMillis = generatedAt,
        muteAll = false,
        ringStatus = "READY",
        nextAlarmAtMillis = nextAt,
        checks = checks,
        log = log,
        knownTitles = knownTitles,
    )

    @Test
    fun `欄の順と形が決まっている`() {
        val text = DiagnosticReport.build(
            input(
                log = listOf(
                    DiagnosticReport.LogEntry(
                        atMillis = at0705, action = "DISMISS", detail = "ok",
                        instanceId = "sa:3:x", triggerAtMillis = at0800,
                    ),
                    DiagnosticReport.LogEntry(atMillis = at0830, action = "RESYNC", detail = "app start"),
                ),
                checks = listOf(
                    DiagnosticReport.Check("calendar", "OK"),
                    DiagnosticReport.Check("notification", "NG"),
                ),
            ),
        )
        val expected = listOf(
            "calendar-alarm diagnostic report v2",
            "generated: 2026-11-16 08:00:05",
            "platform: android",
            "app: 0.1.0 (12)",
            "os: Android 14 (API 34)",
            "device: Google Pixel 8",
            "locale: ja-JP",
            "titles: hidden",
            "mute_all: false",
            "ring_status: READY",
            "next_alarm: 2026-11-17 06:00:00",
            "last_sync: none",
            "checks:",
            "- calendar: OK",
            "- notification: NG",
            "settings:",
            "scheduled: 0 of 0 (soonest first)",
            "log: 2 entries (newest first)",
            "2026-11-16 08:30:00 RESYNC | app start",
            "2026-11-16 07:05:09 DISMISS id=sa:3:x trigger=2026-11-16 08:00:00 | ok",
        ).joinToString("\n")
        assertEquals(expected, text)
    }

    @Test
    fun `設定・予約済みの一覧・最後の同期が入り、予約は近い順で題は出ない (#481)`() {
        val text = DiagnosticReport.build(
            input(knownTitles = listOf("朝会")).copy(
                settings = listOf(
                    DiagnosticReport.Setting("default_minutes_before", "0"),
                    DiagnosticReport.Setting("import_event_reminders", "true"),
                ),
                scheduled = listOf(
                    DiagnosticReport.Scheduled(
                        id = "ev:42:b0", triggerAtMillis = at0830, kind = "EVENT",
                        minutesBefore = 0, delivery = "ALARM", eventStartMillis = at0830,
                    ),
                    DiagnosticReport.Scheduled(
                        id = "ev:42:b30", triggerAtMillis = at0800, kind = "EVENT",
                        minutesBefore = 30, delivery = "ALARM", eventStartMillis = at0830,
                    ),
                ),
                lastSyncAtMillis = at0705,
                lastSyncVia = "observer",
            ),
        )
        assertTrue(text.contains("last_sync: 2026-11-16 07:05:09 via=observer"), text)
        assertTrue(text.contains("settings:\n- default_minutes_before: 0\n- import_event_reminders: true"), text)
        assertTrue(
            text.contains(
                "scheduled: 2 of 2 (soonest first)\n" +
                    "2026-11-16 08:00:00 EVENT before=30 delivery=ALARM start=2026-11-16 08:30:00 id=ev:42:b30\n" +
                    "2026-11-16 08:30:00 EVENT before=0 delivery=ALARM start=2026-11-16 08:30:00 id=ev:42:b0",
            ),
            text,
        )
        assertFalse(text.contains("朝会"))
    }

    @Test
    fun `予約済みは上限の件数まで`() {
        val many = (0 until DiagnosticReport.MAX_SCHEDULED + 5).map {
            DiagnosticReport.Scheduled("sa:1:$it", at0800 + it * 60_000L, "STANDALONE", 0, "ALARM")
        }
        val text = DiagnosticReport.build(input().copy(scheduled = many))
        assertTrue(text.contains("scheduled: ${DiagnosticReport.MAX_SCHEDULED} of ${many.size} (soonest first)"))
    }

    @Test
    fun `次のアラームが無ければ none と書く`() {
        val text = DiagnosticReport.build(input().copy(nextAlarmAtMillis = null))
        assertTrue(text.contains("next_alarm: none"))
        assertTrue(text.contains("log: 0 entries (newest first)"))
    }

    @Test
    fun `題は必ず伏せられ title 欄と本文の題が置き換わる`() {
        val text = DiagnosticReport.build(
            input(
                log = listOf(
                    DiagnosticReport.LogEntry(
                        atMillis = at0705, action = "SNOOZE", detail = "歯医者 @11/16 08:00", title = "歯医者",
                    ),
                ),
                knownTitles = listOf("歯", "歯医者"),
            ),
        )
        assertTrue(text.contains("titles: hidden"))
        assertTrue(text.contains("title=[title] | [title] @11/16 08:00"))
        // 長い題を先に置き換えるので「歯」だけが残らない
        assertFalse(text.contains("歯"))
    }

    @Test
    fun `改行を含む題も、detail が一行になった後の形で伏せられる`() {
        // detail は一行に直してから題を置き換える。題の改行が \n でも \r\n でも、本文に残らない
        for (br in listOf("\n", "\r\n")) {
            val title = "朝の${br}会議"
            val text = DiagnosticReport.build(
                input(
                    log = listOf(
                        DiagnosticReport.LogEntry(
                            atMillis = at0705, action = "SNOOZE", detail = "$title @11/16 08:00", title = title,
                        ),
                    ),
                    knownTitles = listOf(title),
                ),
            )
            assertTrue(text.contains("title=[title] | [title] @11/16 08:00"), "改行 ${br.length} 文字: $text")
            assertFalse(text.contains("朝の"), "改行 ${br.length} 文字")
            assertFalse(text.contains("会議"), "改行 ${br.length} 文字")
        }
    }

    @Test
    fun `題が分かっている時はどの欄にも出ない`() {
        val titles = listOf("歯医者", "朝活")
        val text = DiagnosticReport.build(
            input(
                log = listOf(
                    DiagnosticReport.LogEntry(
                        atMillis = at0705, action = "ALARM_OFF",
                        detail = "単発アラーム消費で停止: 朝活 (id=3)", title = "朝活",
                    ),
                    DiagnosticReport.LogEntry(
                        atMillis = at0800, action = "MISS", detail = "歯医者 を鳴らせず", title = "歯医者",
                        instanceId = "ev:1", triggerAtMillis = at0800,
                    ),
                    // knownTitles に無くても、記録自身の title は detail からも伏せる
                    DiagnosticReport.LogEntry(atMillis = at0830, action = "ERROR", detail = "夜勤 failed", title = "夜勤"),
                ),
                knownTitles = titles,
            ),
        )
        for (t in titles + "夜勤") assertFalse(text.contains(t), "題 $t が漏れている")
        assertTrue(text.contains("| [title] (id=3)"))
    }

    @Test
    fun `記録は新しい順に300件まで`() {
        val log = (0..300).map {
            DiagnosticReport.LogEntry(atMillis = at0705 + it * 1000L, action = "SCHEDULE", detail = "n$it")
        }
        val text = DiagnosticReport.build(input(log = log))
        assertTrue(text.contains("log: 300 entries (newest first)"))
        val lines = text.lines()
        val first = lines.indexOfFirst { it.startsWith("log:") } + 1
        // 一番新しい n300 が先頭に来て、一番古い n0 が最後の行から落ちる
        assertTrue(lines[first].endsWith("| n300"))
        assertTrue(lines.last().endsWith("| n1"))
        assertFalse(lines.any { it.endsWith("| n0") })
    }

    @Test
    fun `detail の改行は空白にする`() {
        val text = DiagnosticReport.build(
            input(log = listOf(DiagnosticReport.LogEntry(atMillis = at0705, action = "ERROR", detail = "a\nb"))),
        )
        assertTrue(text.endsWith("| a b"))
    }

    @Test
    fun `題を本文に書く種類は後ろの書式だけ残す`() {
        fun detailOf(platform: String, action: String, detail: String): String {
            val text = DiagnosticReport.build(
                input(platform = platform, log = listOf(DiagnosticReport.LogEntry(at0705, action, detail))),
            )
            return text.lines().last().substringAfter("| ")
        }
        assertEquals("[title] @11/16 08:00", detailOf("ios", "MISSED", "消えた予定 @11/16 08:00"))
        assertEquals("[title] @11/16 08:00 via=lock", detailOf("ios", "DISMISS_OFFAPP", "歯医者 @11/16 08:00 via=lock"))
        assertEquals("[title] (alerting)", detailOf("ios", "FIRED", "朝会 (alerting)"))
        assertEquals("[title] (id=3)", detailOf("android", "ALARM_OFF", "単発アラーム消費で停止: 朝活 (id=3)"))
        assertEquals("[title] (通知)", detailOf("ios", "FIRED", "会議 (通知)"))
        assertEquals("予約待ち 3件", detailOf("ios", "CAPACITY_SKIP", "予約待ち 3件"))
        val kept = "通知のみ 2件: 通知が予約の一覧に無いので、アラームを残した"
        assertEquals(kept, detailOf("ios", "CAPACITY_SKIP", kept))
        // 前の版は予定の題を書いていた
        assertEquals("[title]", detailOf("ios", "CAPACITY_SKIP", "予約待ち 3件の相談"))
        // 後ろの書式に合わない時は [title] だけ
        assertEquals("[title]", detailOf("ios", "NOTIFY", "題だけ"))
    }

    @Test
    fun `題が後ろの書式と同じ形で終わっていても、題の一部を残さない`() {
        fun detailOf(action: String, detail: String, title: String? = null): String {
            val text = DiagnosticReport.build(
                input(platform = "ios", log = listOf(DiagnosticReport.LogEntry(at0705, action, detail, title = title))),
            )
            return text.lines().last().substringAfter("| ")
        }
        val title = "相談 @11/16 08:00 via=private@example.com"
        assertEquals("[title]", detailOf("DISMISS", title))
        assertEquals("[title]", detailOf("NOTIFY", title))
        assertEquals("[title]", detailOf("DISMISS_OFFAPP", title, title))
        assertEquals("[title] @11/16 09:00 via=lock", detailOf("DISMISS_OFFAPP", "$title @11/16 09:00 via=lock", title))
        assertEquals("[title] @11/16 09:00", detailOf("NOTIFY_SCHED", "$title @11/16 09:00"))
    }

    @Test
    fun `表に無い種類は本文を変えない`() {
        val text = DiagnosticReport.build(
            input(log = listOf(DiagnosticReport.LogEntry(at0705, "DISMISS", "sa:3:2026-11-16"))),
        )
        assertTrue(text.endsWith("| sa:3:2026-11-16"))
    }

    @Test
    fun `題が title や短い語でも置き換え済みの印を壊さない`() {
        val text = DiagnosticReport.build(
            input(
                log = listOf(DiagnosticReport.LogEntry(at0705, "ERROR", "title it 歯医者 failed", title = "title")),
                knownTitles = listOf("it", "歯医者"),
            ),
        )
        assertTrue(text.endsWith("| [title] [title] [title] failed"), text)
        assertFalse(text.contains("[t["))
    }

    @Test
    fun `空白だけの題では置き換えない`() {
        val text = DiagnosticReport.build(
            input(
                log = listOf(DiagnosticReport.LogEntry(at0705, "ERROR", "a b")),
                knownTitles = listOf(" ", ""),
            ),
        )
        assertTrue(text.endsWith("| a b"))
    }

    @Test
    fun `ブリッジは壊れた JSON なら空の文字列を返す`() {
        assertEquals("", SharedBridge.diagnosticReport("{"))
    }

    @Test
    fun `ブリッジは JSON から同じ文字を返す`() {
        val i = input(log = listOf(DiagnosticReport.LogEntry(at0705, "DISMISS", "ok")), knownTitles = listOf("歯医者"))
        val json = Json.encodeToString(i)
        assertEquals(DiagnosticReport.build(i), SharedBridge.diagnosticReport(json))
    }
}
