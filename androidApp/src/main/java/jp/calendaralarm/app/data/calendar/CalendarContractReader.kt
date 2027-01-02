package jp.calendaralarm.app.data.calendar

import android.content.ContentUris
import android.content.Context
import android.provider.CalendarContract
import jp.calendaralarm.app.R
import jp.calendaralarm.app.shared.model.Availability
import jp.calendaralarm.app.shared.model.CalendarEvent
import jp.calendaralarm.app.shared.model.CalendarSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * CalendarContract リーダー。
 * 繰り返しイベントは InstancesContract が個別回に展開して返すため、
 * こちら側で RRULE を解釈する必要がない。
 */
class CalendarContractReader(private val context: Context) {

    /** GoogleCalendarTypes 等、連携レイヤが使う Application Context。 */
    fun appContext(): Context = context

    suspend fun calendars(): List<CalendarSource> = withContext(Dispatchers.IO) {
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.CALENDAR_COLOR,
            CalendarContract.Calendars.IS_PRIMARY,
            CalendarContract.Calendars.VISIBLE,
        )
        val out = mutableListOf<CalendarSource>()
        context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            projection, null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                // VISIBLE=0 のカレンダーも予定は取得されるため、
                // 鳴動は起きるのに設定画面で制御不可にならないよう全件返す
                out += CalendarSource(
                    id = c.getLong(0).toString(),
                    name = c.getString(1) ?: c.getString(2) ?: context.getString(R.string.calendar_default_name),
                    accountName = c.getString(2) ?: "",
                    color = c.getInt(3),
                    isPrimary = c.getInt(4) == 1,
                )
            }
        }
        out
    }

    /**
     * 設定の鍵を作る列だけを読む (#268)。[calendars] とは別の問い合わせにして、列が無い端末でも
     * カレンダー一覧の読み取りを巻き込まない。読めなければ (権限なし・列が無い端末・提供元の失敗) null。
     */
    suspend fun calendarIdentities(): List<CalendarIdentity>? = withContext(Dispatchers.IO) {
        try {
            val projection = arrayOf(
                CalendarContract.Calendars._ID,
                CalendarContract.Calendars.ACCOUNT_TYPE,
                CalendarContract.Calendars.ACCOUNT_NAME,
                CalendarContract.Calendars._SYNC_ID,
                CalendarContract.Calendars.NAME,
                CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            )
            val out = mutableListOf<CalendarIdentity>()
            val cursor = context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                projection, null, null, null,
            )
            cursor?.use { c ->
                while (c.moveToNext()) {
                    out += CalendarIdentity(
                        id = c.getLong(0).toString(),
                        accountType = c.getString(1) ?: "",
                        accountName = c.getString(2) ?: "",
                        syncId = c.getString(3),
                        name = c.getString(4),
                        displayName = c.getString(5),
                    )
                }
            }
            // 問い合わせが null のカーソルを返す時は「カレンダーが0件」でなく「読めなかった」。空の一覧にすると
            // 保存済みのミュートが当たらないまま予約してしまう
            cursor ?: return@withContext null
            out.toList()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 権限なし・列が無い端末のほか、提供元が落ちた時なども null。呼び出し側は「読めなかった」として扱う
            null
        }
    }

    /** [beginMillis, endMillis) に重なるイベントを繰り返し展開込みで返す。 */
    suspend fun events(beginMillis: Long, endMillis: Long): List<CalendarEvent> = withContext(Dispatchers.IO) {
        val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, beginMillis)
        ContentUris.appendId(builder, endMillis)
        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS,
            CalendarContract.Instances.ORGANIZER,
            CalendarContract.Instances.AVAILABILITY,
            // 繰り返しの予定か (#243)。予定ごとの指定の引き継ぎで、1 回だけの予定と見分けるのに使う
            CalendarContract.Instances.RRULE,
            CalendarContract.Instances.RDATE,
            CalendarContract.Instances.ORIGINAL_ID,
            CalendarContract.Instances.ORIGINAL_INSTANCE_TIME,
        )
        val out = mutableListOf<CalendarEvent>()
        val baseEventIds = mutableSetOf<Long>()
        // 招待判定にカレンダー所有者アカウントが要るので先に拾う
        val accountByCal = calendars().associate { it.id to it.accountName }
        context.contentResolver.query(
            builder.build(), projection, null, null,
            "${CalendarContract.Instances.BEGIN} ASC",
        )?.use { c ->
            while (c.moveToNext()) {
                val eventId = c.getLong(0)
                val calId = c.getLong(1).toString()
                val begin = c.getLong(5)
                val selfStatus = c.getInt(8)
                val organizer = c.getString(9)
                val detached = !c.isNull(13) && !c.isNull(14)
                baseEventIds += eventId
                out += CalendarEvent(
                    // 繰り返し回を区別するため instanceKey には開始時刻が入る
                    id = eventId.toString(),
                    calendarId = calId,
                    title = c.getString(2) ?: "",
                    description = c.getString(3) ?: "",
                    location = c.getString(4) ?: "",
                    startMillis = begin,
                    endMillis = c.getLong(6),
                    allDay = c.getInt(7) == 1,
                    inviteStatus = selfStatusToInvite(
                        selfStatus, organizer, accountByCal[calId],
                    ),
                    availability = availabilityOf(c.getInt(10)),
                    recurring = !c.getString(11).isNullOrEmpty() || !c.getString(12).isNullOrEmpty() ||
                        !c.isNull(13),
                    seriesId = if (detached) c.getString(13) else null,
                    originalStartMillis = if (detached) c.getLong(14) else null,
                )
            }
        }
        // カレンダー側リマインダーを基底イベントIDで一括取得し各回へ配る
        val reminders = eventReminders(baseEventIds)
        // Google Calendar API の iCalUID 照合用に UID_2445 を基底イベント単位で拾う
        val uids = eventUids(baseEventIds)
        out.map {
            it.copy(
                calendarReminderMinutes = reminders[it.id.toLongOrNull()] ?: emptyList(),
                iCalUID = uids[it.id.toLongOrNull()],
            )
        }
    }

    /** CalendarContract の AVAILABILITY 値を予定あり／なしへ写す (#79)。仮 (TENTATIVE) は予定ありとして扱う。 */
    private fun availabilityOf(v: Int): Availability = when (v) {
        CalendarContract.Events.AVAILABILITY_BUSY -> Availability.BUSY
        CalendarContract.Events.AVAILABILITY_FREE -> Availability.FREE
        CalendarContract.Events.AVAILABILITY_TENTATIVE -> Availability.TENTATIVE
        else -> Availability.UNKNOWN
    }

    /**
     * [instanceKey] (`calendarId:eventId:startMillis`) の回がカレンダーにまだあるか。
     * 削除の確認だけに使う軽い問い合わせで、リマインダーや UID は読まない。
     * 読めなければ null (権限なし・提供元の失敗・キーの形が違う)。「読めたが、その回は無い」が false
     */
    suspend fun eventInstanceExists(instanceKey: String): Boolean? = withContext(Dispatchers.IO) {
        val parts = instanceKey.split(":")
        if (parts.size != 3) return@withContext null
        val calendarId = parts[0].toLongOrNull() ?: return@withContext null
        val eventId = parts[1].toLongOrNull() ?: return@withContext null
        val begin = parts[2].toLongOrNull() ?: return@withContext null
        try {
            // Instances は [begin, end) に重なる回を返す。開始ちょうどの回を含む最小の窓で引く
            val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(builder, begin)
            ContentUris.appendId(builder, begin + 1)
            val cursor = context.contentResolver.query(
                builder.build(),
                arrayOf(
                    CalendarContract.Instances.EVENT_ID,
                    CalendarContract.Instances.CALENDAR_ID,
                    CalendarContract.Instances.BEGIN,
                ),
                null, null, null,
            ) ?: return@withContext null
            cursor.use { c ->
                while (c.moveToNext()) {
                    if (c.getLong(0) == eventId && c.getLong(1) == calendarId && c.getLong(2) == begin) {
                        return@withContext true
                    }
                }
            }
            false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /**
     * [instanceKey] の回が「消された」と言い切れる時だけ true。鳴っている最中の鳴動を止める判断に使う。
     * 時刻を動かした回も [eventInstanceExists] は false になるが、動かしただけの予定の鳴動を黙らせると
     * 気づけないので、予定の行が消えた・削除の印が付いた・取り消された時に限る。
     * カレンダーの行ごと無い時 (アカウントを外した・提供元の作り直し) と、読めない時は false
     */
    suspend fun eventInstanceDeleted(instanceKey: String): Boolean = withContext(Dispatchers.IO) {
        if (eventInstanceExists(instanceKey) != false) return@withContext false
        val (calendarId, eventId, begin) = instanceKey.split(":")
        try {
            val resolver = context.contentResolver
            val hasCalendar = resolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(CalendarContract.Calendars._ID),
                "${CalendarContract.Calendars._ID} = ?", arrayOf(calendarId), null,
            )?.use { it.moveToFirst() } ?: return@withContext false
            if (!hasCalendar) return@withContext false
            val eventGone = resolver.query(
                CalendarContract.Events.CONTENT_URI,
                arrayOf(CalendarContract.Events.DELETED, CalendarContract.Events.STATUS),
                "${CalendarContract.Events._ID} = ?", arrayOf(eventId), null,
            )?.use { c -> !c.moveToFirst() || c.getInt(0) == 1 || isCanceled(c, 1) }
                ?: return@withContext false
            if (eventGone) return@withContext true
            // 繰り返しの 1 回だけを消すと、元の予定は残り、その回を取り消す例外の行ができる
            resolver.query(
                CalendarContract.Events.CONTENT_URI,
                arrayOf(CalendarContract.Events.STATUS),
                "${CalendarContract.Events.ORIGINAL_ID} = ? AND " +
                    "${CalendarContract.Events.ORIGINAL_INSTANCE_TIME} = ?",
                arrayOf(eventId, begin), null,
            )?.use { c -> c.moveToFirst() && isCanceled(c, 0) } ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    private fun isCanceled(c: android.database.Cursor, column: Int): Boolean =
        !c.isNull(column) && c.getInt(column) == CalendarContract.Events.STATUS_CANCELED

    /** Events テーブルから基底イベントID群の UID_2445 (iCalUID) を一括取得する。 */
    private suspend fun eventUids(eventIds: Set<Long>): Map<Long, String> =
        withContext(Dispatchers.IO) {
            if (eventIds.isEmpty()) return@withContext emptyMap()
            val out = mutableMapOf<Long, String>()
            eventIds.chunked(200).forEach { chunk ->
                val selection = "${CalendarContract.Events._ID} IN (" +
                    chunk.joinToString(",") + ")"
                context.contentResolver.query(
                    CalendarContract.Events.CONTENT_URI,
                    arrayOf(
                        CalendarContract.Events._ID,
                        CalendarContract.Events.UID_2445,
                    ),
                    selection, null, null,
                )?.use { c ->
                    while (c.moveToNext()) {
                        val uid = c.getString(1)
                        if (!uid.isNullOrEmpty()) out[c.getLong(0)] = uid
                    }
                }
            }
            out
        }

    /**
     * 出席ステータス → InviteStatus。主催者=カレンダー所有者自身の予定は
     * 「招待」ではないので null を返す (フィルタ対象外)。
     */
    private fun selfStatusToInvite(
        status: Int,
        organizer: String?,
        calendarAccount: String?,
    ): jp.calendaralarm.app.shared.model.InviteStatus? {
        if (status == CalendarContract.Attendees.ATTENDEE_STATUS_NONE) return null
        if (organizer != null && calendarAccount != null &&
            organizer.equals(calendarAccount, ignoreCase = true)
        ) return null
        return when (status) {
            CalendarContract.Attendees.ATTENDEE_STATUS_ACCEPTED ->
                jp.calendaralarm.app.shared.model.InviteStatus.ACCEPTED
            CalendarContract.Attendees.ATTENDEE_STATUS_TENTATIVE ->
                jp.calendaralarm.app.shared.model.InviteStatus.TENTATIVE
            CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED ->
                jp.calendaralarm.app.shared.model.InviteStatus.DECLINED
            CalendarContract.Attendees.ATTENDEE_STATUS_INVITED ->
                jp.calendaralarm.app.shared.model.InviteStatus.NEEDS_ACTION
            else -> null
        }
    }

    /**
     * Reminders テーブルから基底イベントID群の通知分数を取得する。
     * MINUTES=-1 (MINUTES_DEFAULT) は「システム既定」を意味し、実値は端末に
     * 依存するためここでは解決せず -1 のまま返す (展開側でユーザー設定の既定分数に
     * 置き換える。明示の通知と基点が違うので生値が要る, #382)。METHOD が DEFAULT/ALERT 以外 (EMAIL/SMS) の行は
     * 端末が通知を処理しないため取り込まない。-1 以外の負値は未定義として捨てる。
     */
    private suspend fun eventReminders(eventIds: Set<Long>): Map<Long, List<Int>> =
        withContext(Dispatchers.IO) {
            if (eventIds.isEmpty()) return@withContext emptyMap()
            val out = mutableMapOf<Long, MutableList<Int>>()
            // EVENT_ID IN (...) のバッチ。ID が多いと URI 長制限に触れるため 200 件ずつ。
            eventIds.chunked(200).forEach { chunk ->
                val selection = "${CalendarContract.Reminders.EVENT_ID} IN (" +
                    chunk.joinToString(",") + ")"
                context.contentResolver.query(
                    CalendarContract.Reminders.CONTENT_URI,
                    arrayOf(
                        CalendarContract.Reminders.EVENT_ID,
                        CalendarContract.Reminders.MINUTES,
                        CalendarContract.Reminders.METHOD,
                    ),
                    selection, null, null,
                )?.use { c ->
                    while (c.moveToNext()) {
                        val method = c.getInt(2)
                        if (method != CalendarContract.Reminders.METHOD_DEFAULT &&
                            method != CalendarContract.Reminders.METHOD_ALERT
                        ) continue
                        val minutes = c.getInt(1)
                        // -1 (MINUTES_DEFAULT) は意味のある値なので通す。それ以外の負値は捨てる
                        if (minutes < 0 && minutes != CalendarContract.Reminders.MINUTES_DEFAULT) continue
                        val id = c.getLong(0)
                        out.getOrPut(id) { mutableListOf() } += minutes
                    }
                }
            }
            out
        }

}
