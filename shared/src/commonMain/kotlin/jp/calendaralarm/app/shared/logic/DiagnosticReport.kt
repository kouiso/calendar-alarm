package jp.calendaralarm.app.shared.logic

import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable

/**
 * 診断の画面から共有する「記録と端末の状態」の文字を作る (#286)。
 * Android と iOS で同じ形にするため shared に置く。予定の題は持ち主の決定で必ず伏せる (残す選択肢は作らない)。
 * 題を書く種類の記録は [TITLE_IN_DETAIL] の表で決まっており、題がもう無い予定の記録でも漏れない。
 */
object DiagnosticReport {
    const val FORMAT_VERSION = 2
    /** 予約済みの一覧に出す件数の上限 */
    const val MAX_SCHEDULED = 50
    const val MAX_LOG_ENTRIES = 300
    const val MASK = "[title]"

    /**
     * 記録の detail に予定の題を書く種類 (OS ごと)。ここに入る種類は detail を [MASK] と後ろの決まった書式だけにする。
     * 記録を書く所 (AlarmRepository.audit など) で detail に題を書く種類を足したら、ここにも足すこと
     */
    val TITLE_IN_DETAIL: Map<String, Set<String>> = mapOf(
        "android" to setOf("ALARM_OFF"),
        "ios" to setOf(
            "DISMISS", "DISMISS_OFFAPP", "FIRED", "FIRED_UNCONFIRMED", "MISSED",
            "NOTIFY_SCHED", "CAPACITY_SKIP", "ALARM_OFF", "NOTIFY",
        ),
    )

    /** [TITLE_IN_DETAIL] のうち、題の後ろに何も書かない種類 */
    private val TITLE_ONLY = setOf("DISMISS", "NOTIFY")

    // 通知 は iOS の記録の書式で画面の文言ではない (scripts/hardcoded-ja/check.mjs の ALLOWLIST に理由つきで登録済み)
    /** 題の後ろに付く決まった書式 (` @M/d HH:mm` と任意の ` via=…`、または ` (alerting)`・` (通知)`・` (id=数字)`)。 */
    val TITLE_DETAIL_TAIL: Regex = Regex("""( @\d{1,2}/\d{1,2} \d{2}:\d{2}( via=\S+)?| \((alerting|通知|id=\d+)\))$""")

    /** 予約待ちの件数の記録。題を含まない決まった文 */
    private val CAPACITY_COUNT = Regex("""予約待ち \d+件|通知のみ \d+件: 通知が予約の一覧に無いので、アラームを残した""")

    private val LINE_BREAK = Regex("""\r\n|\r|\n""")

    @Serializable
    data class Check(val key: String, val state: String)

    /** 鳴らし方の設定1つ (#481)。値は人と AI がそのまま読める短い文字 */
    @Serializable
    data class Setting(val key: String, val value: String)

    /**
     * 予約済みの鳴動1件 (#481)。題は持たない (id は予定の内部キーで題を含まない)。
     * @property minutesBefore 予定の開始の何分前か (アプリの既定・カレンダーの通知のどちらから来たかは設定と合わせて読む)
     */
    @Serializable
    data class Scheduled(
        val id: String,
        val triggerAtMillis: Long,
        val kind: String,
        val minutesBefore: Int,
        val delivery: String,
        val eventStartMillis: Long? = null,
    )

    @Serializable
    data class LogEntry(
        val atMillis: Long,
        val action: String,
        val detail: String,
        val instanceId: String? = null,
        val triggerAtMillis: Long? = null,
        val title: String? = null,
    )

    @Serializable
    data class Input(
        /** `android` または `ios` */
        val platform: String,
        val appVersion: String,
        val osVersion: String,
        val deviceModel: String,
        val locale: String,
        val zoneId: String,
        val generatedAtMillis: Long,
        val muteAll: Boolean,
        /** `RingStatus.Kind` の名前 */
        val ringStatus: String,
        val nextAlarmAtMillis: Long? = null,
        val checks: List<Check> = emptyList(),
        val log: List<LogEntry> = emptyList(),
        /** detail の中から [MASK] へ置き換える題 (記録自身の title も自動で含める) */
        val knownTitles: List<String> = emptyList(),
        /** 鳴らし方の設定 (#481) */
        val settings: List<Setting> = emptyList(),
        /** 予約済みの鳴動 (#481) */
        val scheduled: List<Scheduled> = emptyList(),
        /** 最後に予約を作り直した時刻と経路 (#481)。経路は ResyncRoute の値 */
        val lastSyncAtMillis: Long? = null,
        val lastSyncVia: String? = null,
    )

