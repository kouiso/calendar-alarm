package jp.calendaralarm.app.data.calendar

import jp.calendaralarm.app.data.db.CalendarPrefEntity

/** カレンダーを端末をまたいで見分ける材料 (#268)。id は端末の行番号 (Calendars._ID) */
data class CalendarIdentity(
    val id: String,
    val accountType: String,
    val accountName: String,
    val syncId: String?,
    val name: String?,
    val displayName: String?,
)

/**
 * カレンダーごとの設定の行を、今の端末のカレンダーへ結び付ける (#268)。
 * 設定の鍵は端末の行番号ではなく「アカウントの種類・アカウント名・カレンダーの識別子」。
 * Android の型を使わない純粋な Kotlin。DB には触らず、書き直す分を [Result.rewrites] で返す。
 */
object CalendarPrefBinding {
    /** 鍵の区切り (U+001F)。アカウント名や表示名に現れない */
    const val SEP = "\u001F"

    /** "<アカウントの種類>SEP<アカウント名>SEP<S:同期用の ID | N:内部名 | D:表示名>" */
    fun keyOf(c: CalendarIdentity): String {
        val ident = when {
            !c.syncId.isNullOrEmpty() -> "S:${c.syncId}"
            !c.name.isNullOrEmpty() -> "N:${c.name}"
            else -> "D:${c.displayName.orEmpty()}"
        }
        return c.accountType + SEP + c.accountName + SEP + ident
    }

    /** 鍵の識別子の種類 ('S'・'N'・'D')。旧形式 (id:) や読めない鍵は null */
    internal fun kindOf(key: String): Char? {
        if (key.startsWith(CalendarPrefEntity.LEGACY_PREFIX)) return null
        val parts = key.split(SEP, limit = 3)
        if (parts.size < 3) return null
        val kind = parts[2].firstOrNull() ?: return null
        return if (kind == 'S' || kind == 'N' || kind == 'D') kind else null
    }

    /** [row] は結び付けた後の行 (calendarId は今の行番号)。[stored] は DB にある行。違えば書き直しが要る */
    data class Bound(val row: CalendarPrefEntity, val stored: CalendarPrefEntity)

    data class Result(val bound: Map<String, Bound>) {
        /** 今の行番号 → 設定の行 */
        val byCalendarId: Map<String, CalendarPrefEntity> get() = bound.mapValues { it.value.row }

        /** DB へ書き直す分 */
        val rewrites: List<Bound> get() = bound.values.filter { it.row != it.stored }
    }

    /** 識別子の強さ。S (同期用の ID) > N (内部名) > D (表示名) */
    private fun rank(kind: Char): Int = when (kind) {
        'S' -> 2
        'N' -> 1
        else -> 0
    }

    private fun sameAccountOrUnset(row: CalendarPrefEntity, c: CalendarIdentity): Boolean =
        (row.accountType.isEmpty() && row.accountName.isEmpty()) ||
            (row.accountType == c.accountType && row.accountName == c.accountName)

    /** 控えの行番号のカレンダーへ、鍵を書き直して引き継いでよいか */
    private fun mayTakeOver(row: CalendarPrefEntity, c: CalendarIdentity): Boolean {
        val rowKind = kindOf(row.calendarKey) ?: return sameAccountOrUnset(row, c)
        if (row.accountType != c.accountType || row.accountName != c.accountName) return false
        val newKind = kindOf(keyOf(c)) ?: return false
        // 同じ種類の S・N どうしは鍵が違えば別のカレンダー。
        // 識別子が弱くなる向き (S→N・S→D・N→D) も、行番号の使い回しと見分けが付かないので引き継がない。
        // 表示名の変更 (D→D) と、後から強い識別子が付く向き (D→N・D→S・N→S) だけ拾う
        if (rowKind == newKind) return rowKind == 'D'
        // N→S は、控えの内部名が今の内部名と同じ時だけ。違えば行番号の使い回しで別のカレンダー
        // (内部名が違う S のカレンダーへ設定が移ってしまう)
        if (rowKind == 'N' && newKind == 'S') return identOf(row.calendarKey) == c.name
        return rank(newKind) > rank(rowKind)
    }

    /** 鍵の識別子の中身 ("N:work" なら "work")。読めない鍵は null */
    private fun identOf(key: String): String? =
        key.split(SEP, limit = 3).getOrNull(2)?.drop(2)

