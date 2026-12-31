package jp.calendaralarm.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface ScheduledInstanceDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(items: List<ScheduledInstanceEntity>)

    /** 復元後の初期化用 (#269)。予約の行は端末と時刻に結びつく。 */
    @Query("DELETE FROM scheduled_instances")
    suspend fun deleteAll()

    @Query("SELECT * FROM scheduled_instances WHERE state = 'PENDING'")
    suspend fun pending(): List<ScheduledInstanceEntity>

    @Query("SELECT * FROM scheduled_instances WHERE state = 'PENDING' ORDER BY triggerAtMillis ASC")
    fun pendingFlow(): Flow<List<ScheduledInstanceEntity>>

    /** 時刻のアラーム1件の、これから鳴る行と鳴っている行 (#280) */
    @Query("SELECT * FROM scheduled_instances WHERE state IN ('PENDING', 'FIRED') AND standaloneAlarmId = :alarmId ORDER BY triggerAtMillis ASC")
    suspend fun liveForAlarm(alarmId: Long): List<ScheduledInstanceEntity>

    @Query("SELECT * FROM scheduled_instances WHERE id = :id")
    suspend fun byId(id: String): ScheduledInstanceEntity?

    /** 通知アラームの鎖: [id] 自身とそのスヌーズの子 (`id:snz*`)。id は 16 進 (先頭に '-' が付くことがある) だけなので LIKE の記号は混ざらない (#371)。 */
    @Query("SELECT * FROM scheduled_instances WHERE id = :id OR id LIKE :id || ':snz%'")
    suspend fun chainOf(id: String): List<ScheduledInstanceEntity>

    /** 1行だけの監視。鳴動画面が全件取得せずに自分の状態変化を追うのに使う。 */
    @Query("SELECT * FROM scheduled_instances WHERE id = :id")
    fun byIdFlow(id: String): Flow<ScheduledInstanceEntity?>

    @Query("SELECT * FROM scheduled_instances")
    suspend fun all(): List<ScheduledInstanceEntity>

    @Query("UPDATE scheduled_instances SET state = :state WHERE id = :id")
    suspend fun setState(id: String, state: String)

    /** FIRED 化は PENDING/FIRED からのみ。DISMISSED 等の終端を発火で上書きしない (更新行数を返す)。 */
    @Query("UPDATE scheduled_instances SET state = 'FIRED' WHERE id = :id AND state IN ('PENDING', 'FIRED')")
    suspend fun setFiredIfPending(id: String): Int

    /** 生存中 (PENDING/FIRED) の行だけを DISMISSED にする。停止・スヌーズ済みの終端は上書きしない (更新行数を返す)。 */
    @Query("UPDATE scheduled_instances SET state = 'DISMISSED' WHERE id = :id AND state IN ('PENDING', 'FIRED')")
    suspend fun setDismissedIfLive(id: String): Int

    /**
     * 置き換えの終端化を1トランザクションで行う。
     * 先行だけ DISMISSED 化された状態でプロセスが死ぬと、firedWithinGrace が拾える
     * FIRED 行がどちらにも残らず (後発の AlarmManager 発火は消費済み)、鳴るべき
     * アラームが無鳴動で終わる。トランザクションが丸ごと戻った場合は先行が
     * FIRED のまま残るので、復旧は先行を再鳴動する (無鳴動より安全側)。
     */
    /** 生存中 (PENDING/FIRED) の行だけを MISSED にする。停止・スヌーズ済みの行は上書きしない (更新行数を返す)。 */
    @Query("UPDATE scheduled_instances SET state = 'MISSED' WHERE id = :id AND state IN ('PENDING', 'FIRED')")
    suspend fun setMissedIfLive(id: String): Int

    /** 鳴動時刻が [cutoff] より前の PENDING 行だけを MISSED にする。読んだ後に動いた行は上書きしない (更新行数を返す)。 */
    @Query("UPDATE scheduled_instances SET state = 'MISSED' WHERE id = :id AND state = 'PENDING' AND triggerAtMillis < :cutoff")
    suspend fun setMissedIfOverduePending(id: String, cutoff: Long): Int

    /** 生存中 (PENDING/FIRED) の行だけを CANCELLED にする。停止・スヌーズ済みの行は上書きしない (更新行数を返す)。 */
    @Query("UPDATE scheduled_instances SET state = 'CANCELLED' WHERE id = :id AND state IN ('PENDING', 'FIRED')")
    suspend fun setCancelledIfLive(id: String): Int

    /** PENDING の行だけを SKIPPED にする (更新行数を返す)。 */
    @Query("UPDATE scheduled_instances SET state = 'SKIPPED' WHERE id = :id AND state = 'PENDING'")
    suspend fun setSkippedIfPending(id: String): Int

    /** 鳴動中だった行 (FIRED) だけを鳴動待ち (PENDING) に戻す。停止・スヌーズ済みの終端は戻さない (更新行数を返す)。 */
    @Query("UPDATE scheduled_instances SET state = 'PENDING' WHERE id = :id AND state = 'FIRED'")
    suspend fun setPendingIfFired(id: String): Int

    /** 鳴動中 (FIRED) の行だけを MISSED にする。先に停止された終端は上書きしない (更新行数を返す, #149)。 */
    @Query("UPDATE scheduled_instances SET state = 'MISSED' WHERE id = :id AND state = 'FIRED'")
    suspend fun setMissedIfFired(id: String): Int

    /** 鳴ったが片付いていない行 (FIRED)。途中で途切れた鳴動の鳴らし直しに使う。 */
    @Query("SELECT * FROM scheduled_instances WHERE state = 'FIRED' AND triggerAtMillis > :since AND triggerAtMillis <= :now ORDER BY triggerAtMillis ASC")
    suspend fun firedBetween(since: Long, now: Long): List<ScheduledInstanceEntity>

    /** 鳴動猶予内の最新 FIRED 行。鳴動中プロセスキル後の再起動が拾う。 */
    @Query("SELECT * FROM scheduled_instances WHERE state = 'FIRED' AND triggerAtMillis > :since ORDER BY triggerAtMillis DESC LIMIT 1")
    suspend fun latestFiredSince(since: Long): ScheduledInstanceEntity?

    @Query("SELECT * FROM scheduled_instances ORDER BY triggerAtMillis ASC")
    fun allFlow(): Flow<List<ScheduledInstanceEntity>>

    /** 終了状態の行を発火時刻で掃除する (PENDING は触らない)。 */
    @Query("DELETE FROM scheduled_instances WHERE state != 'PENDING' AND triggerAtMillis < :before")
    suspend fun pruneTerminal(before: Long)

    /** 単発アラームの消費リセット用: 特定アラームの終端行だけを消す (PENDING は触らない)。 */
    @Query("DELETE FROM scheduled_instances WHERE standaloneAlarmId = :alarmId AND state != 'PENDING'")
    suspend fun deleteTerminalByAlarmId(alarmId: Long)
}

