package jp.calendaralarm.app.shared

import jp.calendaralarm.app.shared.bridge.SharedBridge
import jp.calendaralarm.app.shared.logic.OverrideCarry
import jp.calendaralarm.app.shared.model.CalendarEvent
import jp.calendaralarm.app.shared.model.EventAction
import jp.calendaralarm.app.shared.model.EventOverride
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class OverrideCarryTest {
    private val hour = 3_600_000L
    private val day = 24 * hour
    private val now = 1_800_000_000_000L
    private val mute = EventOverride(action = EventAction.MUTE)
    private val thirty = EventOverride(minutesBefore = 30)

    private fun ev(id: String, start: Long, cal: String = "1", recurring: Boolean = false) = CalendarEvent(
        id = id, calendarId = cal, title = "予定$id",
        startMillis = start, endMillis = start + hour, allDay = false, recurring = recurring,
    )

    /** 再同期と同じく、読み取り範囲は今の 14 日前から 28 日先まで */
    private fun reconcile(
        overrides: Map<String, EventOverride>,
        events: List<CalendarEvent>,
        until: Long = now + 28 * day,
    ) = OverrideCarry.reconcile(overrides, events, now, day, now - 14 * day, until)

    @Test
    fun 時刻が動いた予定は指定を引き継ぐ() {
        val r = reconcile(mapOf("1:7:${now + 2 * hour}" to thirty), listOf(ev("7", now + 3 * hour)))
        assertEquals(mapOf("1:7:${now + 2 * hour}" to "1:7:${now + 3 * hour}"), r.moved)
        assertEquals(mapOf("1:7:${now + 3 * hour}" to thirty), r.overrides)
        assertEquals(emptySet(), r.dropped)
    }

    @Test
    fun 繰り返しの全部の回が同じだけずれたら早い順に引き継ぐ() {
        val old = listOf(now + hour, now + day + hour, now + 2 * day + hour)
        val overrides = mapOf("1:9:${old[0]}" to mute, "1:9:${old[1]}" to thirty, "1:9:${old[2]}" to mute)
        val events = old.map { ev("9", it + hour, recurring = true) }
        val r = reconcile(overrides, events)
        assertEquals(
            mapOf("1:9:${old[0] + hour}" to mute, "1:9:${old[1] + hour}" to thirty, "1:9:${old[2] + hour}" to mute),
            r.overrides,
        )
    }

    @Test
    fun 一日に二回の繰り返しの片方をやめても残った回に鳴らさないは付かない() {
        // 9時と11時の繰り返しから、鳴らさないにした11時をやめた。残る9時は1回目にだけ指定がある
        val nine = now + day
        val gone = nine + 2 * hour
        val overrides = mapOf("1:9:$gone" to mute, "1:9:${gone + day}" to mute, "1:9:$nine" to thirty)
        val r = reconcile(overrides, listOf(ev("9", nine, recurring = true), ev("9", nine + day, recurring = true)))
        assertEquals(emptyMap(), r.moved)
        assertEquals(overrides, r.overrides)
    }

    @Test
    fun 繰り返しをやめた予定は無くなった回の指定を残った回へ付け替えずに消す() {
        val gone = "1:9:${now + 7 * day}"
        val events = listOf(ev("9", now + hour))
        val r = ended(mapOf(gone to mute), events)
        assertEquals(emptyMap(), r.moved)
        assertEquals(setOf(gone), r.dropped)
        assertEquals(emptyMap(), r.overrides)
        // 次の再同期でも戻らない
        assertEquals(emptyMap(), reconcile(r.overrides, events).overrides)
    }

    private fun ended(overrides: Map<String, EventOverride>, events: List<CalendarEvent>) =
        OverrideCarry.reconcile(overrides, events, now, day, now - 14 * day, now + 28 * day, recurringSeries = setOf("1:9"))

    @Test
    fun 繰り返しをやめた時は残った回の指定だけを残す() {
        val kept = "1:9:${now + hour}"
        val overrides = mapOf(kept to thirty, "1:9:${now + 7 * day}" to mute, "1:9:${now + 14 * day}" to mute)
        assertEquals(mapOf(kept to thirty), ended(overrides, listOf(ev("9", now + hour))).overrides)
    }

    @Test
    fun 繰り返しが続いている間や予定が読めない時は指定を消さない() {
        val overrides = mapOf("1:9:${now + 7 * day}" to mute)
        assertEquals(overrides, ended(overrides, listOf(ev("9", now + hour, recurring = true))).overrides)
        assertEquals(overrides, ended(overrides, emptyList()).overrides)
    }

    @Test
    fun 数が合わない時は付け替えず先の回の指定は残す() {
        // 繰り返しの 1 回だけに指定があり、その回が消えた。他の回のどれに付けるか決められない
        val overrides = mapOf("1:9:${now + day}" to mute)
        val events = listOf(ev("9", now + 2 * day, recurring = true), ev("9", now + 3 * day, recurring = true))
        val r = reconcile(overrides, events)
        assertEquals(emptyMap(), r.moved)
        assertEquals(emptySet(), r.dropped)
        assertEquals(overrides, r.overrides)
    }

    @Test
    fun 終わった回の指定は消える() {
        val past = now - 3 * day
        val r = reconcile(mapOf("1:5:$past" to mute), listOf(ev("6", now + hour)))
        assertEquals(setOf("1:5:$past"), r.dropped)
        assertEquals(emptyMap(), r.overrides)
    }

    @Test
    fun 今も読めている回の指定と別の予定の指定には触らない() {
        val overrides = mapOf("1:7:${now + hour}" to mute, "2:7:${now + 5 * hour}" to thirty)
        // カレンダー 2 の予定 7 は別の予定なので、カレンダー 1 の予定 7 の指定と組にしない
        val events = listOf(ev("7", now + hour), ev("7", now + 6 * hour, cal = "3"))
        val r = reconcile(overrides, events)
        assertEquals(emptyMap(), r.moved)
        assertEquals(overrides, r.overrides)
    }

    @Test
    fun 開始が数で読めないキーは触らない() {
        val overrides = mapOf("1:7:abc" to mute)
        val r = reconcile(overrides, listOf(ev("7", now + hour)))
        assertEquals(overrides, r.overrides)
        assertEquals(emptySet(), r.dropped)
    }

    @Test
    fun 読み取り範囲から出た過去の回の指定を新しく入った先の回へ付けない() {
        // 毎月の予定: 過去の回が範囲の外へ出て、先の回が範囲に入った (数は 1 対 1 で合う)
        val past = now - 15 * day
        val future = now + 16 * day
        val r = reconcile(mapOf("1:9:$past" to mute), listOf(ev("9", future)))
        assertEquals(emptyMap(), r.moved)
        assertEquals(setOf("1:9:$past"), r.dropped)
        assertEquals(emptyMap(), r.overrides)
    }

    @Test
    fun 繰り返しの1回が消えて別の回が入っても指定を付け替えない() {
        // 指定のある回 X が消え、同じ再同期で先の回 Y が範囲に入った。残る回 A にも指定がある。
        // はぐれた指定 (X) と指定の無い回 (Y) が 1 対 1 で数は合うが、X と Y は別の回
        val a = now + day
        val x = now + 3 * day
        val y = now + 20 * day
        val overrides = mapOf("1:9:$a" to mute, "1:9:$x" to thirty)
        val events = listOf(ev("9", a, recurring = true), ev("9", y, recurring = true))
        val r = reconcile(overrides, events)
        assertEquals(emptyMap(), r.moved)
        assertEquals(overrides, r.overrides)
    }

    @Test
    fun 繰り返しで回ごとの時刻の差がそろわない時は付け替えない() {
        val a = now + day
        val b = now + 2 * day
        val overrides = mapOf("1:9:$a" to mute, "1:9:$b" to thirty)
        val events = listOf(ev("9", a + hour, recurring = true), ev("9", b + 3 * hour, recurring = true))
        val r = reconcile(overrides, events)
        assertEquals(emptyMap(), r.moved)
    }

    @Test
    fun 読み取り範囲が縮んで先の回が範囲から出ても指定を近い回へ付けない() {
        // 毎月の予定: 近い回 Y は指定無し、先の回 X は鳴らさない。設定で範囲が 28 日先から 14 日先へ縮み、X が範囲から出た
        val y = now + 3 * day
        val x = now + 33 * day
        val r = reconcile(mapOf("1:9:$x" to mute), listOf(ev("9", y)), until = now + 14 * day)
        assertEquals(emptyMap(), r.moved)
        assertEquals(emptySet(), r.dropped)
        assertEquals(mapOf("1:9:$x" to mute), r.overrides)
    }

    @Test
    fun 範囲から出た先の回が全部同じ間隔でも近い回へ付けない() {
        val x1 = now + 30 * day
        val x2 = now + 37 * day
        val events = listOf(ev("9", now + 2 * day, recurring = true), ev("9", now + 9 * day, recurring = true))
        val r = reconcile(mapOf("1:9:$x1" to mute, "1:9:$x2" to mute), events, until = now + 14 * day)
        assertEquals(emptyMap(), r.moved)
    }

    @Test
    fun 繰り返しの1回を消して別の回が1つだけ残っても指定を付けない() {
        // 毎月の予定: 今月の回 X を鳴らさないにして、X だけを消した。範囲には来月の回 Y だけが残る
        val x = now + 5 * day
        val y = now + 35 * day
        val r = reconcile(mapOf("1:9:$x" to mute), listOf(ev("9", y, recurring = true)), until = now + 42 * day)
        assertEquals(emptyMap(), r.moved)
        assertEquals(mapOf("1:9:$x" to mute), r.overrides)
    }

    /** 予定 9 の [original] の回だけが [start] へ動いた姿。Android は別の id、iOS は同じ id のこともある */
    private fun detached(id: String, start: Long, original: Long) =
        ev(id, start, recurring = true).copy(seriesId = "9", originalStartMillis = original)

    @Test
    fun 繰り返しの1回だけ動いた回は元の回の指定を引き継ぐ() {
        val x = now + day
        val to = x + 2 * hour
        val r = reconcile(
            mapOf("1:9:$x" to thirty),
            listOf(ev("9", now + 8 * day, recurring = true), detached("12", to, x)),
        )
        assertEquals(mapOf("1:9:$x" to "1:12:$to"), r.moved)
        assertEquals(mapOf("1:12:$to" to thirty.copy(originKey = "1:9:$x")), r.overrides)
        assertEquals(emptySet(), r.originAdded)
    }

    @Test
    fun 二度動いた回も元の回の印で引き継ぐ() {
        val x = now + day
        val t1 = x + hour
        val t2 = x + 2 * hour
        val marked = thirty.copy(originKey = "1:9:$x")
        val r = reconcile(mapOf("1:12:$t1" to marked), listOf(detached("12", t2, x)))
        assertEquals(mapOf("1:12:$t1" to "1:12:$t2"), r.moved)
        assertEquals(mapOf("1:12:$t2" to marked), r.overrides)
    }

    @Test
    fun 同じidのまま1回だけ動いた回も引き継ぐ() {
        val x = now + day
        val events = listOf(ev("9", now + 8 * day, recurring = true), detached("9", x + hour, x))
        val r = reconcile(mapOf("1:9:$x" to mute), events)
        assertEquals(mapOf("1:9:$x" to "1:9:${x + hour}"), r.moved)
    }

    @Test
    fun 動いた回が元の時刻へ戻ったら指定も戻り印は消える() {
        val x = now + day
        val r = reconcile(
            mapOf("1:12:${x + hour}" to mute.copy(originKey = "1:9:$x")),
            listOf(ev("9", x, recurring = true), ev("9", x + 7 * day, recurring = true)),
        )
        assertEquals(mapOf("1:9:$x" to mute), r.overrides)
    }

    @Test
    fun 動いた回に自分の指定がある時は付け替えない() {
        val x = now + day
        val to = x + 2 * hour
        val own = mute.copy(originKey = "1:9:$x")
        val overrides = mapOf("1:9:$x" to thirty, "1:12:$to" to own)
        val r = reconcile(overrides, listOf(ev("9", now + 8 * day, recurring = true), detached("12", to, x)))
        assertEquals(emptyMap(), r.moved)
        assertEquals(overrides, r.overrides)
        // その回がもう一度動いても、付いてくるのは動いた回の指定
        val again = reconcile(r.overrides, listOf(detached("12", to + hour, x)))
        assertEquals(mapOf("1:9:$x" to thirty, "1:12:${to + hour}" to own), again.overrides)
    }

    @Test
    fun 今の回に付いた指定には元の回の印を書き足す() {
        val x = now + day
        val t1 = x + hour
        val events = listOf(detached("12", t1, x))
        val r = reconcile(mapOf("1:12:$t1" to thirty), events)
        assertEquals(setOf("1:12:$t1"), r.originAdded)
        assertEquals(mapOf("1:12:$t1" to thirty.copy(originKey = "1:9:$x")), r.overrides)
        assertEquals(emptySet(), reconcile(r.overrides, events).originAdded)
    }

    @Test
    fun 範囲の外へ動いた回は範囲に入った時に引き継ぐ() {
        val x = now + day
        val to = now + 40 * day
        val rest = ev("9", now + 8 * day, recurring = true)
        val first = reconcile(mapOf("1:9:$x" to thirty), listOf(rest))
        assertEquals(emptyMap(), first.moved)
        assertEquals(emptySet(), first.dropped)
        val second = reconcile(first.overrides, listOf(rest, detached("12", to, x)), until = now + 42 * day)
        assertEquals(mapOf("1:9:$x" to "1:12:$to"), second.moved)
    }

    @Test
    fun 範囲の外へ動いた回は元の日を過ぎてから範囲に入っても引き継ぐ() {
        val x = now - 20 * day
        val to = now + 5 * day
        val rest = ev("9", now + day, recurring = true)
        val before = reconcile(mapOf("1:9:$x" to thirty), listOf(rest))
        assertEquals(emptySet(), before.dropped)
        assertEquals(emptyMap(), before.moved)
        assertEquals(mapOf("1:9:$x" to "1:12:$to"), reconcile(before.overrides, listOf(rest, detached("12", to, x))).moved)
        // ずっと残すと、終わった回の指定がたまり続ける
        assertEquals(setOf("1:9:${now - 91 * day}"), reconcile(mapOf("1:9:${now - 91 * day}" to mute), listOf(rest)).dropped)
    }

    @Test
    fun 元の回のまま読めた回に残った古い印は消す() {
        val x = now + day
        val y = now + 8 * day
        val events = listOf(ev("9", x, recurring = true), ev("9", y, recurring = true))
        val r = reconcile(mapOf("1:9:$x" to mute.copy(originKey = "1:9:$y")), events)
        assertEquals(setOf("1:9:$x"), r.originAdded)
        assertEquals(mapOf("1:9:$x" to mute), r.overrides)
        // 印を消さないと、別の回 y が動いた時に x の指定が付いていく
        val later = reconcile(r.overrides, listOf(ev("9", now + 15 * day, recurring = true), detached("12", y + hour, y)))
        assertEquals(emptyMap(), later.moved)
    }

    @Test
    fun 一回だけ動いた回があっても残りの全部の回のずれは引き継ぐ() {
        val x = now + day
        val a = now + 2 * day
        val b = now + 3 * day
        val r = reconcile(
            mapOf("1:9:$x" to mute, "1:9:$a" to thirty, "1:9:$b" to mute),
            listOf(detached("9", x + 5 * hour, x), ev("9", a + hour, recurring = true), ev("9", b + hour, recurring = true)),
        )
        assertEquals(
            mapOf(
                "1:9:${x + 5 * hour}" to mute.copy(originKey = "1:9:$x"),
                "1:9:${a + hour}" to thirty, "1:9:${b + hour}" to mute,
            ),
            r.overrides,
        )
    }

    @Test
    fun SharedBridgeのcarryOverridesは元の回の印を書き足したキーを返す() {
        val x = now + day
        val request = SharedBridge.CarryRequest(
            mapOf("1:12:${x + hour}" to thirty), listOf(detached("12", x + hour, x)), now, day, now - 14 * day, now + 28 * day,
        )
        val out = SharedBridge.carryOverrides(Json.encodeToString(SharedBridge.CarryRequest.serializer(), request))
        assertEquals(setOf("1:12:${x + hour}"), Json.decodeFromString(SharedBridge.CarryResult.serializer(), out).originAdded)
    }

    @Test
    fun SharedBridgeのcarryOverridesはreconcileと同じ結果を返す() {
        val overrides = mapOf("1:7:${now + 2 * hour}" to thirty, "1:5:${now - 3 * day}" to mute)
        val events = listOf(ev("7", now + 3 * hour))
        val request = SharedBridge.CarryRequest(overrides, events, now, day, now - 14 * day, now + 28 * day)
        val out = SharedBridge.carryOverrides(Json.encodeToString(SharedBridge.CarryRequest.serializer(), request))
        val expected = reconcile(overrides, events)
        assertEquals(
            SharedBridge.CarryResult(expected.overrides, expected.moved, expected.dropped),
            Json.decodeFromString(SharedBridge.CarryResult.serializer(), out),
        )
    }

    @Test
    fun SharedBridgeのcarryOverridesは読めないJSONで空文字を返す() {
        assertEquals("", SharedBridge.carryOverrides("{"))
    }

    @Test
    fun SharedBridgeのcarryOverridesは繰り返しだったキーを渡す() {
        val gone = "1:9:${now + 7 * day}"
        val request = SharedBridge.CarryRequest(
            mapOf(gone to mute), listOf(ev("9", now + hour)), now, day, now - 14 * day, now + 28 * day, setOf("1:9"),
        )
        val out = SharedBridge.carryOverrides(Json.encodeToString(SharedBridge.CarryRequest.serializer(), request))
        assertEquals(setOf(gone), Json.decodeFromString(SharedBridge.CarryResult.serializer(), out).dropped)
    }
}