    /**
     * [setCalendarPref] が保存に使う鍵。[calendarId] の鍵が今の別のカレンダーと同じ (重なる) 時は、
     * 共有の鍵へ書くと次の結び付けで両方に効いてしまうので、このカレンダー専用の旧形式の鍵へ保存する。
     * [calendars] が null か空 (読めなかった) の時は、行番号の持ち主が確かめられないので、このカレンダー専用の旧形式の鍵へ保存する
     * (記録の行番号が指す共有の行を上書きすると、読み取りが戻った後に別のカレンダーへ設定が移る)。
     * 重ならなければ端末をまたいで変わらない鍵に移す
     */
    fun saveKey(calendarId: String, calendars: List<CalendarIdentity>?, current: CalendarPrefEntity?): String {
        if (calendars.isNullOrEmpty()) return CalendarPrefEntity.legacyKey(calendarId)
        val fallback = current?.calendarKey ?: CalendarPrefEntity.legacyKey(calendarId)
        val identity = calendars.firstOrNull { it.id == calendarId } ?: return fallback
        val key = keyOf(identity)
        // 重なる時は共有の行を使わず、このカレンダー専用の旧形式の鍵へ保存する (共有の行は他のカレンダーが使い続ける)
        return if (calendars.count { keyOf(it) == key } > 1) CalendarPrefEntity.legacyKey(calendarId) else key
    }

    fun bind(rows: List<CalendarPrefEntity>, calendars: List<CalendarIdentity>): Result {
        val sorted = calendars.sortedBy { it.id.toLongOrNull() ?: Long.MAX_VALUE }
        val rowsByKey = rows.associateBy { it.calendarKey }
        val bound = LinkedHashMap<String, Bound>()
        val used = HashSet<String>()
        val firstSeen = HashSet<String>()

        // 1 段目: 鍵が同じカレンダーに付ける。同じ鍵が複数あれば全部に同じ行を付け、書き直すのは最初の 1 件だけ
        val keyCounts = sorted.groupingBy { keyOf(it) }.eachCount()
        for (c in sorted) {
            val key = keyOf(c)
            // 自分専用の行 (setCalendarPref が重なる間に旧形式の鍵で保存した物) は共有の行より先に使う。
            // 重なりが片方の削除で解けた後も、共有の行が残っていれば専用の行を使い続ける
            // (共有の行へ戻すと、重なっている間に変えた設定が外れる)。
            // 共有の行が無い旧形式の行は、従来どおり 2 段目で鍵へ移す
            val overlapped = (keyCounts[key] ?: 0) > 1
            val own = (if (overlapped || key in rowsByKey) rowsByKey[CalendarPrefEntity.legacyKey(c.id)] else null)
                // 専用の行が持つアカウントが今のカレンダーと違えば、行番号が別のアカウントへ使い回された行なので使わない
                ?.takeIf { sameAccountOrUnset(it, c) }
            if (own != null) {
                bound[c.id] = Bound(row = own.copy(calendarId = c.id), stored = own)
                used += own.calendarKey
                continue
            }
            val r = rowsByKey[key] ?: continue
            val moved = r.copy(calendarId = c.id)
            bound[c.id] = Bound(row = moved, stored = if (firstSeen.add(key)) r else moved)
            used += key
        }

        // 2 段目: 控えの行番号が同じで、まだ行を持たないカレンダーへ引き継ぎ、鍵を書き直す
        val candidates = rows.mapNotNull { r ->
            if (r.calendarKey in used || r.calendarId.isEmpty()) return@mapNotNull null
            val c = sorted.firstOrNull { it.id == r.calendarId } ?: return@mapNotNull null
            if (c.id in bound || !mayTakeOver(r, c)) null else r to c
        }
        // 新しい鍵を今のカレンダーが複数で共有する時は、書き直すと次の 1 段目で全部に同じ行が付いてしまう。
        // 引き継ぎ候補の行が 1 件でも (他のカレンダーに行が無くても) 書き直さず、行番号のまま各カレンダーに付ける
        val newKeyCount = sorted.groupingBy { keyOf(it) }.eachCount()
        for ((r, c) in candidates) {
            if (c.id in bound) continue
            if ((newKeyCount[keyOf(c)] ?: 0) > 1) {
                bound[c.id] = Bound(row = r, stored = r)
            } else {
                bound[c.id] = Bound(
                    row = r.copy(calendarKey = keyOf(c), accountType = c.accountType, accountName = c.accountName),
                    stored = r,
                )
            }
            used += r.calendarKey
        }

        // 3 段目: 一覧にその行番号が無い行は今までどおり行番号で効かせる (書き直さない)
        for (r in rows) {
            if (r.calendarKey in used || r.calendarId.isEmpty()) continue
            if (sorted.any { it.id == r.calendarId } || r.calendarId in bound) continue
            bound[r.calendarId] = Bound(row = r, stored = r)
            used += r.calendarKey
        }
        return Result(bound)
    }
}
