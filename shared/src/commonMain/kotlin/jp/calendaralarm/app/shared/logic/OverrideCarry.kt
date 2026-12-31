package jp.calendaralarm.app.shared.logic

import jp.calendaralarm.app.shared.model.CalendarEvent
import jp.calendaralarm.app.shared.model.EventOverride

/**
 * 予定ごとの指定 (鳴らさない・何分前など) を、予定の時刻が動いても引き継ぐ (#243)。
 *
 * 指定のキーは instanceKey (「カレンダー:予定:開始」) なので、時刻が動くとキーが変わり指定が外れる。
 * 再同期で読んだ予定と突き合わせ、次のように整える。指定を別の回へ付け間違えると、
 * 利用者が見てもいない回が鳴らなくなるので、確かな時だけ付け替える。
 * - はぐれた指定: 指定が付いているのに、今は同じキーの回が無いもの
 * - 引き継ぎ (どれかの時だけ。上から順に見る):
 *   - 元の回の印の一致: 繰り返しの 1 回だけが動いた時。カレンダーが元の予定と元の開始を返すので、
 *     印 ([CalendarEvent.occurrenceKey]) が指定の印 ([EventOverride.originKey]。無ければキー) と同じ回へ付け替える。
 *     時刻や数で推さず一致だけで決まるので、下の範囲と終わった回の線は見ない
 *   - 1 回だけの予定: 繰り返しでない予定 ([CalendarEvent.recurring] が false) で、今の回が 1 つ、はぐれた指定も 1 つ。
 *     繰り返しの予定は、1 回を消したり動かしたりすると残った別の回が 1 つだけ範囲に残ることがあり、
 *     その回へ付け替えると利用者が決めていない回が鳴らなくなるので、この形では付け替えない
 *   - 繰り返しの全体のずれ: 同じ「カレンダー:予定」の今の回が全部指定無しで、はぐれた指定と同じ数あり、
 *     開始の早い順に組にした時の時刻の差が全部同じ
 *   繰り返しの 1 回が消えて別の回が読み取り範囲に入った時などは、どれがどれか決められないので付け替えない
 * - 印の一致のほかで付け替えるのは、開始が今回の読み取り範囲 ([fromMillis], [untilMillis]) の中のはぐれた指定だけ。
 *   範囲の外のはぐれた指定は、動いたのではなく範囲から出ただけかもしれない
 *   (設定で読み取り範囲が縮んだ時など)。範囲の外の先の回の指定は、触らずに残す
 * - 開始が [keepPastMillis] より前のはぐれた指定 (終わった回) は、印が一致しなければ付け替えず、消す。
 *   繰り返しが続いている予定だけは [KEEP_MOVED_MILLIS] の間残す。1 回だけ読み取り範囲より先へ動いた回は、
 *   範囲に入るまで消えた回と見分けられない。続いているかは、今回の読み取り範囲にその繰り返しの回があるかで見る。
 *   年に1回の繰り返しのように範囲に1回も無い時は、終わった予定と見分けられないので消す
 *
 * NOTE: 動いた回が、同じ予定の別の回があった時刻へちょうど重なり、id も同じだった時 (iOS) は、
 * キーが同じなので、その時刻に付いていた指定がそのまま残る
 *
 * WHY: 繰り返しをやめて 1 回だけになった予定では、無くなった回の指定を残った回へ付け替えずに消す。
 * 付け替えると、鳴らさないと決めていない回が鳴らなくなる ([recurringSeries] で前の姿を渡した時だけ分かる)
 *
 * カレンダーの読み取りに成功した時だけ呼ぶこと (失敗時に呼ぶと全部がはぐれて見える)。
 */
object OverrideCarry {
    data class Result(
        /** 付け替えた後の指定。展開にはこれを使う */
        val overrides: Map<String, EventOverride>,
        /** 古いキー → 新しいキー */
        val moved: Map<String, String>,
        /** 消すキー (終わった回と、繰り返しをやめて無くなった回の指定) */
        val dropped: Set<String>,
        /** 今の回に付いたまま、印 ([EventOverride.originKey]) を今の値に書き直したキー (印が要らなくなれば null にする) */
        val originAdded: Set<String> = emptySet(),
    )