@Dao
interface StandaloneAlarmDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(alarm: StandaloneAlarmEntity): Long

    @Query("SELECT * FROM standalone_alarms ORDER BY hour, minute")
    fun allFlow(): Flow<List<StandaloneAlarmEntity>>

    @Query("SELECT * FROM standalone_alarms")
    suspend fun all(): List<StandaloneAlarmEntity>

    @Query("SELECT * FROM standalone_alarms WHERE id = :id")
    suspend fun byId(id: Long): StandaloneAlarmEntity?

    @Query("DELETE FROM standalone_alarms WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface CalendarPrefDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(pref: CalendarPrefEntity)

    @Query("SELECT * FROM calendar_prefs")
    fun allFlow(): Flow<List<CalendarPrefEntity>>

    @Query("SELECT * FROM calendar_prefs")
    suspend fun all(): List<CalendarPrefEntity>

    /** 結び付けの書き直しの直前に読み直す (#268)。読んだ後に画面から変えられた行を上書きしないため */
    @Query("SELECT * FROM calendar_prefs WHERE calendarKey = :key")
    suspend fun byKey(key: String): CalendarPrefEntity?

    @Query("DELETE FROM calendar_prefs WHERE calendarKey = :key")
    suspend fun delete(key: String)

    /** 復元後の初期化用 (#268)。行番号の控えは別の端末の物 */
    @Query("UPDATE calendar_prefs SET calendarId = ''")
    suspend fun clearCalendarIds()

    /** 復元後の初期化用 (#268)。旧形式の行は別の端末では結び付けられない */
    @Query("DELETE FROM calendar_prefs WHERE calendarKey LIKE 'id:%'")
    suspend fun deleteLegacy()
}

@Dao
interface EventOverrideDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(override: EventOverrideEntity)

    @Query("SELECT * FROM event_overrides")
    suspend fun all(): List<EventOverrideEntity>

    @Query("SELECT * FROM event_overrides")
    fun allFlow(): Flow<List<EventOverrideEntity>>

    @Query("DELETE FROM event_overrides WHERE instanceKey = :key")
    suspend fun delete(key: String)

    /** 復元後の初期化用 (#269)。予定ごとの指定は端末の予定 ID に結びつくので、別端末へは持ち越さない。 */
    @Query("DELETE FROM event_overrides")
    suspend fun deleteAll()
}

@Dao
interface AuditLogDao {
    @Insert
    suspend fun insert(log: AuditLogEntity)

    @Query("SELECT * FROM audit_log ORDER BY atMillis DESC LIMIT :limit")
    fun recentFlow(limit: Int): Flow<List<AuditLogEntity>>

    /** 診断の共有用に、新しい順の記録を一度だけ読む (#286)。 */
    @Query("SELECT * FROM audit_log ORDER BY atMillis DESC LIMIT :limit")
    suspend fun recentList(limit: Int): List<AuditLogEntity>

    /** 種類で絞ってから件数を切る (再同期などの記録に押し出されて鳴動の記録が消えないように) */
    @Query("SELECT * FROM audit_log WHERE action IN (:actions) ORDER BY atMillis DESC LIMIT :limit")
    fun recentByActionsFlow(actions: List<String>, limit: Int): Flow<List<AuditLogEntity>>

    /** その種類で一番最後に書いた1行。時計が戻っても新しい物を取れるよう、時刻ではなく書いた順 (id) で選ぶ (#481) */
    @Query("SELECT * FROM audit_log WHERE action = :action ORDER BY id DESC LIMIT 1")
    suspend fun latestByAction(action: String): AuditLogEntity?

    /**
     * 鳴動時刻が since 以降の「鳴らず」を予約ごとに1件で数える。
     * 予約の行は単発アラームを使い直すと消えるので、30日残るこのログで数える。
     * 同じ予約が複数の経路から鳴らずと記録されても1件にする
     */
    @Query("SELECT COUNT(DISTINCT instanceId) FROM audit_log WHERE action = 'MISS' AND triggerAtMillis >= :since")
    fun missedSinceFlow(since: Long): Flow<Int>

    /** [ids] の行に付いた [action] の記録のうち一番新しい時刻。無ければ null (#371)。 */
    @Query("SELECT MAX(atMillis) FROM audit_log WHERE action = :action AND instanceId IN (:ids)")
    suspend fun latestAtMillis(action: String, ids: List<String>): Long?

    @Query("DELETE FROM audit_log WHERE atMillis < :before")
    suspend fun prune(before: Long)
}
