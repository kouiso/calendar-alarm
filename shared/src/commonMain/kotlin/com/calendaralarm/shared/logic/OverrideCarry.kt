package com.calendaralarm.shared.logic

import com.calendaralarm.shared.model.CalendarEvent
import com.calendaralarm.shared.model.EventOverride
import kotlin.math.abs

/**
 * 予定ごとの指定 (鳴らさない・何分前など) を、予定の時刻が動いても引き継ぐ (#243)。
 *
 * 指定のキーは instanceKey (「カレンダー:予定:開始」) なので、時刻が動くとキーが変わり指定が外れる。
 * 再同期で読んだ予定と突き合わせ、次のように整える。指定を別の回へ付け間違えると、
 * 利用者が見てもいない回が鳴らなくなるので、確かな時だけ付け替える。
 * - はぐれた指定: 指定が付いているのに、今は同じキーの回が無いもの
 * - 引き継ぎ (どちらかの時だけ):
 *   - 1 回だけの予定: 繰り返しでない予定 ([CalendarEvent.recurring] が false) で、今の回が 1 つ、はぐれた指定も 1 つ。
 *     繰り返しの予定は、1 回を消したり動かしたりすると残った別の回が 1 つだけ範囲に残ることがあり、
 *     その回へ付け替えると利用者が決めていない回が鳴らなくなるので、この形では付け替えない
 *   - 繰り返しの全体のずれ: 同じ「カレンダー:予定」の今の回が、はぐれた指定と同じ数あり、
 *     開始の早い順に組にした時の時刻の差が全部同じ。新しい回に先に指定が付いていても数えるが、
 *     その時は [isPlainMove] も満たす時だけ。先に付いた指定は [fill] で残す
 *   繰り返しの 1 回が消えて別の回が読み取り範囲に入った時などは、どれがどれか決められないので付け替えない
 * - 付け替えるのは、開始が今回の読み取り範囲 ([fromMillis], [untilMillis]) の中のはぐれた指定だけ。
 *   範囲の外のはぐれた指定は、動いたのではなく範囲から出ただけかもしれない
 *   (設定で読み取り範囲が縮んだ時など)。範囲の外の先の回の指定は、触らずに残す
 * - 開始が [keepPastMillis] より前のはぐれた指定 (終わった回) は付け替えず、消す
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
        val unmatchedBySeries = events
            .filter { it.instanceKey !in overrides }
            .groupBy { "${it.calendarId}:${it.id}" }

        val moved = mutableMapOf<String, String>()
        val endedRecurrence = mutableSetOf<String>()
        val cutoff = nowMillis - keepPastMillis
        val seriesInstances = events.groupBy { "${it.calendarId}:${it.id}" }
        orphans.filter { it.second >= cutoff && it.second >= fromMillis && it.second < untilMillis }
            .groupBy { it.first }.forEach { (series, list) ->
            val all = seriesInstances[series].orEmpty()
            if (series in recurringSeries && all.isNotEmpty() && all.none { it.recurring }) {
                endedRecurrence += list.map { it.third }
                return@forEach
            }
            val targets = unmatchedBySeries[series].orEmpty().sortedBy { it.startMillis }
            val sorted = list.sortedBy { it.second }
            val single = all.size == 1 && !all.single().recurring && sorted.size == 1 && targets.size == 1
            val instances = all.sortedBy { it.startMillis }
            val wholeShift = sorted.size >= 2 && instances.size == sorted.size &&
                sorted.zip(instances).map { (o, ev) -> ev.startMillis - o.second }.distinct().size == 1 &&
                (targets.size == all.size || isPlainMove(sorted.map { it.second }, instances.map { it.startMillis }))
            if (!single && !wholeShift) return@forEach
            sorted.zip(instances).forEach { (orphan, ev) -> moved[orphan.third] = ev.instanceKey }
        }
        val dropped = orphans
            .filter { it.third !in moved && (it.second < cutoff || it.third in endedRecurrence) }
            .map { it.third }
            .toSet()
        val result = overrides.toMutableMap()
        moved.forEach { (old, new) ->
            result.remove(old)?.let { older -> result[new] = result[new]?.let { fill(it, older) } ?: older }
        }
        dropped.forEach { result.remove(it) }
        return Result(result, moved, dropped)
    }

    /**
     * 動いた後の回に先に付いた指定 [newer] の、選んでいない項目を前の指定 [older] で埋める。
     *
     * WHY: 動作だけは埋めない。前の回の「鳴らさない」を写すと、いま触った回が黙って鳴らなくなる
     */
    fun fill(newer: EventOverride, older: EventOverride): EventOverride = newer.copy(
        minutesBefore = newer.minutesBefore ?: older.minutesBefore,
        extraOffsets = newer.extraOffsets ?: older.extraOffsets,
    )

    /**
     * 全部の回が、時刻だけ少し動いたと言い切れるか。どちらも同じ長さで、早い順。
     *
     * WHY: 指定のある回は、前からある別の回かもしれない (月曜と火曜の繰り返しから火曜だけをやめた時など)。
     * 日付がずれた形と、となりの回の方が近い形は見分けられないので、付け替えない側に倒す
     */
    private fun isPlainMove(old: List<Long>, new: List<Long>): Boolean {
        val shift = new.first() - old.first()
        val gap = (old.zipWithNext() + new.zipWithNext()).minOf { (a, b) -> b - a }
        return shift % DAY_MILLIS != 0L && abs(shift) < gap / 2
    }

    private const val DAY_MILLIS = 86_400_000L

    private fun startOf(key: String): Long? =
        key.substringAfterLast(':', "").toLongOrNull()
}