    fun reconcile(
        overrides: Map<String, EventOverride>,
        events: List<CalendarEvent>,
        nowMillis: Long,
        keepPastMillis: Long,
        fromMillis: Long,
        untilMillis: Long,
        /** 前に読んだ時に繰り返しだった (かもしれない) 予定の「カレンダー:予定」 */
        recurringSeries: Set<String> = emptySet(),
    ): Result {
        val currentKeys = events.map { it.instanceKey }.toSet()
        // はぐれた指定。開始が数で読めないキーは触らない
        val orphans = overrides.keys
            .filter { it !in currentKeys }
            .mapNotNull { key -> startOf(key)?.let { Triple(key.substringBeforeLast(':'), it, key) } }
        val moved = mutableMapOf<String, String>()
        val byOccurrence = events.sortedByDescending { it.startMillis }.associateBy { it.occurrenceKey }
        // WHY: 元の回と動いた後の回の両方に指定が残ることがある。また動いた時は、動いた後の回の指定を優先する
        orphans.map { it.third }.sortedBy { overrides.getValue(it).originKey == null }.forEach { key ->
            val target = byOccurrence[overrides.getValue(key).originKey ?: key]?.instanceKey ?: return@forEach
            if (target !in overrides && target !in moved.values) moved[key] = target
        }
        val carried = moved.values.toSet()
        val unmatchedBySeries = events
            .filter { it.instanceKey !in overrides && it.instanceKey !in carried }
            .groupBy { "${it.calendarId}:${it.id}" }

        val endedRecurrence = mutableSetOf<String>()
        val cutoff = nowMillis - keepPastMillis
        val seriesInstances = events.groupBy { "${it.calendarId}:${it.id}" }
        orphans.filter { it.third !in moved && it.second >= cutoff && it.second >= fromMillis && it.second < untilMillis }
            .groupBy { it.first }.forEach { (series, list) ->
            val instances = seriesInstances[series].orEmpty()
            if (series in recurringSeries && instances.isNotEmpty() && instances.none { it.recurring }) {
                endedRecurrence += list.map { it.third }
                return@forEach
            }
            val all = instances.filter { it.instanceKey !in carried }
            val targets = unmatchedBySeries[series].orEmpty().sortedBy { it.startMillis }
            val sorted = list.sortedBy { it.second }
            val single = all.size == 1 && !all.single().recurring && sorted.size == 1 && targets.size == 1
            val wholeShift = sorted.size >= 2 && targets.size == all.size && targets.size == sorted.size &&
                sorted.zip(targets).map { (o, ev) -> ev.startMillis - o.second }.distinct().size == 1
            if (!single && !wholeShift) return@forEach
            sorted.zip(targets).forEach { (orphan, ev) -> moved[orphan.third] = ev.instanceKey }
        }
        val dropped = orphans
            .filter { (series, start, key) ->
                val repeats = seriesInstances[series].orEmpty().any { it.recurring }
                key !in moved && (start < (if (repeats) nowMillis - KEEP_MOVED_MILLIS else cutoff) || key in endedRecurrence)
            }
            .map { it.third }
            .toSet()
        val marks = events.associate { ev -> ev.instanceKey to ev.occurrenceKey.takeIf { it != ev.instanceKey } }
        // WHY: 動いた後の回へ直接付けた指定にも印が無いと、その回が次に動いた時に見分けられない。
        // 古い印を残すと、その印の回が後で動いた時に、別の回の指定が付いていく
        val originAdded = overrides.keys
            .filter { key -> key in marks && marks[key] != overrides.getValue(key).originKey }
            .toSet()
        val result = overrides.toMutableMap()
        moved.forEach { (old, new) -> result.remove(old)?.let { result[new] = it.copy(originKey = marks[new]) } }
        originAdded.forEach { key -> result[key] = overrides.getValue(key).copy(originKey = marks[key]) }
        dropped.forEach { result.remove(it) }
        return Result(result, moved, dropped, originAdded)
    }

    private const val KEEP_MOVED_MILLIS = 90 * 86_400_000L

    private fun startOf(key: String): Long? =
        key.substringAfterLast(':', "").toLongOrNull()
}