    fun build(input: Input): String {
        val zone = TimeZone.of(input.zoneId)
        // 長い題から先に置き換える (別の題の一部になっている題が先に消えて、長い題が残るのを避ける)
        val titles = (input.knownTitles + input.log.mapNotNull { it.title })
            .flatMap { listOf(it, oneLine(it)) }
            .filter { it.isNotBlank() }
            .distinct()
            .sortedByDescending { it.length }
        val entries = input.log.sortedByDescending { it.atMillis }.take(MAX_LOG_ENTRIES)
        val inDetail = TITLE_IN_DETAIL[input.platform].orEmpty()

        val lines = mutableListOf(
            "calendar-alarm diagnostic report v$FORMAT_VERSION",
            "generated: ${format(input.generatedAtMillis, zone)}",
            "platform: ${input.platform}",
            "app: ${input.appVersion}",
            "os: ${input.osVersion}",
            "device: ${input.deviceModel}",
            "locale: ${input.locale}",
            "titles: hidden",
            "mute_all: ${input.muteAll}",
            "ring_status: ${input.ringStatus}",
            "next_alarm: ${input.nextAlarmAtMillis?.let { format(it, zone) } ?: "none"}",
            "last_sync: ${input.lastSyncAtMillis?.let { format(it, zone) } ?: "none"}" +
                (input.lastSyncVia?.let { " via=${oneLine(it)}" } ?: ""),
            "checks:",
        )
        input.checks.forEach { lines += "- ${it.key}: ${it.state}" }
        lines += "settings:"
        input.settings.forEach { lines += "- ${it.key}: ${maskTitles(oneLine(it.value), titles)}" }
        val scheduled = input.scheduled.sortedBy { it.triggerAtMillis }.take(MAX_SCHEDULED)
        lines += "scheduled: ${scheduled.size} of ${input.scheduled.size} (soonest first)"
        for (r in scheduled) {
            val sb = StringBuilder("${format(r.triggerAtMillis, zone)} ${r.kind} before=${r.minutesBefore} delivery=${r.delivery}")
            r.eventStartMillis?.let { sb.append(" start=").append(format(it, zone)) }
            sb.append(" id=").append(maskTitles(oneLine(r.id), titles))
            lines += sb.toString()
        }
        lines += "log: ${entries.size} entries (newest first)"
        for (e in entries) {
            val sb = StringBuilder("${format(e.atMillis, zone)} ${e.action}")
            e.instanceId?.let { sb.append(" id=").append(it) }
            e.triggerAtMillis?.let { sb.append(" trigger=").append(format(it, zone)) }
            if (e.title != null) sb.append(" title=").append(MASK)
            val detail = oneLine(e.detail)
            val shown = if (e.action in inDetail) {
                maskTitleDetail(e.action, detail, e.title?.let(::oneLine))
            } else {
                maskTitles(detail, titles)
            }
            sb.append(" | ").append(shown)
            lines += sb.toString()
        }
        return lines.joinToString("\n")
    }

    /**
     * 題を書く種類の detail を [MASK] と後ろの決まった書式だけにする。書式に合わなければ [MASK] だけ。
     * WHY: 題そのものが「 @11/16 08:00 via=…」のように終わる事がある。[title] が分かる記録では題より後ろだけを見て、
     * 題しか書かない種類では後ろを残さない
     */
    internal fun maskTitleDetail(action: String, detail: String, title: String?): String {
        if (action in TITLE_ONLY) return MASK
        // WHY: 前の版は同じ種類に予定の題を書いていた。全体が決まった文と同じ時だけ残す
        if (action == "CAPACITY_SKIP") return detail.takeIf(CAPACITY_COUNT::matches) ?: MASK
        val rest = if (!title.isNullOrBlank() && detail.startsWith(title)) detail.substring(title.length) else detail
        return MASK + (TITLE_DETAIL_TAIL.find(rest)?.value ?: "")
    }

    /**
     * detail の中の題を元の文字列の上で一度に [MASK] へ置き換える。位置ごとに一番長い題を選び、重ならない。
     * 順に replace すると、短い題が [MASK] の中身 (`title` など) や別の題を壊すため一度で行う。
     * [titles] は長い順に並んでいること
     */
    internal fun maskTitles(detail: String, titles: List<String>): String {
        if (titles.isEmpty()) return detail
        val sb = StringBuilder()
        var i = 0
        while (i < detail.length) {
            val hit = titles.firstOrNull { detail.startsWith(it, i) }
            if (hit != null) {
                sb.append(MASK)
                i += hit.length
            } else {
                sb.append(detail[i])
                i++
            }
        }
        return sb.toString()
    }

    private fun oneLine(s: String): String = s.replace(LINE_BREAK, " ")

    /** `yyyy-MM-dd HH:mm:ss`。LocalDateTime.toString() は秒が0の時に省くので自前で0詰めする */
    private fun format(millis: Long, zone: TimeZone): String {
        val t = Instant.fromEpochMilliseconds(millis).toLocalDateTime(zone)
        fun p(n: Int, w: Int = 2) = n.toString().padStart(w, '0')
        return "${p(t.year, 4)}-${p(t.month.number)}-${p(t.day)} ${p(t.hour)}:${p(t.minute)}:${p(t.second)}"
    }
}
