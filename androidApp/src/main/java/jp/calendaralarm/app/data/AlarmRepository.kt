package jp.calendaralarm.app.data

import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import jp.calendaralarm.app.data.calendar.CalendarContractReader
import jp.calendaralarm.app.data.calendar.GoogleLinkCheck
import jp.calendaralarm.app.data.calendar.CalendarIdentity
import jp.calendaralarm.app.data.calendar.CalendarPrefBinding
import jp.calendaralarm.app.data.db.AppDatabase
import jp.calendaralarm.app.data.db.AuditLogEntity
import jp.calendaralarm.app.data.db.CalendarPrefEntity
import jp.calendaralarm.app.data.db.EventOverrideEntity
import jp.calendaralarm.app.data.db.ScheduledInstanceEntity
import jp.calendaralarm.app.data.db.StandaloneAlarmEntity
import jp.calendaralarm.app.engine.AlarmScheduler
import jp.calendaralarm.app.engine.StopConfirmNotice
import jp.calendaralarm.app.engine.StopConfirmPolicy
import jp.calendaralarm.app.shared.logic.AlarmExpander
import jp.calendaralarm.app.shared.logic.ResyncRoute
import jp.calendaralarm.app.shared.logic.RingRecord
import jp.calendaralarm.app.shared.logic.ScheduleReconciler
import jp.calendaralarm.app.shared.logic.SilenceReason
import jp.calendaralarm.app.shared.model.AccountSetting
import jp.calendaralarm.app.shared.model.AlarmInstance
import jp.calendaralarm.app.shared.model.AlarmKind
import jp.calendaralarm.app.shared.model.AlarmRule
import jp.calendaralarm.app.shared.model.AlarmState
import jp.calendaralarm.app.shared.model.CalendarEvent
import jp.calendaralarm.app.shared.model.CalendarSource
import jp.calendaralarm.app.shared.model.EventAction
import jp.calendaralarm.app.shared.model.EventOverride
import jp.calendaralarm.app.shared.model.EventTypeFilter
import jp.calendaralarm.app.shared.model.InviteFilter
import jp.calendaralarm.app.shared.model.RepeatMode
import jp.calendaralarm.app.shared.model.StandaloneAlarm
import androidx.room.withTransaction
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

/**
 * 鳴動ドメインの統合リポジトリ。
 * 「理想状態の展開 → 差分 → AlarmManager/DB への適用」を一手に引き受ける。
 */
private fun String?.toOffsets(): List<Int> =
    this?.split(',')?.mapNotNull { it.trim().toIntOrNull() }?.filter { it > 0 } ?: emptyList()

private fun List<Int>.toCsv(): String = distinct().sorted().joinToString(",")

/** 状態か種類が読めない行は null (その行は判定に使わない) */
private fun ScheduledInstanceEntity.toRowOrNull(): ScheduleReconciler.Row? =
    runCatching { ScheduleReconciler.Row(toInstance(), AlarmState.valueOf(state)) }.getOrNull()

class AlarmRepository(
    private val db: AppDatabase,
    private val scheduler: AlarmScheduler,
    private val calendarReader: CalendarContractReader,
    private val settings: SettingsRepository,
    private val hasCalendarPermission: () -> Boolean,
    private val appScope: CoroutineScope,
    /** 予約が変わった時の呼び出し (ウィジェット更新用)。 */
    private val onScheduleChanged: (suspend () -> Unit)? = null,
    /** 期限切れが MISSED 化された件数の通知 (missed 通知用)。 */
    private val onMissed: (suspend (Int) -> Unit)? = null,
    /**
     * 復元直後の削除 (#269) が済むまで [resync] を待たせる門。
     * 作る時に渡すので、Application.onCreate より先に始まった resync (前のプロセスから残った SyncWorker など) も待つ
     */
    internal val restoreGate: Deferred<Unit>? = null,
    /** 止めた後の確認と鳴り直しを予約した時 (#483)。確認の通知と画面を出す */
    private val onStopConfirmArmed: (suspend (StopConfirmNotice) -> Unit)? = null,
    /** 確認を待つ必要が無くなった時 (確認した・鳴り直した・上限に達した, #483)。引数は鎖の元の id。確認の通知を消す */
    private val onStopConfirmCleared: (suspend (String) -> Unit)? = null,
    /** 鳴っている最中に親の予定が消された時 (#567)。引数は鳴動の id。その鳴動だけを止める */
    private val onRingingEventDeleted: (suspend (String) -> Unit)? = null,
) {
    // 自動スヌーズ・手動スヌーズ・停止の状態遷移を一つずつ通す (#145)
    private val ringTransitionLock = Mutex()
    // WHY: 再同期が重なると、古い時刻を読んだ方が後から書いて、新しい保存の予約に古い予約を足す。
    // ringTransitionLock はこの中で取る。逆の順では取らない。通信はこの外で済ませる (保存が待たされるため)
    private val rebookLock = Mutex()
    // 自動スヌーズで作った子 (親 id → 子 id と作った時刻)。直後に届いた停止で子ごと取り消す
    private val autoSnoozedChildren = ConcurrentHashMap<String, Pair<String, Long>>()
    // 自動スヌーズと停止の重なりと、保存の時刻を測る時計。テストで時刻を決めるための差込口
    internal var nowMillis: () -> Long = System::currentTimeMillis

    // ---- Google Calendar eventType 取得 ----

    /**
     * Google連携済みアカウントの Calendar API から eventType を引き、
     * iCalUID で照合して各イベントの googleEventType を埋める。
     * 未連携・トークン失効・API失敗・型なしイベントはそのまま残し
     * (resolveEventType がタイトル判定にフォールバックする)。
     */
    private suspend fun enrichWithGoogleTypes(
        events: List<jp.calendaralarm.app.shared.model.CalendarEvent>,
        appSettings: ScheduleSettings,
        beginMillis: Long,
        endMillis: Long,
    ): List<jp.calendaralarm.app.shared.model.CalendarEvent> {
        val types = fetchGoogleTypes(appSettings, beginMillis, endMillis)
        return events.withGoogleTypes(types)
    }

    /** iCalUID → eventType。連携したアカウントごとに引いて合わせる (#74)。1アカウントの失敗で他を捨てない */
    private suspend fun fetchGoogleTypes(
        appSettings: ScheduleSettings,
        beginMillis: Long,
        endMillis: Long,
    ): Map<String, String> {
        val generation = settings.googleLinkGeneration()
        val checks = appSettings.googleAccountEmails.associateWith { fetchEventTypes(it, beginMillis, endMillis) }
        if (checks.isNotEmpty()) recordGoogleLinks(checks, generation)
        return checks.values.filterIsInstance<GoogleLinkCheck.Fetched>().fold(emptyMap()) { acc, c -> acc + c.types }
    }

    private suspend fun recordGoogleLinks(checks: Map<String, GoogleLinkCheck>, generation: Int) {
        val broken = checks.filterValues { it is GoogleLinkCheck.AuthExpired || it is GoogleLinkCheck.AccountMissing }.keys
        val ok = checks.filterValues { it is GoogleLinkCheck.Fetched }.keys
        // WHY: 知らせの印を書けないだけで、読めた予定の予約まで止めない
        runCatching { settings.updateGoogleLinkBroken(broken, ok, generation) }
            .onFailure { Log.w(TAG, "連携の状態を書けない: ${it.javaClass.simpleName}") }
        currentCoroutineContext().ensureActive()
    }

    private fun List<CalendarEvent>.withGoogleTypes(types: Map<String, String>): List<CalendarEvent> =
        if (types.isEmpty()) this else map { ev -> types[ev.iCalUID]?.let { ev.copy(googleEventType = it) } ?: ev }

    /** Calendar API の読み取り (アカウント・開始・終わり)。試験で通信を置き換えるための差込口 */
    internal var fetchEventTypes: suspend (String, Long, Long) -> GoogleLinkCheck = { email, begin, end ->
        jp.calendaralarm.app.data.calendar.GoogleCalendarTypes
            .fetchEventTypes(calendarReader.appContext(), email, begin, end)
    }

    // ---- 参照 ----

    // WHY: 今すぐ鳴らす予約が断られても、見逃しの記録を残すため行は PENDING のままにする。鳴ると見せないよう、予約できたかを別に覚える (#280)
    private val standaloneAccepted = MutableStateFlow<Map<String, Boolean>>(emptyMap())

    private fun noteAccepted(instance: AlarmInstance, accepted: Boolean) {
        if (instance.standaloneAlarmId != null) standaloneAccepted.update { it + (instance.id to accepted) }
    }

    private val resyncs = MutableStateFlow(0)

    /** 再同期が終わるたびに変わる。開いたままの画面が、動いた予定を読み直すのに使う */
    val resyncCount: StateFlow<Int> = resyncs.asStateFlow()

    private val manualSyncState = MutableStateFlow(ManualSyncStatus())

    /** 手動の取り込み直しの状態。予定と設定の画面が同じ物を見る (#222) */
    val manualSync: StateFlow<ManualSyncStatus> = manualSyncState.asStateFlow()

    /** 手動の取り込み直しを始める。走っている最中なら何もせず false を返す */
    fun requestManualSync(): Boolean {
        do {
            val before = manualSyncState.value
            if (before.phase == ManualSyncStatus.Phase.RUNNING) return false
        } while (!manualSyncState.compareAndSet(before, before.copy(phase = ManualSyncStatus.Phase.RUNNING)))
        slowManualSyncTold.set(false)
        // WHY: 順番を待つ間に自動の再同期が予約を変えると、この回は「変更はありません」になる
        val changesBefore = bookingChanges.get()
        // WHY: 画面のスコープで走らせると、画面を離れた時に取り消しだけ済んで予約が済んでいない状態で止まる
        appScope.launch {
            val began = TimeSource.Monotonic.markNow()
            val result = runCatching { resync("manual") }
            currentCoroutineContext().ensureActive()
            result.exceptionOrNull()?.let { e ->
                // WHY: 記録も同じ DB に書く。DB の失敗でここも投げると、走っている印のまま固まる
                runCatching { audit("ERROR", "manual resync: ${e.javaClass.simpleName}") }
            }
            // WHY: すぐ終わった時に、走っている印がちらついて見えないようにする
            delay(MANUAL_SYNC_MIN_RUNNING - began.elapsedNow())
            manualSyncState.value = ManualSyncStatus(
                phase = when (result.getOrNull()?.calendar) {
                    ResyncResult.CalendarRead.OK ->
                        if (result.getOrNull()?.refusedIds.isNullOrEmpty()) ManualSyncStatus.Phase.DONE else ManualSyncStatus.Phase.REFUSED
                    ResyncResult.CalendarRead.NO_PERMISSION -> ManualSyncStatus.Phase.NO_CALENDAR_PERMISSION
                    ResyncResult.CalendarRead.FAILED -> ManualSyncStatus.Phase.CALENDAR_UNREADABLE
                    null -> ManualSyncStatus.Phase.FAILED
                },
                finishedAtMillis = nowMillis(),
                changed = bookingChanges.get() != changesBefore,
                // WHY: 許可のせいでない時に許可を確かめさせると、直らない所を探し続ける
                refusedForPermission = !scheduler.canScheduleExact(),
            )
        }
        return true
    }

    /** 予約を変えた再同期の回数 */
    private val bookingChanges = AtomicInteger()

    // WHY: 結果はプロセスが生きている間残る。「知らせた」を画面が持つと、画面を開き直した時に古い結果をまた知らせる
    private val toldManualSyncAt = AtomicReference<Long?>(null)
    private val slowManualSyncTold = AtomicBoolean(false)

    /** [finishedAtMillis] に終わった回を、もう知らせたか */
    fun manualSyncTold(finishedAtMillis: Long): Boolean = toldManualSyncAt.get() == finishedAtMillis

    /** [finishedAtMillis] に終わった回を「知らせた」にする。初めてなら true */
    fun claimManualSyncNotice(finishedAtMillis: Long): Boolean =
        toldManualSyncAt.getAndSet(finishedAtMillis) != finishedAtMillis

    /** 今の回が長引いている事を「知らせた」にする。初めてなら true */
    fun claimSlowManualSyncNotice(): Boolean = slowManualSyncTold.compareAndSet(false, true)

    private val eventSwitchState = MutableStateFlow(EventSwitches())

    /** 押した行のスイッチ。タブを替えて戻っても、押した後の値を見せるために画面の外で持つ (#222) */
    val eventSwitches: StateFlow<EventSwitches> = eventSwitchState.asStateFlow()

    private val eventSwitchNoticeState = MutableStateFlow(emptyList<EventSwitchNotice>())

    /** 最後まで済まなかった変更の知らせ。先頭から1つずつ出し、出し終えたら [finishEventSwitchNotice] で外す */
    val eventSwitchNotices: StateFlow<List<EventSwitchNotice>> = eventSwitchNoticeState.asStateFlow()

    private val toldEventSwitch = AtomicReference<EventSwitchNotice?>(null)

    /** [notice] を、もう知らせたか */
    fun eventSwitchTold(notice: EventSwitchNotice): Boolean = toldEventSwitch.get() === notice

    /** [notice] を「知らせた」にする。初めてなら true */
    fun claimEventSwitchNotice(notice: EventSwitchNotice): Boolean = toldEventSwitch.getAndSet(notice) !== notice

    /** [notice] を出し終えた。次に待っている知らせが先頭になる */
    fun finishEventSwitchNotice(notice: EventSwitchNotice) =
        eventSwitchNoticeState.update { it.filterNot { waiting -> waiting === notice } }

    /**
     * WHY: まだ見せていない別の予定の知らせを上書きすると、その予定が鳴らない事に気づけない。同じ文の物は1つにまとめる。
     * 今出ている物を外すと、「もう一度」を押す前に消える
     */
    private fun postEventSwitchNotice(trouble: EventSwitchTrouble) = eventSwitchNoticeState.update { waiting ->
        waiting.filterNot { it.trouble == trouble && !eventSwitchTold(it) } + EventSwitchNotice(trouble)
    }

    /** 行のスイッチの保存と再同期を始める。同じ予定の前の回が走っている間は何もしない */
    fun requestEventSwitch(item: AgendaItem, on: Boolean) {
        if (eventSwitchState.value.rows[item.event.instanceKey]?.saving == true) return
        launchEventChange(item, "event switch") { it.switched(item, on) }
    }

    /** 詳細で触った項目 [touched] の保存と再同期を始める。null の項目は変えない。前の回が走っていても受け付ける */
    fun requestEventOverride(item: AgendaItem, touched: EventOverride) =
        launchEventChange(item, "event override") { it.with(touched) }

    /** 詳細の「既定に戻す」の保存と再同期を始める */
    fun requestEventOverrideRemoval(item: AgendaItem) =
        launchEventChange(item, "event override cleared") { EventOverride() }

    /** 保存中か、一覧を読み直す前の変更があれば、それを重ねた予定。詳細を開く時に使う */
    fun withSavedChange(item: AgendaItem): AgendaItem =
        eventSwitchState.value.rows[item.event.instanceKey]?.let { item.shownWith(it.override) } ?: item

    /** @param change 今の指定から次の指定を作る。画面の値と DB の値の両方に当てる */
    private fun launchEventChange(item: AgendaItem, reason: String, change: (EventOverride) -> EventOverride) {
        val key = item.event.instanceKey
        fun row(override: EventOverride, saving: Boolean) = EventSwitch(
            on = !item.mutedWith(override),
            saving = saving,
            override = override,
        )
        val before = eventSwitchState.value.rows[key]?.override ?: item.override
        val mine = row(change(before), saving = true)
        eventSwitchState.update { it.copy(rows = it.rows + (key to mine)) }
        // WHY: 画面のスコープで走らせると、押してすぐタブを替えた時に、保存だけ済んで予約が前のまま止まる。
        // UNDISPATCHED は、続けて選んだ時に保存の順番待ちへ押した順で並べるため
        appScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val done = changeEvent(key, reason, change)
            var latest = false
            eventSwitchState.update {
                latest = it.rows[key] === mine
                val rows = when {
                    !latest -> it.rows
                    done.saved == null -> it.rows - key
                    else -> it.rows + (key to row(done.saved, saving = false))
                }
                it.copy(rows = rows, finished = it.finished + 1)
            }
            // NOTE: 選び直した後でも、前の選択を保存できなかった事は知らせる。後の回は触った項目しか保存しない。
            // 予約の失敗は後の回がやり直すので、最後の回の分だけ知らせる
            if (done.trouble != null && (latest || done.trouble == EventSwitchTrouble.NOT_SAVED)) {
                postEventSwitchNotice(done.trouble)
            }
        }
    }

    /** 一覧を読み直したので、読み始める前に保存が済んでいた [shown] を忘れる。その後に押し直された行は残す */
    fun forgetSavedSwitches(shown: Map<String, EventSwitch>) {
        eventSwitchState.update { now -> now.copy(rows = now.rows.filterNot { (key, row) -> shown[key] === row }) }
    }

    /** これから鳴る行。今すぐ鳴らす予約が断られた時刻のアラームは、鳴らないので入れない */
    fun pendingFlow(): Flow<List<AlarmInstance>> =
        combine(db.scheduledInstances().pendingFlow(), standaloneAccepted) { rows, accepted ->
            rows.filterNot { accepted[it.id] == false }.map { it.toInstance() }
        }

    /** 今 PENDING の予約を鳴動時刻の昇順で一度だけ読む (診断の共有用, #286)。 */
    suspend fun pendingNow(): List<AlarmInstance> =
        db.scheduledInstances().pending().map { it.toInstance() }.sortedBy { it.triggerAtMillis }

    /** 鳴動ログを新しい順に一度だけ読む (診断の共有用, #286)。 */
    suspend fun recentAuditLog(limit: Int): List<AuditLogEntity> =
        db.auditLog().recentList(limit)

    /**
     * 鳴動画面用: インスタンスと状態を1行クエリで同時に監視する。
     * 状態は通知の「停止」放送など画面外経路の終端化を検知するのに使う。
     */
    fun instanceWithStateFlow(id: String): Flow<Pair<AlarmInstance, AlarmState?>?> =
        db.scheduledInstances().byIdFlow(id).map { row ->
            row?.let {
                it.toInstance() to runCatching { AlarmState.valueOf(it.state) }.getOrNull()
            }
        }.distinctUntilChanged()

    suspend fun instanceById(id: String): AlarmInstance? =
        db.scheduledInstances().byId(id)?.toInstance()

    fun standaloneAlarmsFlow(): Flow<List<StandaloneAlarm>> =
        db.standaloneAlarms().allFlow().map { rows -> rows.map { it.toModel() } }

    suspend fun setState(id: String, state: AlarmState) =
        db.scheduledInstances().setState(id, state.name)

    /**
     * 鳴動ログへ 1 行書く。書けなくても例外を外へ出さない。
     * 呼び出し元の多くは鳴動・停止の経路にある独立コルーチンで、そこで例外が漏れると
     * プロセスごと落ちて鳴動と停止を巻き込む (#46)。ログが欠けるより鳴動が止まる方が重い。
     * detail に予定の題を書く種類を足したら、診断の共有で題を伏せるため
     * DiagnosticReport.TITLE_IN_DETAIL にも足すこと (#286)。
     */
    suspend fun audit(
        action: String,
        detail: String,
        ring: ScheduledInstanceEntity? = null,
        // 予約の行が読めない時でも対象の id は残す (#481。鳴動の終わりの記録を停止の行と結ぶのに使う)
        instanceId: String? = null,
    ) {
        try {
            withContext(Dispatchers.IO) {
                db.auditLog().insert(
                    AuditLogEntity(
                        atMillis = System.currentTimeMillis(),
                        action = action,
                        detail = detail,
                        instanceId = ring?.id ?: instanceId,
                        triggerAtMillis = ring?.triggerAtMillis,
                        title = ring?.title,
                    ),
                )
            }
        } catch (e: CancellationException) {
            // 呼び出し側自身が取り消されたのならそのまま伝える。閉じた DB 等が投げる
            // 取り消しは書き込み失敗として扱う
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "鳴動ログの書き込みに失敗: $action", e)
        } catch (e: Exception) {
            Log.w(TAG, "鳴動ログの書き込みに失敗: $action", e)
            // 書き込みの失敗中に呼び出し側が取り消されていたら、その取り消しは伝える
            currentCoroutineContext().ensureActive()
        }
    }

    /**
     * 鳴動1回の記録 (#481 の RING_END など) を、予約の行 (題・鳴動時刻) を添えて書く。
     * 行が読めなくても記録は書き、例外は外へ出さない (鳴動・停止の経路から呼ぶため)
     */
    suspend fun auditRing(action: String, id: String, detail: String) {
        val row = try {
            withContext(Dispatchers.IO) { db.scheduledInstances().byId(id) }
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        } catch (e: Exception) {
            null
        }
        audit(action, detail, row, instanceId = id)
    }

    fun auditFlow(limit: Int = 100) = db.auditLog().recentFlow(limit)

    /** 鳴動の終わりの記録 (#481)。「最近の鳴動」の各行に止め方と秒数を添えるのに使う */
    fun recentRingEndFlow(limit: Int = 200) =
        db.auditLog().recentByActionsFlow(listOf(RingRecord.ACTION), limit)

    /** 最後の再同期の記録 (診断の共有の「最後の同期」用, #481)。無ければ null */
    suspend fun lastResync(): AuditLogEntity? = db.auditLog().latestByAction("RESYNC")

    /** 停止・スヌーズ・鳴らず の記録だけを新しい順に (設定先頭の「最近の鳴動」と「すべて見る」用) */
    fun recentRingLogFlow(limit: Int = 3) =
        db.auditLog().recentByActionsFlow(RING_OUTCOME_ACTIONS, limit)

    /**
     * 鳴動時刻が直近24時間の「鳴らず」の件数 (予定画面と設定の「鳴動の状態」用)。
     * 予約の行は単発アラームを使い直すと消えるので、鳴動ログの MISS 行で数える (#51 PR3)。
     * 画面を開いたままでも24時間を過ぎた見逃しが外れるよう、窓の起点を一定間隔で進め直す
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun recentMissedFlow(
        nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
        refreshMillis: Long = 60_000L,
    ): Flow<Int> =
        flow {
            while (true) {
                emit(nowMillis())
                delay(refreshMillis)
            }
        }.flatMapLatest { now ->
            db.auditLog().missedSinceFlow(now - jp.calendaralarm.app.shared.logic.RingStatus.MISSED_WINDOW_MILLIS)
        }.distinctUntilChanged()

    /** 予定の鳴る時刻を決める設定。予約の展開と同じ関数に渡す */
    data class RingInputs(
        /** カレンダーかアカウントを鳴らさない設定 */
        val off: Boolean = false,
        val rule: AlarmRule = AlarmRule(),
        val inviteFilter: InviteFilter = InviteFilter(),
        val eventTypeFilter: EventTypeFilter = EventTypeFilter(),
        val commonExtraOffsets: List<Int> = emptyList(),
        val importEventReminders: Boolean = false,
        val defaultMinutesBefore: Int = 0,
        val muteAll: Boolean = false,
        val zone: TimeZone = TimeZone.currentSystemDefault(),
    ) {
        fun plan(event: CalendarEvent, override: EventOverride?): AlarmExpander.EventRingPlan? = AlarmExpander.planRings(
            event, rule, override, commonExtraOffsets, importEventReminders, defaultMinutesBefore, zone,
        )

        /** 予定ごとの指定が [override] の時に鳴る時刻。鳴らない予定は空 */
        fun ringTimes(event: CalendarEvent, override: EventOverride?): List<AlarmExpander.PlannedRing> =
            if (off || !AlarmExpander.passesEventFilters(event, override, inviteFilter, eventTypeFilter)) {
                emptyList()
            } else {
                AlarmExpander.ringTimes(plan(event, override), muteAll)
            }
    }

    /** アジェンダ画面用: イベント + 有効な鳴動ルールと解決済みアクション。 */
    data class AgendaItem(
        val event: jp.calendaralarm.app.shared.model.CalendarEvent,
        val calendarName: String,
        val calendarColor: Int,
        /** 解決後の開始時アクション (上書き>コード>ルール)。 */
        val startAction: EventAction,
        /** 解決後のリマインダーアクション。 */
        val reminderAction: EventAction,
        val minutesBefore: Int,
        /** 予定ごとの指定かカレンダー既定の追加リマインダー (共通リマインダーは含めない) */
        val extraOffsets: List<Int>,
        /** 実際に効く追加リマインダー (共通リマインダー込み, #143)。一覧の表示と詳細シートのチップに使う */
        val effectiveExtraOffsets: List<Int> = extraOffsets,
        val hasOverride: Boolean,
        /** カレンダーを鳴らさない設定にしている (予定ごとの指定より強い。展開がカレンダー単位で外すため) */
        val calendarOff: Boolean = false,
        /** アカウントを鳴らさない設定にしている (#74。カレンダーを鳴らさない時と同じく展開が予定ごとの指定より先に外す) */
        val accountOff: Boolean = false,
        /** 終日の予定で、カレンダーが終日を鳴らさない設定 (予定ごとの指定より強い) */
        val allDayOff: Boolean = false,
        /** リマインダー側の鳴る時刻があるか (追加の何分前か、取り込んだカレンダーの通知)。無ければリマインダーの動作は何も鳴らさない */
        val hasReminderTriggers: Boolean = true,
        /** 開始の動作で鳴らす時刻があるか。「カレンダーの通知どおり」で通知の付いた予定には無い */
        val hasStartTrigger: Boolean = true,
        /** 設定の「アラームをすべてミュート」。展開はアラームを全部外し、通知だけ残す */
        val muteAll: Boolean = false,
        /** この予定が鳴る時刻と出どころ (#482)。時刻順。鳴らない予定は空 */
        val ringTimes: List<AlarmExpander.PlannedRing> = emptyList(),
        /**
         * 予定ごとの指定を外すと何も鳴らない (カレンダーの既定が鳴らさない・種類や招待の絞り込みで外れる等)。
         * 行のスイッチを ON にする時、これが true の時だけ「アラーム」の指定を書く (通知だけの予定を格上げしないため)
         */
        val defaultSilenced: Boolean = false,
        /**
         * 行のスイッチを ON にして戻る動作が、すべてミュートで外れて鳴らない。
         * defaultSilenced との違いは、すべてミュートで外れるアラームの既定も数える点 (通知だけの既定は数えない)
         */
        val restoreSilenced: Boolean = false,
        /** 鳴らない理由 (#315)。鳴る行は null。muted と一致する。強い理由が1つだけ入る */
        val silenceReason: SilenceReason? = null,
        /** 予定ごとの指定。無ければ全部 null */
        val override: EventOverride = EventOverride(),
        /** 予定ごとの指定を外した時の、開始の動作・何分前・実際に効く追加リマインダー */
        val defaultAction: EventAction = startAction,
        val defaultMinutesBefore: Int = minutesBefore,
        val defaultExtraOffsets: List<Int> = effectiveExtraOffsets,
        /** 指定を変えた直後に、鳴るかを計算し直すための設定 */
        val ringInputs: RingInputs = RingInputs(),
    ) {
        /** 詳細で [override] が付いた後の値を見せる。鳴る時刻は前の指定で出した物なので外す */
        fun shownWith(override: EventOverride): AgendaItem = copy(
            startAction = if (lockedByCalendar) startAction else override.action ?: defaultAction,
            minutesBefore = override.minutesBefore ?: defaultMinutesBefore,
            effectiveExtraOffsets = override.extraOffsets ?: defaultExtraOffsets,
            hasOverride = override != EventOverride(),
            ringTimes = emptyList(),
            override = override,
        )

        /** 予定ごとの指定を [override] にした時に、何も鳴らないか */
        fun mutedWith(override: EventOverride): Boolean = ringInputs.ringTimes(event, override).isEmpty()

        /** 予定ごとの指定では鳴るようにできない (スイッチを押せなくする) */
        val lockedByCalendar: Boolean get() = calendarOff || accountOff || allDayOff

        /**
         * 行のスイッチを押せなくする。すべてミュート中は、ON で戻る動作 (アラームの指定、または外した後の既定) が
         * 展開で外れて鳴らないなら入れられない。ON で通知に戻る行は、今 OFF でも入れられるように残す
         * (今の muted ではなく ON で戻る先で決める。通知の行を OFF にした後で押せなくなるのを防ぐ)
         */
        val switchLocked: Boolean get() = lockedByCalendar || (muteAll && restoreSilenced)

        /**
         * 何も鳴らない状態 (UI のグレー化と行のスイッチ)。展開 (AlarmExpander.expandEvents) と同じく、
         * 開始とリマインダーの動作は、それぞれの時刻がある時だけ鳴る。
         * すべてミュート中のアラームも鳴らない側に数える (通知は残る)
         */
        val muted: Boolean
            get() = (startAction.silenced() || !hasStartTrigger) && (reminderAction.silenced() || !hasReminderTriggers)

        private fun EventAction.silenced(): Boolean =
            this == EventAction.MUTE || (muteAll && this == EventAction.ALARM)
    }

    /**
     * Reminders.MINUTES=-1 (MINUTES_DEFAULT) は「システム既定」。実値は端末依存で取得できないため、
     * 設定画面で変えられる既定分数 defaultMinutesBefore に解決する (代替値を隠さない)。
     * 一覧 (upcomingEvents) の「予定側通知あり」判定用。予約 (resync) 側は生値のまま展開へ渡し、
     * 明示の通知と基点を分けるため AlarmExpander 内で defaultReminderMinutes に解決する (#382)
     */
    private fun CalendarEvent.withResolvedDefaultReminders(appSettings: ScheduleSettings): CalendarEvent =
        copy(calendarReminderMinutes = calendarReminderMinutes.map { if (it < 0) appSettings.defaultMinutesBefore else it })

    suspend fun upcomingEvents(days: Int = 14): List<AgendaItem> = withContext(Dispatchers.IO) {
        if (!hasCalendarPermission()) return@withContext emptyList()
        val now = Clock.System.now()
        val calendarList = calendarReader.calendars()
        val sources = calendarList.associateBy { it.id }
        // 行番号が変わっても同じカレンダーの設定を引く (#268)。DB には書かない
        // 鍵の材料を読めなければ設定を正しく引けない (鳴らさない設定が別のカレンダーに付きうる) ので、一覧は出さない
        val (prefBinding, identities) = readBoundCalendarPrefs()
        if (identities == null) return@withContext emptyList()
        val prefs = prefBinding.byCalendarId
        val overrides = db.eventOverrides().all().associateBy { it.instanceKey }
        val appSettings = ScheduleSettings.of(settings.flow.first())
        // アカウント単位の設定 (#74): 使わないアカウントの予定は一覧に出さず、鳴らさない分は鳴らない表示にする
        val accountApplied = jp.calendaralarm.app.shared.logic.AccountRules.apply(
            calendarList, appSettings.accountSettings, emptyMap(),
            AlarmRule(
                minutesBefore = appSettings.defaultMinutesBefore,
                followCalendarReminders = appSettings.followCalendarReminders,
            ),
        )
        val events = enrichWithGoogleTypes(
            calendarReader.events(
                now.toEpochMilliseconds() - AlarmExpander.FIRE_GRACE.inWholeMilliseconds,
                (now + days.days).toEpochMilliseconds(),
            ).map { it.withResolvedDefaultReminders(appSettings) },
            appSettings,
            now.toEpochMilliseconds() - AlarmExpander.FIRE_GRACE.inWholeMilliseconds,
            (now + days.days).toEpochMilliseconds(),
        )
        events.filter { it.calendarId !in accountApplied.hiddenCalendarIds }.map { ev ->
            val pref = prefs[ev.calendarId]
            val ov = overrides[ev.instanceKey]
            val rule = AlarmRule(
                enabled = pref?.enabled != false,
                minutesBefore = pref?.minutesBefore
                    ?: accountApplied.calendarRules[ev.calendarId]?.minutesBefore
                    ?: appSettings.defaultMinutesBefore,
                allDayMinutes = pref?.allDayMinutes ?: 540,
                extraOffsets = pref?.extraOffsetsCsv.toOffsets(),
                startAction = pref?.startAction?.toAction() ?: appSettings.defaultStartAction,
                reminderAction = pref?.reminderAction?.toAction()
                    ?: appSettings.defaultReminderAction,
                // 展開と同じく、カレンダーかアカウントで「何分前」を選んでいなければ通知どおりに従う (#482)
                followCalendarReminders = pref?.minutesBefore == null &&
                    (accountApplied.calendarRules[ev.calendarId]?.followCalendarReminders
                        ?: appSettings.followCalendarReminders),
            )
            val override = ov?.toModel()
            // 展開と同じ規則で、この予定に効く追加リマインダー (共通リマインダー込み, #143)。
            // 一覧の鳴る／鳴らない表示が、共通リマインダーだけで鳴る予定を OFF と出さないようにする
            val effectiveExtras = AlarmExpander.effectiveExtraOffsets(
                ov?.extraOffsetsCsv?.toOffsets(), rule, appSettings.extraReminderOffsets,
            )
            // 招待フィルタも反映する: 展開側で鳴らない予定が「アラーム」
            // アイコン表示になるのは矛盾
            // 予約の展開と同じ判定関数を使い、一覧の鳴る／鳴らない表示を実際の予約と一致させる (#79)
            // 終日を鳴らさないカレンダーの終日予定も、個別指定より先に展開で外れるので鳴らない側に倒す
            val allDayOff = AlarmExpander.allDaySuppressed(ev, rule)
            // 鳴らさないアカウント (#74) の予定も展開が個別指定より先に外すので、スイッチで入れても鳴らない
            val accountOff = ev.calendarId in accountApplied.disabledCalendarIds
            val (start, reminder) = if (pref?.enabled == false || allDayOff || accountOff ||
                !AlarmExpander.passesEventFilters(ev, override, appSettings.inviteFilter, appSettings.eventTypeFilter)
            ) {
                EventAction.MUTE to EventAction.MUTE
            } else {
                AlarmExpander.resolveActions(rule, override)
            }
            // リマインダー側の鳴る時刻の有無。表示用の判定と理由の判定で同じ値を使う
            val follow = AlarmExpander.followsCalendarReminders(rule, override)
            val reminderTriggers = effectiveExtras.isNotEmpty() ||
                ((appSettings.importEventReminders || follow) && ev.calendarReminderMinutes.any { it >= 0 })
            val ringInputs = RingInputs(
                off = pref?.enabled == false || accountOff,
                rule = rule,
                inviteFilter = appSettings.inviteFilter,
                eventTypeFilter = appSettings.eventTypeFilter,
                commonExtraOffsets = appSettings.extraReminderOffsets,
                importEventReminders = appSettings.importEventReminders,
                defaultMinutesBefore = appSettings.defaultMinutesBefore,
                muteAll = appSettings.muteAll,
            )
            val startTrigger = ringInputs.plan(ev, override)?.hasStartTrigger != false
            AgendaItem(
                event = ev,
                calendarName = sources[ev.calendarId]?.name ?: ev.calendarId,
                calendarColor = sources[ev.calendarId]?.color ?: 0xFF888888.toInt(),
                startAction = start,
                reminderAction = reminder,
                minutesBefore = ov?.minutesBefore ?: rule.minutesBefore,
                // 共通リマインダーは含めない。詳細シートはチップを触った時だけ一覧を書く (#143)
                extraOffsets = ov?.extraOffsetsCsv?.toOffsets() ?: rule.extraOffsets,
                effectiveExtraOffsets = effectiveExtras,
                hasOverride = ov != null,
                calendarOff = pref?.enabled == false,
                accountOff = accountOff,
                allDayOff = allDayOff,
                hasReminderTriggers = reminderTriggers,
                hasStartTrigger = startTrigger,
                muteAll = appSettings.muteAll,
                // この予定が何時に鳴るかと、どこから来た時刻か (#482)
                ringTimes = ringInputs.ringTimes(ev, override),
                ringInputs = ringInputs,
                defaultSilenced = AlarmExpander.silencedWithoutOverride(
                    ev, rule, appSettings.inviteFilter, appSettings.eventTypeFilter,
                    // 何分前などの個別指定は ON でも残すので、リマインダー側の時刻は指定の分まで数える
                    hasReminderTriggers = reminderTriggers,
                    hasStartTrigger = startTrigger,
                ),
                restoreSilenced = AlarmExpander.silencedWithoutOverride(
                    ev, rule, appSettings.inviteFilter, appSettings.eventTypeFilter,
                    hasReminderTriggers = reminderTriggers,
                    muteAll = appSettings.muteAll,
                    hasStartTrigger = startTrigger,
                ),
                silenceReason = AlarmExpander.silenceReason(
                    ev, rule, override, appSettings.inviteFilter, appSettings.eventTypeFilter,
                    reminderTriggers, appSettings.muteAll, calendarOff = pref?.enabled == false, accountOff = accountOff,
                    hasStartTrigger = startTrigger,
                ),
                override = override ?: EventOverride(),
                defaultAction = if (AlarmExpander.passesEventFilters(ev, null, appSettings.inviteFilter, appSettings.eventTypeFilter)) {
                    AlarmExpander.resolveActions(rule, null).first
                } else {
                    EventAction.MUTE
                },
                defaultMinutesBefore = rule.minutesBefore,
                defaultExtraOffsets = AlarmExpander.effectiveExtraOffsets(null, rule, appSettings.extraReminderOffsets),
            )
        }
    }

    suspend fun calendarSources(): List<CalendarSource> = withContext(Dispatchers.IO) {
        // 権限が無いまま読むと SecurityException でアプリごと落ち、設定画面にも入れなくなる (#85)。
        // resync と同じく先に確かめる。確かめた直後に権限を外される窓もあるので、読み取りの拒否も空として扱う
        if (!hasCalendarPermission()) return@withContext emptyList()
        try {
            calendarReader.calendars()
        } catch (e: SecurityException) {
            emptyList()
        }
    }

    /** 設定画面へ返す。控えの行番号を今の行番号に直した行 (#268) */
    suspend fun calendarPrefsFlowList() = boundCalendarPrefs().byCalendarId.values.toList()

    /** 設定の行を今の端末のカレンダーへ結び付ける (#268)。カレンダーを読めなければ空の一覧として扱う */
    private suspend fun boundCalendarPrefs(): CalendarPrefBinding.Result = readBoundCalendarPrefs().first

    /** [boundCalendarPrefs] と、結び付けに使ったカレンダー一覧 (読めなければ null)。同じ読み取りを使い回すため */
    private suspend fun readBoundCalendarPrefs(): Pair<CalendarPrefBinding.Result, List<CalendarIdentity>?> {
        val identities = if (hasCalendarPermission()) calendarReader.calendarIdentities() else null
        return CalendarPrefBinding.bind(db.calendarPrefs().all(), identities.orEmpty()) to identities
    }

    /**
     * 結び付けで変わった行を DB へ書く (#268)。書く直前に行を読み直し、読んだ後に画面から変えられた行は飛ばす
     * (古い値で上書きすると利用者の変更が消える)。飛ばした行は setCalendarPref が続けて呼ぶ再同期で結び付け直る。
     * 失敗は記録して次の再同期に任せる
     */
    private suspend fun applyPrefBinding(result: CalendarPrefBinding.Result) {
        val rewrites = result.rewrites
        if (rewrites.isEmpty()) return
        try {
            var rebound = 0
            db.withTransaction {
                for (b in rewrites) {
                    val dao = db.calendarPrefs()
                    if (dao.byKey(b.stored.calendarKey) != b.stored) continue
                    if (b.stored.calendarKey != b.row.calendarKey) {
                        if (dao.byKey(b.row.calendarKey) != null) continue
                        dao.delete(b.stored.calendarKey)
                    }
                    dao.upsert(b.row)
                    rebound++
                }
            }
            audit("PREF_BIND", "rebound=$rebound")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            audit("ERROR", "カレンダーの設定の結び付けに失敗: ${e.javaClass.simpleName}")
        }
    }

    // ---- 鳴動イベント ----

    /**
     * 鳴動中 (FIRED) にする。戻り値は書いた後の行の状態で、先に終わっていた行はその終わった状態を返す。
     * 行が無い・状態を読めない時は null (終わったとは言い切れない)
     */
    suspend fun onFired(id: String): AlarmState? {
        // 停止が先に届いたレースで DISMISSED 等の終端を FIRED で上書き
        // しないよう、遷移元を UPDATE の WHERE で atomic に制限する。
        // 終端行が FIRED に戻ると kill 復活や再鳴動の対象に残ってしまう
        // 再同期の書き戻し (#232) と同じロックで、PENDING の確認と書き戻しの間に FIRED が挟まらないようにする
        beforeFiredWriteForTest?.invoke(id)
        val (rows, state) = ringTransitionLock.withLock {
            val rows = db.scheduledInstances().setFiredIfPending(id)
            rows to if (rows > 0) AlarmState.FIRED else stateOrNull(id)
        }
        audit(
            if (rows > 0) "FIRE" else "STALE_FIRE",
            if (rows > 0) id else "$id: 終端状態のため FIRED 化を抑止",
        )
        // 確認を待っていた鳴り直しが鳴り始めたら、確認の通知は鳴動の画面に任せて消す (#483)。
        // 回数は覚えたままにして、この鳴動を止めた時に次の鳴り直しを数える
        if (rows > 0) {
            val root = StopConfirmPolicy.rootOf(id)
            if (stopConfirms.get(root)?.childId == id) onStopConfirmCleared?.invoke(root)
        }
        onScheduleChanged?.invoke()
        return state
    }

    /** WHY: 状態を読むだけの失敗を外へ投げると、鳴動の準備の失敗として扱われ、鳴るはずのアラームが鳴らない */
    private suspend fun stateOrNull(id: String): AlarmState? = try {
        instanceState(id)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "行の状態を読めない: $id", e)
        null
    }

    /** 試験用の差込口: [onFired] が FIRED を書く直前に呼ぶ (#483) */
    @Volatile internal var beforeFiredWriteForTest: (suspend (String) -> Unit)? = null

    /** インスタンスの現在状態。行が無ければ null。 */
    suspend fun instanceState(id: String): AlarmState? =
        db.scheduledInstances().byId(id)?.state?.let {
            runCatching { AlarmState.valueOf(it) }.getOrNull()
        }

    suspend fun onDismissed(id: String?) {
        if (id == null) return
        val confirm = ringTransitionLock.withLock { dismissRow(id) }
        // 通知はロックを放してから出す (停止の書き込みを待たせない)
        when (confirm) {
            is StopConfirmChange.Armed -> {
                // 親の予定が消えていたら鳴り直しを取り消す (#567)。カレンダーの応答が遅いと停止の書き込みや
                // 別の鳴動の停止まで待たせるので、ロックの外で、付けた後に確かめる
                cancelChildWhoseEventDeleted(confirm.child)
                if (instanceState(confirm.child.id) == AlarmState.PENDING) {
                    onStopConfirmArmed?.invoke(confirm.notice)
                }
            }
            is StopConfirmChange.Cleared -> onStopConfirmCleared?.invoke(confirm.rootId)
            null -> Unit
        }
        onScheduleChanged?.invoke()
    }

    /** 止めた時に確認の状態がどう変わったか (#483) */
    private sealed interface StopConfirmChange {
        data class Armed(val notice: StopConfirmNotice, val child: AlarmInstance) : StopConfirmChange
        data class Cleared(val rootId: String) : StopConfirmChange
    }

    private suspend fun dismissRow(id: String): StopConfirmChange? {
        // 停止の前の状態を読む。鳴っていた (FIRED) 鳴動を止めた時だけ確認を付ける (#483)。
        // 予約のまま取り消した・既に終わっていた行への遅れた停止では付けない
        val before = db.scheduledInstances().byId(id)
        setState(id, AlarmState.DISMISSED)
        scheduler.cancel(id)
        audit("DISMISS", id, db.scheduledInstances().byId(id))
        // 放置の自動スヌーズと停止が重なった時は停止を優先し、直前に作った子も取り消す (#145)
        autoSnoozedChildren.remove(id)?.let { (childId, at) ->
            val child = db.scheduledInstances().byId(childId)
            if (nowMillis() - at <= AUTO_SNOOZE_RACE_MS && child?.state == AlarmState.PENDING.name) {
                setState(childId, AlarmState.CANCELLED)
                scheduler.cancel(childId)
                audit("DISMISS", "$childId: 停止が自動スヌーズと重なったので子も取り消す", child)
            }
        }
        // 単発アラームは終端到達=消費。アラーム本体も OFF に倒して
        // 「有効表示なのに二度と鳴らない」状態を残さない
        db.scheduledInstances().byId(id)?.standaloneAlarmId?.let {
            disableConsumedOneShots(setOf(it))
        }
        return armStopConfirm(before)
    }

    /** 止めた後の確認を待っている鳴動 (#483) */
    private val stopConfirms = StopConfirmStore(calendarReader.appContext())

    /**
     * 止めた鳴動に、確認と鳴り直しを付ける (#483)。[ringTransitionLock] の中から呼ぶ。
     * 鳴り直しはスヌーズの子 (`id:snz*`) として作るので、再同期は親の予定が残る間だけ持ち越す。
     * 上限に達した鎖は覚えた分を消し、確認の通知も消す
     */
    private suspend fun armStopConfirm(before: ScheduledInstanceEntity?): StopConfirmChange? {
        if (before == null || before.state != AlarmState.FIRED.name) return null
        val instance = before.toInstance()
        val root = StopConfirmPolicy.rootOf(instance.id)
        val prev = stopConfirms.get(root)
        val rerings = prev?.rerings ?: 0
        val now = nowMillis()
        val s = settings.forRing()
        val arm = StopConfirmPolicy.shouldArm(
            enabled = s.confirmAfterStop,
            muteAll = s.muteAll,
            kind = instance.kind,
            delivery = instance.delivery,
            eventStartMillis = instance.eventStartMillis,
            nowMillis = now,
            reringsSoFar = rerings,
            minutesBefore = instance.minutesBefore,
        )
        if (!arm) {
            if (prev == null) return null
            stopConfirms.remove(root)
            audit("STOP_CONFIRM_END", "$root: 鳴り直し $rerings 回で確認を待つのをやめる", before)
            return StopConfirmChange.Cleared(root)
        }
        val eventStart = instance.eventStartMillis ?: return null
        val child = instance.snoozed(StopConfirmPolicy.reringAt(now))
        db.scheduledInstances().upsert(listOf(ScheduledInstanceEntity.of(child)))
        if (!scheduler.schedule(child)) {
            // 予約できないのに「2分後にもう一度鳴ります」と出さない。行も残さない
            db.scheduledInstances().setCancelledIfLive(child.id)
            audit("EXACT_DENIED", "${child.id}: 止めた後の鳴り直しを予約できない")
            if (prev == null) return null
            stopConfirms.remove(root)
            return StopConfirmChange.Cleared(root)
        }
        val count = rerings + 1
        stopConfirms.put(
            root,
            StopConfirmStore.Entry(
                rerings = count,
                childId = child.id,
                eventStartMillis = eventStart,
                reringAtMillis = child.triggerAtMillis,
                title = instance.title,
            ),
        )
        audit(
            "STOP_CONFIRM_ARM",
            "$root: 確認が無ければ ${StopConfirmPolicy.RERING_MINUTES}分後に ${child.id} で鳴り直す ($count/${StopConfirmPolicy.MAX_RERINGS})",
            before,
        )
        return StopConfirmChange.Armed(
            StopConfirmNotice(
                rootId = root,
                title = instance.title,
                eventStartMillis = eventStart,
                reringAtMillis = child.triggerAtMillis,
                rerings = count,
            ),
            child,
        )
    }

    /** 親の予定の存続の確認。試験でカレンダーの読み取りを置き換えるための差込口 */
    internal var eventInstanceExists: suspend (String) -> Boolean? = { key ->
        calendarReader.eventInstanceExists(key)
    }

    /** 予定が消されたと言い切れるかの確認。試験で置き換えるための差込口 */
    internal var eventInstanceDeleted: suspend (String) -> Boolean = { key ->
        calendarReader.eventInstanceDeleted(key)
    }

    /**
     * カレンダーへの問い合わせを [CALENDAR_CHECK_TIMEOUT_MS] だけ待つ。超えた・失敗した時は null (#567)。
     * ContentResolver の読み取りは途中で打ち切れず、その場で withTimeout を掛けても読み終わりまで待つ。
     * 別のコルーチンで読み、待つ側だけが先に諦める
     */
    private suspend fun calendarCheck(query: suspend () -> Boolean?): Boolean? {
        val reading = appScope.async(Dispatchers.IO) { runCatching { query() }.getOrNull() }
        return withTimeoutOrNull(CALENDAR_CHECK_TIMEOUT_MS) { reading.await() }
    }

    /**
     * 鳴っている最中に親の予定が消されていたら、その鳴動だけを止める (#567)。
     * 再同期が取り消すのは予約のままの行だけで、鳴り始めた行は誰も止めないため、ここで止める。
     * 時刻を動かしただけの予定と、読めない・時間切れの時は鳴らし続ける
     */
    private suspend fun stopRingWhoseEventDeleted() {
        val notifyStop = onRingingEventDeleted ?: return
        val id = jp.calendaralarm.app.engine.AlarmService.ringingInstanceId.value ?: return
        try {
            val row = db.scheduledInstances().byId(id) ?: return
            if (row.state != AlarmState.FIRED.name || row.kind != AlarmKind.EVENT.name) return
            val key = row.eventId ?: return
            if (!hasCalendarPermission()) return
            if (calendarCheck { eventInstanceDeleted(key) } != true) return
            audit("RING_EVENT_DELETED", "$id: 鳴動中に親の予定が削除されたため止める", row)
            notifyStop(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // WHY: ここの失敗で再同期を止めると、ほかの予定の予約が古いまま残る
            Log.w(TAG, "鳴動中の予定の確認に失敗: $id", e)
        }
    }

    /**
     * 予定由来の鳴動について、親の予定のその回がカレンダーから消えていることが確認できたら true (#567)。
     * 時刻を動かした回も、元の時刻の回が無くなるので true になる (動いた先は再同期が予約し直す)。
     * 権限が無い・読めない・応答が遅い・キーが引けない時は false。判断できない時に鳴らす側へ倒すのは、
     * 黙って鳴らなくなるのが一番悪い失敗のため。予定のミュートやカレンダーの無効化は見ない
     * (再同期の持ち越し判定が担う)。ここで見るのは「予定そのものが消えた」ことだけ
     */
    suspend fun parentEventDeleted(instance: AlarmInstance): Boolean {
        if (instance.kind != AlarmKind.EVENT) return false
        val key = instance.eventId ?: return false
        if (!hasCalendarPermission()) return false
        return calendarCheck { eventInstanceExists(key) } == false
    }

    /**
     * 鳴り直し・スヌーズの子が鳴る直前に、親の予定が消えていることが分かった時の後始末 (#567)。
     * 行を取り消し、止めた後の確認の覚えも消す。実際に取り消したら true。
     * 子は、予約した後に再同期が走る前に予定を消されると PENDING のまま残るため、鳴る直前にも確かめる。
     * 一次鳴動 (snoozeSeq == 0) には使わない。一次鳴動の取り消しは再同期に任せ、
     * 読み取りの失敗で本物のアラームを黙らせる側へは倒さない
     */
    suspend fun cancelChildWhoseEventDeleted(instance: AlarmInstance): Boolean {
        if (instance.snoozeSeq <= 0) return false
        if (!parentEventDeleted(instance)) return false
        val root = StopConfirmPolicy.rootOf(instance.id)
        val changed = ringTransitionLock.withLock {
            if (db.scheduledInstances().setCancelledIfLive(instance.id) == 0) return@withLock false
            scheduler.cancel(instance.id)
            if (stopConfirms.get(root)?.childId == instance.id) stopConfirms.remove(root)
            audit(
                "STOP_CONFIRM_END",
                "$root: 親の予定がカレンダーから削除されたため鳴らさない",
                db.scheduledInstances().byId(instance.id),
                instanceId = instance.id,
            )
            true
        }
        if (changed) {
            onStopConfirmCleared?.invoke(root)
            onScheduleChanged?.invoke()
        }
        return changed
    }

    /**
     * 今、確認を待っている知らせ (#483)。鳴り直しの子がまだ予約のまま (PENDING) の時だけ返す。
     * 子が鳴り始めた・終わった後は、覚えた行 (回数) が残っていても確認は待っていない
     */
    suspend fun pendingStopConfirmNotice(rootId: String): StopConfirmNotice? {
        val e = stopConfirms.get(rootId) ?: return null
        val child = db.scheduledInstances().byId(e.childId) ?: return null
        if (child.state != AlarmState.PENDING.name) return null
        return StopConfirmNotice(rootId, e.title, e.eventStartMillis, e.reringAtMillis, e.rerings)
    }

    /**
     * 止めた後の確認を切った時 (#483)。予約したままの鳴り直しを全部取り消し、覚えた分を消す。
     * 切った後に、前に予約した鳴り直しが鳴らないようにする
     */
    suspend fun cancelStopConfirms() {
        val roots = ringTransitionLock.withLock {
            stopConfirms.all().map { (root, entry) ->
                val child = db.scheduledInstances().byId(entry.childId)
                if (child?.state == AlarmState.PENDING.name) {
                    db.scheduledInstances().setCancelledIfLive(entry.childId)
                    scheduler.cancel(entry.childId)
                }
                stopConfirms.remove(root)
                audit("STOP_CONFIRM_END", "$root: 設定を切ったので鳴り直しを取り消す", child)
                root
            }
        }
        roots.forEach { onStopConfirmCleared?.invoke(it) }
        if (roots.isNotEmpty()) onScheduleChanged?.invoke()
    }

    /**
     * 止めた後の確認を押した (#483)。予約したままの鳴り直しを取り消し、覚えた分を消す。
     * 鳴り直しが既に鳴り始めていたら、その鳴動には触れない (鳴動の画面で止めてもらう)
     */
    suspend fun onStopConfirmed(rootId: String) {
        val cleared = ringTransitionLock.withLock {
            val entry = stopConfirms.get(rootId) ?: return@withLock false
            val child = db.scheduledInstances().byId(entry.childId)
            if (child?.state == AlarmState.PENDING.name) {
                db.scheduledInstances().setCancelledIfLive(entry.childId)
                scheduler.cancel(entry.childId)
                stopConfirms.remove(rootId)
            } else {
                // 鳴り直しが既に鳴っている間に確認された。その鳴動を止めた時にまた鳴り直さないよう、
                // 回数を上限にして覚えておく (次の停止で付けずに消える)
                stopConfirms.put(rootId, entry.copy(rerings = StopConfirmPolicy.MAX_RERINGS))
            }
            audit("STOP_CONFIRM", "$rootId: 確認した (鳴り直し ${entry.rerings} 回目の前)", child)
            true
        }
        if (cleared) {
            onStopConfirmCleared?.invoke(rootId)
            onScheduleChanged?.invoke()
        }
    }

    /**
     * 鳴動中 (または鳴動開始直前) の [id] が、同時刻などで後から来た [by] に座席を譲った時の扱い (#84)。
     * 押し出された側は誰も止めていないので終端にしない。行は FIRED (鳴ったが片付いていない) のまま残し、
     * 待ち行列 ([waitingRings]) に載せて、[by] が片付いた後に [rearmWaitingRings] で鳴らし直す。
     * PENDING に戻さないのは、resync が PENDING の過去分を予約し直して、[by] が鳴っている最中に
     * すぐ発火させてしまうため。待ち行列に載せるのは、通知だけの予定 (NOTIFY) が通知権限なしで
     * 鳴動に回った場合も取りこぼさないため
     */
    suspend fun onDisplaced(id: String, by: String) {
        waitingRings.add(id)
        audit("DISPLACED", "$id → $by: 後発が片付いた後に鳴らし直す")
    }

    /**
     * 押し出されて待っている鳴動を、すぐ鳴るよう予約し直す (#84)。
     * 対象は待ち行列の行と、鳴動猶予内で FIRED のまま残った鳴動 (押し出しの途中でプロセスが死んだ等)。
     * 押し出しで AlarmManager の発火は消費済みなので、予約し直さないと二度と鳴らない。
     * AlarmReceiver は PENDING の行だけを鳴らすので PENDING に戻してから予約する。
     * 複数あっても順に押し出し合い、1件ずつ鳴る。行の鳴動時刻は変えない (猶予の判定と予定との対応を保つため)。
     * 呼び出し側は、鳴動中の鳴動が無い時だけ呼ぶ。戻り値は予約し直した件数
     */
    suspend fun rearmWaitingRings(resolvedId: String?): Int {
        val now = System.currentTimeMillis()
        val since = now - AlarmExpander.FIRE_GRACE.inWholeMilliseconds
        val queued = waitingRings.all()
        resolvedId?.let { waitingRings.remove(it) }
        // 判定から実行までの間に鳴り始めた鳴動は、待ち側ではないので PENDING に戻さない
        val ringingNow = jp.calendaralarm.app.engine.AlarmService.ringingInstanceId.value
        val candidates = (queued.mapNotNull { db.scheduledInstances().byId(it) } +
            db.scheduledInstances().firedBetween(since, now))
            .distinctBy { it.id }
            .filter { it.id != ringingNow }
            .map { it.toInstance() to it.state }
        // 待っている間に親のアラームを OFF・削除されたら鳴らし直さない。resync は PENDING しか
        // 取り消さないので、FIRED のまま待つ行はここで確かめる
        val enabledAlarmIds = db.standaloneAlarms().all().filter { it.enabled }.map { it.id }.toSet()
        val muteAll = ScheduleSettings.of(settings.forRing()).muteAll
        val orphaned = candidates.filter { (_, state) ->
            state == AlarmState.FIRED.name || state == AlarmState.PENDING.name
        }.map { it.first }.filter { inst ->
            val parent = db.scheduledInstances().byId(inst.id)?.standaloneAlarmId
            inst.id != resolvedId && (inst.id in queued || inst.delivery == EventAction.ALARM) &&
                ((muteAll && inst.kind != AlarmKind.TIMER && inst.kind != AlarmKind.NOTIFICATION) ||
                    (parent != null && parent !in enabledAlarmIds))
        }.map { it.id }.toSet()
        orphaned.forEach {
            // 読んだ後に停止・スヌーズされた行は書き換えない (条件付き UPDATE で atomic に)
            val changed = db.scheduledInstances().setCancelledIfLive(it) > 0
            waitingRings.remove(it)
            if (changed) audit("REARM_SKIP", "$it: 待つ間に親のアラームが OFF・削除、または一括ミュートされたため鳴らし直さない")
        }
        val pendingAtRead = candidates.filter { it.second == AlarmState.PENDING.name }.map { it.first.id }.toSet()
        val waiting = candidates.filter { (inst, state) ->
            inst.id !in orphaned &&
            inst.id != resolvedId &&
                (state == AlarmState.FIRED.name || state == AlarmState.PENDING.name) &&
                inst.triggerAtMillis in (since + 1)..now &&
                // 待ち行列に無い FIRED は、鳴動の途中で途切れた鳴動だけ (通知だけの予定は通知済み)
                (inst.id in queued || inst.delivery == EventAction.ALARM)
        }.map { it.first }
        // 猶予を過ぎた待ち行は見逃しにして待ち行列から外す。FIRED のまま外すと、健全性チェックは
        // PENDING しか見ないので誰も見逃しにせず、単発アラームも ON のまま残る
        candidates.filter { (inst, state) ->
            inst.id in queued && inst.id != resolvedId &&
                (state == AlarmState.FIRED.name || state == AlarmState.PENDING.name) &&
                inst.triggerAtMillis <= since
        }.forEach { (inst, _) ->
            // markMissed(id) はロックを取らない条件付き UPDATE。ここは停止側のロックの外なので入れ子でも詰まらない
            if (markMissed(inst.id, "鳴らし直しを待つ間に鳴動猶予を過ぎた")) onMissed?.invoke(1)
        }
        // 片付いた行も待ち行列から外す
        queued.filter { q -> waiting.none { it.id == q } }.forEach { waitingRings.remove(it) }
        var rearmed = 0
        waiting.forEachIndexed { i, inst ->
            // FIRED からの巻き戻しが 0 行なら、読んだ後に停止・スヌーズされている。元々 PENDING の行
            // (巻き戻し不要) は今も PENDING の時だけ予約する
            val reverted = db.scheduledInstances().setPendingIfFired(inst.id) > 0
            waitingRings.remove(inst.id)
            if (!reverted && !(inst.id in pendingAtRead && instanceState(inst.id) == AlarmState.PENDING)) {
                return@forEachIndexed
            }
            rearmed++
            val fireAt = now + REARM_DELAY_MS + i * REARM_STAGGER_MS
            if (scheduler.schedule(inst.copy(triggerAtMillis = fireAt))) {
                audit("REARM", "${inst.id}: 押し出された鳴動を鳴らし直す")
            } else {
                audit("EXACT_DENIED", "rearm ${inst.id}")
            }
        }
        if (rearmed > 0) onScheduleChanged?.invoke()
        return rearmed
    }

    /**
     * 押し出されて待っている予定由来の鳴動のうち、ミュート・カレンダー OFF・予定削除などで
     * もう展開されなくなったものを取り消す。待っている行は FIRED で resync の差分に出ないため、ここで見る。
     * 読み取りの失敗中や権限なしの時は判断できないので何もしない
     */
    private suspend fun cancelStaleWaitingEvents(desired: Map<String, EventAction>, canJudge: Boolean) {
        if (!canJudge) return
        val since = System.currentTimeMillis() - AlarmExpander.FIRE_GRACE.inWholeMilliseconds
        for (id in waitingRings.all()) {
            val row = db.scheduledInstances().byId(id) ?: continue
            val isEvent = row.standaloneAlarmId == null && row.kind == AlarmKind.EVENT.name
            // スヌーズの子は展開に出ない (親の予定の id と別) ので判断しない。
            // 猶予切れは展開から外れるだけで設定の変更ではないので、見逃しの処理 (rearmWaitingRings) に任せる
            if (!isEvent || row.state != AlarmState.FIRED.name || row.snoozeSeq > 0) continue
            if (row.triggerAtMillis <= since) continue
            val now = desired[id]
            // 展開されなくなった (ミュート等)、または通知だけに変わったものは、音で鳴らし直さない
            val stale = now == null || (now != EventAction.ALARM && row.delivery == EventAction.ALARM.name)
            if (!stale) continue
            beforeCancelStaleWriteForTest?.invoke()
            // 読んだ後に停止・スヌーズされた行は書き換えない (条件付き UPDATE で atomic に)
            val changed = db.scheduledInstances().setCancelledIfLive(id) > 0
            waitingRings.remove(id)
            if (changed) audit("REARM_SKIP", "$id: 待つ間に予定の設定が変わり鳴らし直さない")
        }
    }

    /** 試験用の差込口: [cancelStaleWaitingEvents] が行を読んだ後、CANCELLED を書く直前に呼ぶ (#366) */
    @Volatile internal var beforeCancelStaleWriteForTest: (suspend () -> Unit)? = null

    /** 押し出されて鳴らし直しを待つ id。プロセスが死んでも残るよう端末に保存する (#84)。 */
    private val waitingRings = WaitingRingStore(calendarReader.appContext())

    /** 通知アラームを鳴らした時の内容の印。止めた直後の出し直しが新しい知らせかを比べる (#384) */
    private val notificationContents = NotificationContentStore(calendarReader.appContext())

    suspend fun onSnoozed(id: String?, snoozeMinutes: Int? = null) {
        if (id == null) return
        val done = ringTransitionLock.withLock {
            // 先に停止・見逃しで終わった行へ遅れて届いたスヌーズは、子を作らない (止めたのに鳴るのを防ぐ)
            val entity = db.scheduledInstances().byId(id) ?: return@withLock false
            if (entity.state in TERMINAL_STATES) {
                audit("SNOOZE_SKIP", "$id: スヌーズの前に ${entity.state} になっていたので何もしない", entity)
                return@withLock false
            }
            snoozeRow(entity, snoozeMinutes)
            true
        }
        if (done) onScheduleChanged?.invoke()
    }

    /**
     * 放置による自動スヌーズ (#145)。手動の停止 [onDismissed] と排他にし、停止を勝たせる。
     * 鳴動中 (FIRED) のままの時だけ子を作る。先に停止された (DISMISSED など) なら何もしない。
     * 作った子は [AUTO_SNOOZE_RACE_MS] の間だけ覚え、その間に届いた停止で子ごと取り消す
     * (停止ボタンを押した瞬間に放置の時間切れが重なった時、押した側を優先するため)。
     * @return 子を作ったら true
     */
    suspend fun onAutoSnoozed(id: String, snoozeMinutes: Int): Boolean {
        val done = ringTransitionLock.withLock {
            val row = db.scheduledInstances().byId(id) ?: return@withLock false
            if (row.state != AlarmState.FIRED.name) {
                audit("SNOOZE_SKIP", "$id: 自動スヌーズの前に ${row.state} になっていたので何もしない", row)
                return@withLock false
            }
            val childId = snoozeRow(row, snoozeMinutes)
            autoSnoozedChildren[id] = childId to nowMillis()
            true
        }
        if (done) onScheduleChanged?.invoke()
        return done
    }

    /**
     * 放置の時間切れで「鳴らせなかった」にする (#145)。停止と排他にし、鳴動中 (FIRED) のままの時だけ書く。
     * 先に停止されていたら DISMISSED を MISSED で上書きせず、見逃しの通知も出さないよう false を返す
     */
    suspend fun markMissedIfFired(id: String, detail: String): Boolean {
        val done = ringTransitionLock.withLock {
            val row = db.scheduledInstances().byId(id) ?: return@withLock false
            if (row.state != AlarmState.FIRED.name) {
                audit("MISS_SKIP", "$id: 時間切れの前に ${row.state} になっていたので見逃しにしない", row)
                return@withLock false
            }
            setState(id, AlarmState.MISSED)
            audit("MISS", "$id: $detail", row)
            row.standaloneAlarmId?.let { disableConsumedOneShots(setOf(it)) }
            true
        }
        if (done) onScheduleChanged?.invoke()
        return done
    }

    /** スヌーズの子を予約して元を SNOOZED にする。呼び出し側が [ringTransitionLock] を持ち、
     *  ロックを放してから onScheduleChanged を呼ぶ (ウィジェット更新で停止の書き込みを待たせない)。子の id を返す */
    private suspend fun snoozeRow(entity: ScheduledInstanceEntity, snoozeMinutes: Int?): String {
        val instance = entity.toInstance()
        val minutes = snoozeMinutes ?: instance.snoozeMinutes
        val snoozed = instance.snoozed(
            Clock.System.now().toEpochMilliseconds() + minutes * 60_000L,
        ).copy(snoozeMinutes = minutes)
        db.scheduledInstances().upsert(listOf(ScheduledInstanceEntity.of(snoozed)))
        if (!scheduler.schedule(snoozed)) audit("EXACT_DENIED", snoozed.id)
        setState(instance.id, AlarmState.SNOOZED)
        audit("SNOOZE", "${instance.id} +${minutes}m → ${snoozed.id}", entity)
        return snoozed.id
    }

    /** タイマーなど単発インスタンスを即座に予約する。OS に断られたら false */
    // WHY: 画面を離れて途中で切れると、行だけ残って鳴らないタイマーになる
    suspend fun scheduleAdhoc(instance: AlarmInstance): Boolean = withContext(Dispatchers.IO + NonCancellable) {
        val booked = writeAdhoc(instance)
        if (booked) onScheduleChanged?.invoke()
        booked
    }

    /** 正確なアラームの許可があるか。予約を断られた時に、許可を確かめてもらうかを決める */
    fun canScheduleExact(): Boolean = scheduler.canScheduleExact()

    /** 行を書いて予約する。onScheduleChanged は呼ばない (呼び出し側がロックを放してから呼ぶ)。予約まで通ったら true */
    private suspend fun writeAdhoc(instance: AlarmInstance): Boolean {
        // タイマー自体はスヌーズ分数を持たないので、設定の既定を載せる
        val inst = instance.copy(
            snoozeMinutes = ScheduleSettings.of(settings.flow.first()).defaultSnoozeMinutes,
        )
        db.scheduledInstances().upsert(listOf(ScheduledInstanceEntity.of(inst)))
        if (!scheduler.schedule(inst)) {
            db.scheduledInstances().setCancelledIfLive(inst.id)
            audit("EXACT_DENIED", "adhoc ${inst.id}")
            return false
        }
        audit("SCHEDULE", "adhoc ${inst.id} @${inst.triggerAtMillis}")
        return true
    }

    /**
     * 通知アラーム (`nf:`) を予約する。元アプリが同じ通知キーで出し直しても、同じ鎖
     * (`nf:X` とスヌーズの子 `nf:X:snz*`) の状態で次のように分ける (#371)。
     * 1. PENDING か FIRED がある: 何も書かない (鳴動待ち・鳴動中を上書きしない)
     * 2. DISMISSED がある: 最後に止めてから [NOTIFICATION_REPOST_WINDOW_MS] 未満なら鳴らさず記録を 1 行書く。以上なら鳴らす。
     *    ただし [contentKey] (題と本文の印) があり、前に鳴らした時の印と違う時は、窓の中でも鳴らして `NF_NEW_CONTENT` を書く (#384)。
     *    保存した印が無い・印が同じ・[contentKey] が null の時は今までどおり鳴らさない
     * 3. それ以外: [scheduleAdhoc] と同じに鳴らす
     * 止めた時刻は DISMISS の記録の行から読む (プロセスが落ちても残る)。読めなければ鳴動時刻から数える。
     * 落とした出し直しは窓を延ばさない (印も書き換えない)。印と `NF_NEW_CONTENT` の記録は予約できた時だけ書く。
     * 確かめと書き込みは [ringTransitionLock] の中で行う
     */
    suspend fun scheduleNotificationAlarm(instance: AlarmInstance, contentKey: String? = null) = withContext(Dispatchers.IO) {
        val changed = ringTransitionLock.withLock {
            val chain = db.scheduledInstances().chainOf(instance.id)
            val states = chain.map { it.state }.toSet()
            if (AlarmState.PENDING.name in states || AlarmState.FIRED.name in states) {
                return@withLock false
            }
            val dismissed = chain.filter { it.state == AlarmState.DISMISSED.name }
            // 窓の中なのに内容が変わっていて鳴らす時だけ、止めてからの秒数を持つ (予約できた後に記録する)
            var newContentElapsed: Long? = null
            if (dismissed.isNotEmpty()) {
                val stoppedAt = db.auditLog().latestAtMillis("DISMISS", dismissed.map { it.id })
                    ?: dismissed.maxOf { it.triggerAtMillis }
                val elapsed = nowMillis() - stoppedAt
                // 時計が止めた後に戻った (elapsed < 0) 時は窓の外とみなして鳴らす
                if (elapsed in 0 until NOTIFICATION_REPOST_WINDOW_MS) {
                    val saved = notificationContents.get(instance.id)
                    if (contentKey != null && saved != null && saved != contentKey) {
                        newContentElapsed = elapsed
                    } else {
                        audit(
                            "NF_REPOST_SKIP",
                            "${instance.id}: 止めて ${elapsed / 1000} 秒なので出し直しを鳴らさない",
                            dismissed.maxByOrNull { it.triggerAtMillis },
                        )
                        return@withLock false
                    }
                }
            }
            val scheduled = writeAdhoc(instance)
            if (scheduled) {
                if (dismissed.isNotEmpty()) jp.calendaralarm.app.engine.AlarmService.clearDismissed(instance.id)
                if (contentKey != null) notificationContents.put(instance.id, contentKey, nowMillis())
                newContentElapsed?.let { elapsed ->
                    // detail には題も本文も入れない。記録の title 列には、止めた行の題 (前に鳴らした時のもの) が入る
                    audit(
                        "NF_NEW_CONTENT",
                        "${instance.id}: 止めて ${elapsed / 1000} 秒だが内容が変わったので鳴らす",
                        dismissed.maxByOrNull { it.triggerAtMillis },
                    )
                }
            }
            scheduled
        }
        if (changed) onScheduleChanged?.invoke()
    }

    // ---- 設定の変更から再同期 ----

    /** 予約に効く設定の欄。再同期はこの型だけを読む。欄を足すと見張りの対象にもなる (#231 #255) */
    data class ScheduleSettings(
        val defaultMinutesBefore: Int,
        val defaultSnoozeMinutes: Int,
        val defaultStartAction: EventAction,
        val defaultReminderAction: EventAction,
        val inviteFilter: InviteFilter,
        val eventTypeFilter: EventTypeFilter,
        val googleAccountEmails: Set<String>,
        val accountSettings: Map<String, AccountSetting>,
        val importEventReminders: Boolean,
        val extraReminderOffsets: List<Int>,
        val muteAll: Boolean,
        /** 「カレンダーの通知どおり」(#482) */
        val followCalendarReminders: Boolean = false,
    ) {
        companion object {
            fun of(s: SettingsRepository.Settings) = ScheduleSettings(
                defaultMinutesBefore = s.defaultMinutesBefore,
                defaultSnoozeMinutes = s.defaultSnoozeMinutes,
                defaultStartAction = s.defaultStartAction,
                defaultReminderAction = s.defaultReminderAction,
                inviteFilter = s.inviteFilter,
                eventTypeFilter = s.eventTypeFilter,
                googleAccountEmails = s.googleAccountEmails,
                accountSettings = s.accountSettings,
                importEventReminders = s.importEventReminders,
                extraReminderOffsets = s.extraReminderOffsets,
                muteAll = s.muteAll,
                followCalendarReminders = s.followCalendarReminders,
            )
        }
    }

    /**
     * 予約に効く設定 (ScheduleSettings の13欄) が変わったら再同期する (#231 #255)。保存した層の flow を
     * 見張るので、設定画面を閉じても、アプリを開き直さなくても、予約済みのアラームが新しい設定に合う。
     * 最初の値は起動時の状態なので再同期しない (起動時の再同期は別の入口が行う)。
     * 再同期の途中で設定が何回変わっても、終わった後の再同期は1回にまとめる (conflate)。
     * 途中の再同期を取り消すと DB と AlarmManager への書き込みが半分で止まるので collectLatest は使わない。
     * 設定の読み取り (DataStore) が例外を投げても見張りを止めず、間を空けて読み直す。
     * 止まると次の起動まで設定の変更が予約に入らないため
     * @param onFirstValue 最初の値を受け取った時に呼ぶ (試験が変更を入れる時を決めるため)
     * @param source 見張る設定。既定は settings.flow。試験が読み取りの失敗を入れるための口
     */
    fun watchScheduleSettings(
        scope: CoroutineScope,
        onFirstValue: () -> Unit = {},
        source: Flow<SettingsRepository.Settings> = settings.flow,
    ): Job = scope.launch {
        var first = true
        source
            .retryWhen { e, attempt ->
                if (e is CancellationException) {
                    false
                } else {
                    Log.w(TAG, "設定の読み取りに失敗した。読み直す", e)
                    // 1秒から倍にして60秒まで間を空ける
                    delay(minOf(60_000L, 1_000L shl attempt.toInt().coerceAtMost(6)))
                    true
                }
            }
            .map { ScheduleSettings.of(it) }
            .distinctUntilChanged()
            .conflate()
            .catch { e -> Log.w(TAG, "設定の見張りが止まった", e) }
            .collect {
                if (first) {
                    first = false
                    onFirstValue()
                    return@collect
                }
                try {
                    resync("settings")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // 見張りを止めない。次の変更か定期の再同期で直る
                    Log.w(TAG, "設定の変更の後の再同期に失敗", e)
                }
            }
    }

    // ---- 展開・適用 ----

    /**
     * DB の PENDING を近い順に AlarmManager へ張り直す (#356)。カレンダーは読まない。
     * 期限切れと猶予内の過ぎた行の扱いは [resync] と同じ。期限切れ以外は、行の状態と時刻を変えない。
     * 復元の門は呼び出し側が待つ (ロック中の起動では待てないため)。
     * 設定 (すべてミュート) は、最初のロック解除の前なら写しを読む (#266)。
     * @return 予約できた件数
     */
    suspend fun rearmPending(reason: String): Int = withContext(Dispatchers.IO) {
        val now = Clock.System.now().toEpochMilliseconds()
        val muteAll = ScheduleSettings.of(settings.forRing()).muteAll
        val armed = ringTransitionLock.withLock {
            val enabledAlarmIds = db.standaloneAlarms().all().filter { it.enabled }.map { it.id }.toSet()
            val rows = db.scheduledInstances().pending().mapNotNull { it.toRowOrNull() }
            val overdue = ScheduleReconciler.overdueIds(rows, now).toSet()
            val count = rows.map { it.instance }
                .filterNot { it.id in overdue }
                // WHY: 設定を変えた直後に電源が切れると、再同期が取り消すはずの行が残る。猶予内だとここで鳴ってしまう
                .filterNot { inst ->
                    val parent = inst.standaloneAlarmId
                    (parent != null && parent !in enabledAlarmIds) ||
                        (muteAll && inst.delivery == EventAction.ALARM &&
                            inst.kind != AlarmKind.TIMER && inst.kind != AlarmKind.NOTIFICATION)
                }
                .sortedBy { it.triggerAtMillis }
                .count { inst ->
                    currentCoroutineContext().ensureActive()
                    val accepted = scheduler.schedule(inst.copy(triggerAtMillis = maxOf(inst.triggerAtMillis, nowMillis())))
                    noteAccepted(inst, accepted)
                    if (!accepted) audit("EXACT_DENIED", "$reason ${inst.id}")
                    accepted
                }
            // WHY: RESYNC で書くと、診断の「最後の同期」がカレンダーを見ていない張り直しを指す。
            // ロックの外で書くと、後から走った再同期の記録が先に入り、emulator の試験が順番を読み違える
            audit("BOOT_REARM", "reason=$reason armed=$count")
            count
        }
        // WHY: 見逃しの後始末はウィジェットの更新を待つ。先に行うと、放送の枠を使い切って 1 件も張れない事がある
        markMissed(now)
        armed
    }

    /**
     * 全ソースを再展開して予約を理想状態に合わせる。
     * カレンダー権限が無くても単発アラームは展開する（部分動作を優先）。
     */
    suspend fun resync(reason: String): ResyncResult = withContext(Dispatchers.IO) {
        // 復元後の削除が済むまで待つ (#269)。門は削除と印の消費だけで開く
        restoreGate?.await()
        // WHY: 下の通信が長引いても、見逃しは先に知らせる
        val early = missOverdue(Clock.System.now().toEpochMilliseconds()).second
        // WHY: 通信が長引く間も鳴り続けないよう、消された予定の鳴動は先に止める
        stopRingWhoseEventDeleted()
        val googleTypes = runCatching { googleTypesForResync() }
        // WHY: runCatching は打ち切りも受け取る。読み取りの失敗と取り違えて先へ進めない
        currentCoroutineContext().ensureActive()
        val rebooked = rebook(reason, googleTypes)
        // WHY: 上の確認の後、予約を直すまでの間に鳴り始めた行は、予約の取り消しの対象から外れている
        stopRingWhoseEventDeleted()
        listOfNotNull(early, rebooked.announcing).joinAll()
        resyncs.update { it + 1 }
        onScheduleChanged?.invoke()
        rebooked.result
    }

    /** 再同期が読む予定の範囲を必ず覆う幅で引く。14日先の鳴動に、画面で選べる前倒しの上限 (31日未満) と、[rebookLock] を待つ間の1日を足す */
    private suspend fun googleTypesForResync(): Map<String, String> {
        val appSettings = ScheduleSettings.of(settings.flow.first())
        if (appSettings.googleAccountEmails.isEmpty() || !hasCalendarPermission()) return emptyMap()
        val now = Clock.System.now()
        return fetchGoogleTypes(
            appSettings,
            (now - 14.days).toEpochMilliseconds(),
            (now + (14 + 31 + 1).days).toEpochMilliseconds(),
        )
    }

    /** @property announcing 見逃しの知らせの仕事。見逃しが無ければ null */
    private class Rebooked(val announcing: Job?, val result: ResyncResult)

    /**
     * 予約を理想状態に合わせる。時計は順番が来てから読む。
     * @param googleTypes 先に引いた Google の予定の種類。null ならカレンダーを読まず、予定の予約はそのまま残す
     */
    private suspend fun rebook(reason: String, googleTypes: Result<Map<String, String>>?): Rebooked =
        rebookLock.withLock {
            expandAndApply(reason, Clock.System.now(), googleTypes).also { if (it.result.changed) bookingChanges.incrementAndGet() }
        }

    private suspend fun expandAndApply(reason: String, now: Instant, googleTypes: Result<Map<String, String>>?): Rebooked {
        // 差分計算は desired に無い PENDING を CANCELLED に倒すため、期限切れを
        // 先に MISSED 化しないと「鳴らせなかった」事実が通知も状態も残さず消える。
        // boot/時刻変更/手動/アプリ起動のどの入口からでも必ずここを通る。
        val announcing = missOverdue(now.toEpochMilliseconds()).second
        val horizon = now + 14.days
        val desired = mutableListOf<AlarmInstance>()

        // 全部の行は先に読む。蘇生防止・単発アラームの消費判定・持ち越しの判定は ScheduleReconciler が行う
        val allRows = db.scheduledInstances().all()
        afterResyncReadForTest?.invoke()

        // 単発/繰り返しアラーム。「1回のみ」の使い切りの絞り込みは reconcile が行う (展開は全部出す)
        val appSettings = ScheduleSettings.of(settings.flow.first())
        val standalones = db.standaloneAlarms().all().map { it.toModel() }
        standalones.forEach { alarm ->
            // 一括ミュート中は単発/繰返しアラーム自体を展開しない (全部 ALARM 鳴動のため)
            if (!appSettings.muteAll) {
                desired += AlarmExpander.expandStandalone(alarm, now = now, days = 14)
            }
        }

        // カレンダーイベント
        // 「権限が無い」と「読み取り自体が失敗」を区別する。後者 (同期中の
        // 権限剥奪・プロバイダ障害) では既存の EVENT 予約を維持し、一時的な
        // 障害で予定アラームが全部キャンセルされるのを防ぐ。
        var keepPendingEvents = googleTypes == null
        var calendarRead = ResyncResult.CalendarRead.OK
        // スヌーズ中インスタンスの親がまだ「鳴らすべき」かの判定に使う。
        // 読み取り失敗時は空のまま (keepPendingEvents 経路で保護される)。
        var liveEventKeys = emptySet<String>()
        if (googleTypes != null && hasCalendarPermission()) {
            val (prefBinding, identities) = readBoundCalendarPrefs()
            afterPrefBindForTest?.invoke()
            val prefRows = prefBinding.byCalendarId.values.toList()
            // 何分前を選んでいないカレンダー。アカウントの既定に従わせる (#74)
            val minutesFollowDefault = prefRows.filter { it.minutesBefore == null }.map { it.calendarId }.toSet()
            val prefs = prefRows.associate {
                it.calendarId to AlarmRule(
                    enabled = it.enabled,
                    minutesBefore = it.minutesBefore ?: appSettings.defaultMinutesBefore,
                    allDayMinutes = it.allDayMinutes,
                    extraOffsets = it.extraOffsetsCsv.toOffsets(),
                    startAction = it.startAction.toAction(),
                    reminderAction = it.reminderAction.toAction(),
                    // カレンダーで「何分前」を選んでいなければ「カレンダーの通知どおり」に従う (#482)
                    followCalendarReminders = appSettings.followCalendarReminders && it.minutesBefore == null,
                )
            }
            val overrideRows = db.eventOverrides().all()
            val storedOverrides = overrideRows.associate {
                it.instanceKey to EventOverride(
                    action = it.action.toActionOrNull(),
                    minutesBefore = it.minutesBefore,
                    extraOffsets = it.extraOffsetsCsv?.toOffsets(),
                    originKey = it.originKey,
                )
            }
            var overrides = storedOverrides
            // DB への書き込みは展開に成功した後に行う。書き込みの失敗を読み取りの失敗と取り違えないため
            var pendingCarry: jp.calendaralarm.app.shared.logic.OverrideCarry.Result? = null
            val snoozeDefault = appSettings.defaultSnoozeMinutes
            // calendar_prefs 行が無いカレンダーはグローバル既定が効く。
            // アジェンダ表示も同じ既定を読むため、UIとエンジンを一致させる。
            val defaultRule = AlarmRule(
                minutesBefore = appSettings.defaultMinutesBefore,
                startAction = appSettings.defaultStartAction,
                reminderAction = appSettings.defaultReminderAction,
                followCalendarReminders = appSettings.followCalendarReminders,
            )
            val expanded = runCatching {
                // 鍵の材料 (アカウント・同期用の ID など) を読めない時は、控えの行番号で設定を引くと
                // 行番号が入れ替わった端末で別のカレンダーに効いてしまう。カレンダー一覧の読み取り失敗と同じ扱いにする (#268)
                check(identities != null) { "calendar identities unreadable" }
                // カレンダー一覧の読み取り失敗は予定の読み取り失敗と同じ扱いにする (下の runCatching で前回の予約を維持)。
                // 鳴らさないアカウントを無視して鳴らすことも、全部止めることもしない
                val calendarList = calendarReader.calendars()
                // アカウント単位の設定 (使う / 鳴らす / 何分前) を配下カレンダーへ当てはめる (#74)
                val accountApplied = jp.calendaralarm.app.shared.logic.AccountRules.apply(
                    calendarList, appSettings.accountSettings, prefs, defaultRule, minutesFollowDefault,
                )
                // 未来側は「何分前」の最大分だけ horizon より先まで読む (#143)。
                // 開始が14日より先でも、共通リマインダーなどの前倒しで鳴動が14日以内に入るため。
                // 予約の範囲は展開側が鳴動時刻で horizon に切るので変わらない
                val fetchUntil = horizon + maxOf(
                    AlarmExpander.fetchLeadMinutes(
                        accountApplied.calendarRules.values + defaultRule,
                        overrides.values,
                        appSettings.extraReminderOffsets,
                    ),
                    // 予定側のリマインダーは読むまで分からないので、取り込む時は上限 (4週) まで読む
                    // 「カレンダーの通知どおり」も取り込みのスイッチに関わらず予定側の通知を使う (#482)
                    if (appSettings.importEventReminders || appSettings.followCalendarReminders) {
                        AlarmExpander.MAX_EVENT_REMINDER_MINUTES
                    } else {
                        0
                    },
                ).minutes
                // 過去側はグレース幅ではなく14日に広げる。スヌーズ連鎖が親予定の
                // 開始から長く伸びても liveEventKeys が親を見失わず、スヌーズ子が
                // 無言キャンセルされない。in-window 外の予定は展開側で弾かれる。
                // MINUTES_DEFAULT (-1) はここでは解決しない。終日の明示通知 (>0) は
                // 現地0時基点、0分と既定値は鳴動時刻基点と基点が違うため、生値を見ないと
                // 展開側が区別できない (#382)。一覧表示側は upcomingEvents で別途解決する
                val events = calendarReader.events(
                    (now - 14.days).toEpochMilliseconds(),
                    fetchUntil.toEpochMilliseconds(),
                ).withGoogleTypes(googleTypes.getOrThrow())
                // 予定があるのにカレンダーが1件も読めないのは一覧の読み取り失敗。
                // アカウント設定があるとアカウントへ当てはめられないので、前回の予約を維持する
                check(calendarList.isNotEmpty() || events.isEmpty() || appSettings.accountSettings.isEmpty()) {
                    "calendar list is empty while events exist"
                }
                // 予定の時刻が動いても予定ごとの指定を引き継ぎ、終わった回の指定は消す (#243)。
                // 読み取りに成功した時だけ行う (失敗時はどの指定もはぐれて見えるため)
                val carry = jp.calendaralarm.app.shared.logic.OverrideCarry.reconcile(
                    storedOverrides, events, now.toEpochMilliseconds(), 1.days.inWholeMilliseconds,
                    fromMillis = (now - 14.days).toEpochMilliseconds(),
                    untilMillis = fetchUntil.toEpochMilliseconds(),
                )
                overrides = carry.overrides
                pendingCarry = carry
                val disabledCalIds = accountApplied.disabledCalendarIds
                liveEventKeys = events.asSequence()
                    .filter { overrides[it.instanceKey]?.muted != true }
                    .filter { it.calendarId !in disabledCalIds }
                    .map { it.instanceKey }
                    .toSet()
                AlarmExpander.expandEvents(
                    events = events,
                    calendarRules = accountApplied.calendarRules,
                    overrides = overrides,
                    disabledCalendarIds = disabledCalIds,
                    now = now, horizon = horizon,
                    zone = TimeZone.currentSystemDefault(),
                    defaultRule = defaultRule,
                    inviteFilter = appSettings.inviteFilter,
                    eventTypeFilter = appSettings.eventTypeFilter,
                    importEventReminders = appSettings.importEventReminders,
                    // 上で生値を通した MINUTES_DEFAULT (-1) を展開側で既定分数に解決する (#382)
                    defaultReminderMinutes = appSettings.defaultMinutesBefore,
                    muteAll = appSettings.muteAll,
                    commonExtraOffsets = appSettings.extraReminderOffsets,
                )
            }.getOrNull()
            if (expanded != null) {
                pendingCarry?.let {
                    applyOverrideCarry(overrideRows, it)
                    movedKeys.update { known -> known.mapValues { (_, key) -> it.moved[key] ?: key } + it.moved }
                }
                applyPrefBinding(prefBinding)
                // イベント由来インスタンスは固有のスヌーズ設定を持たないため
                // 設定の既定を載せる
                desired += expanded.map { it.copy(snoozeMinutes = snoozeDefault) }
            } else {
                audit("ERROR", "カレンダー読み取り失敗: 既存の予定アラームを維持")
                keepPendingEvents = true
                calendarRead = ResyncResult.CalendarRead.FAILED
            }
        } else if (googleTypes != null) {
            calendarRead = ResyncResult.CalendarRead.NO_PERMISSION
        }

        // 待っている鳴動のうち、もう展開されない予定を取り消す。終了済みの同 id を除く前の展開で判断する
        cancelStaleWaitingEvents(desired.associate { it.id to it.delivery }, canJudge = !keepPendingEvents && hasCalendarPermission())

        // 書き戻しは鳴動・停止・スヌーズと同じロックの中で行う (#232)。
        // 上の読み取りから後にカレンダーの読み取りなどを挟むので、その間に状態が変わった行がある。
        // ロックの中で読み直し、蘇生させない状態 (鳴動中・停止・スヌーズ・見逃し・飛ばし) になった行は書き戻さない。
        // 読んだ時にもう取り消し (CANCELLED) だった行は今までどおり、理想状態にあれば予約し直す (スイッチを ON に戻した時など)。
        // 読み取りの後にできた PENDING の行 (スヌーズの子など) は、この再同期では触らない (次の再同期で扱う)。
        // 再同期の全体はロックに入れない: カレンダーを読む間に停止ボタンが待たされるため
        val applied = ringTransitionLock.withLock {
            val decision = ScheduleReconciler.reconcile(
                ScheduleReconciler.Input(
                    nowMillis = now.toEpochMilliseconds(),
                    rowsAtRead = allRows.mapNotNull { it.toRowOrNull() },
                    rowsNow = db.scheduledInstances().all().mapNotNull { it.toRowOrNull() },
                    expanded = desired,
                    // すべてミュート中は親を無効として渡す。親が有効のままだと、鳴動前に押したスヌーズの子が
                    // 持ち越されて、ミュートしたのに鳴る (タイマーと通知は親を持たないので変わらない)
                    standalone = if (appSettings.muteAll) standalones.map { it.copy(enabled = false) } else standalones,
                    keepEventRows = keepPendingEvents,
                    // WHY: 断られた過ぎた回を予約済みと見ると、取り消しに変わって見逃しの記録が残らない
                    unarmedPendingIds = standaloneAccepted.value.filterValues { !it }.keys,
                    liveEventKeys = liveEventKeys,
                    // 一度も予約していない予定の過ぎた鳴動は鳴らさず SKIPPED にする (iOS は今すぐ鳴らす)
                    skipUnarmedPastEvents = true,
                    // 予定のスヌーズの子 (鳴動) も、ミュート中は持ち越さない
                    muteAll = appSettings.muteAll,
                ),
            )
            // WHY: RESYNC で書くと、診断の「最後の同期」がカレンダーを見ていない予約を指す
            applyDecision(decision, reason, action = if (googleTypes == null) "SAVE_REARM" else "RESYNC")
        }
        return Rebooked(announcing, ResyncResult(calendarRead, applied.added, applied.cancelled, applied.refusedIds, movedKeys.value))
    }

    /** 試験用の差込口: 再同期が全行を読んだ直後に呼ぶ (#232 の競合の再現) */
    @Volatile internal var afterResyncReadForTest: (suspend () -> Unit)? = null

    /** 試験用の差込口: resync で readBoundCalendarPrefs() を呼んだ直後に呼ぶ (#268)。afterResyncReadForTest と同じ書き方 */
    @Volatile internal var afterPrefBindForTest: (suspend () -> Unit)? = null

    private class Applied(val added: Int, val cancelled: Int, val refusedIds: Set<String>)

    /**
     * [ScheduleReconciler] の決定を DB と AlarmManager へ適用する。
     * 順番は 取り消し → 予約 → SKIPPED → 今すぐ鳴らす。
     * 返すのは、新しく予約した数・取り消した数・断られた回
     */
    private suspend fun applyDecision(d: ScheduleReconciler.Decision, reason: String, action: String): Applied {
        var added = 0
        val refusedIds = mutableSetOf<String>()
        for (id in d.cancel) {
            scheduler.cancel(id)
            setState(id, AlarmState.CANCELLED)
        }
        // 差分が無い予約も毎回 AlarmManager に再主張する。
        // 再起動・強制終了・パッケージ更新で OS 側だけ消えるケースを潰すため。
        // 近い順に予約する (arm は鳴動時刻の早い順)。AlarmManager の同時予約上限 (500) に万が一
        // 触れた場合、最も遠い予約から落ちる退化になる (近い側が鳴れば
        // 次回 resync で空きができて遠い側が拾い直される)。
        if (d.arm.isNotEmpty()) {
            db.scheduledInstances().upsert(d.arm.map { ScheduledInstanceEntity.of(it) })
            d.arm.forEach {
                val accepted = scheduler.schedule(it)
                noteAccepted(it, accepted)
                // NOTE: arm には差分の無い予約も入るので、変わった物だけを数える
                if (accepted && it.id in d.changedIds) added++
                if (!accepted) {
                    refusedIds += it.id
                    audit("EXACT_DENIED", it.id)
                    setState(it.id, AlarmState.CANCELLED)
                }
            }
        }
        // 一度も予約していない ev: インスタンスの過去分 (リマインダー取込ONの
        // 初回 resync 等) は「元カレンダー側が既に通知した時刻」。後追いで
        // 不意に鳴らさず、次回展開からも外れるよう終端にする。鳴らせなかったのではなく
        // わざと鳴らさなかったので、見逃しの件数に入らない SKIPPED にする。
        // setState は UPDATE WHERE id のみで行が無いと更新0になるため、
        // 先に行を作ってから終端化する (残さないと次回 resync で再展開される)。
        for (skipped in d.skip) {
            db.scheduledInstances().upsert(listOf(ScheduledInstanceEntity.of(skipped)))
            // markSkipped はウィジェットの更新を呼ぶので、ロックの中では状態と記録だけ書く
            setState(skipped.id, AlarmState.SKIPPED)
            audit("SKIP", "${skipped.id}: 予約前に通知時刻が過ぎていた")
        }
        // グレース幅内の過去分: PENDING に戻して即時トリガ (サービス経由で鳴らす)
        for (fire in d.fireNow) {
            db.scheduledInstances().upsert(listOf(ScheduledInstanceEntity.of(fire)))
            val accepted = scheduler.schedule(fire.copy(triggerAtMillis = Clock.System.now().toEpochMilliseconds()))
            if (accepted) {
                added++
            } else {
                refusedIds += fire.id
                audit("EXACT_DENIED", fire.id)
            }
            noteAccepted(fire, accepted)
        }
        audit(
            action,
            "via=${ResyncRoute.of(reason)} reason=$reason +${d.changedIds.size + d.fireNow.size + d.skip.size} -${d.cancel.size} fire=${d.fireNow.size + d.skip.size}",
        )
        appScope.launch { pruneOldLogs() }
        return Applied(added, d.cancel.size, refusedIds)
    }

    /** 鳴動中にプロセスが殺された後の再起動用: 鳴動猶予内の最新 FIRED を返す。 */
    suspend fun firedWithinGrace(): AlarmInstance? {
        val since = Clock.System.now().toEpochMilliseconds() - AlarmExpander.FIRE_GRACE.inWholeMilliseconds
        return db.scheduledInstances().latestFiredSince(since)?.toInstance()
    }

    /**
     * おやすみモードで鳴らさなかった行を「鳴らせなかった」にする (#149)。鳴動中 (FIRED) のままの時だけ書き、
     * 先に停止された行を MISSED で上書きしない。停止・スヌーズと同じ [ringTransitionLock] の中で書き、
     * onScheduleChanged はロックを放してから呼ぶ。書いたら true (見逃しの通知はその時だけ出す)
     */
    suspend fun markDndSuppressed(id: String, detail: String): Boolean {
        beforeDndMarkForTest?.invoke()
        val done = ringTransitionLock.withLock {
            if (db.scheduledInstances().setMissedIfFired(id) == 0) return@withLock false
            val row = db.scheduledInstances().byId(id)
            audit("MISS", "$id: $detail", row)
            row?.standaloneAlarmId?.let { disableConsumedOneShots(setOf(it)) }
            true
        }
        if (done) onScheduleChanged?.invoke()
        return done
    }

    /** 試験用の差込口: [markDndSuppressed] の先頭で呼ぶ。DB 書き込みの失敗経路を作る */
    @Volatile internal var beforeDndMarkForTest: (suspend () -> Unit)? = null

    /** 試験用の差込口: [markMissed] が MISSED を書く直前に呼ぶ。id 指定・引数なしの両方 (#366) */
    @Volatile internal var beforeMissedWriteForTest: (suspend () -> Unit)? = null

    /** 試験用の差込口: 引数なしの [markMissed] が MISSED を書いた直後に呼ぶ (#356 の打ち切りの再現) */
    @Volatile internal var afterMissedWriteForTest: (suspend () -> Unit)? = null

    /**
     * 単発指定で MISSED 化する。鳴動を試みたが起動を OS に拒否された時などに使う。
     * 生存中 (PENDING/FIRED) の行だけを条件付き UPDATE で書くので、先に停止・スヌーズされた行は
     * 上書きしない。ロックは取らない ([rearmWaitingRings] など呼び出し元がロックの外にあるとは限らないため)。
     * @return 実際に MISSED にしたら true。false なら見逃しの通知を出さない
     */
    suspend fun markMissed(id: String, detail: String? = null): Boolean {
        beforeMissedWriteForTest?.invoke()
        if (db.scheduledInstances().setMissedIfLive(id) == 0) {
            audit("MISS_SKIP", "$id: 見逃しにする前に終わっていたので何もしない", db.scheduledInstances().byId(id))
            return false
        }
        val row = db.scheduledInstances().byId(id)
        audit("MISS", if (detail == null) id else "$id: $detail", row)
        row?.standaloneAlarmId?.let {
            disableConsumedOneShots(setOf(it))
        }
        onScheduleChanged?.invoke()
        return true
    }

    /** 予約前に時刻が過ぎた行を、見逃しに数えない終端 (SKIPPED) にする。ev: 専用なので単発アラームの消費は見ない */
    suspend fun markSkipped(id: String, detail: String): Boolean {
        if (db.scheduledInstances().setSkippedIfPending(id) == 0) return false
        audit("SKIP", "$id: $detail")
        onScheduleChanged?.invoke()
        return true
    }

    /**
     * 鳴動時刻が過去の PENDING 行を MISSED に整理し、変えた行があれば [onMissed] で知らせる（健全性チェック用）。
     * 戻り値は実際に変えた行の数 (読んだ後に停止された行は数えない)。
     */
    suspend fun markMissed(
        // 時計は1回だけ読む。期限の選び方と条件付きの書き込みで同じ cutoff を使う
        now: Long = Clock.System.now().toEpochMilliseconds(),
    ): Int {
        val (count, announcing) = missOverdue(now)
        announcing?.join()
        return count
    }

    /** [markMissed] の中身。MISSED を書くまで待ち、変えた行の数と、知らせの仕事 (無ければ null) を返す */
    private suspend fun missOverdue(now: Long): Pair<Int, Job?> {
        val stale = overduePending(now)
        beforeMissedWriteForTest?.invoke()
        if (stale.isEmpty()) return 0 to null
        // WHY: MISSED を書いた後に打ち切られると、次の回は対象外になり見逃しの知らせが永久に出ない。
        // NonCancellable だと打ち切った側 (BootReceiver の放送の枠) も終わるまで待たされるので、別の仕事にして待つ
        return appScope.async(Dispatchers.IO) {
            val count = writeMissed(stale, now)
            afterMissedWriteForTest?.invoke()
            count to announceMissed(count)
        }.await()
    }

    private suspend fun overduePending(now: Long): List<ScheduledInstanceEntity> {
        val rows = db.scheduledInstances().pending()
        val ids = ScheduleReconciler.overdueIds(rows.mapNotNull { it.toRowOrNull() }, now).toSet()
        return rows.filter { it.id in ids }
    }

    /**
     * [stale] のうち今も期限切れの PENDING を MISSED にし、使い切った1回のみのアラームを OFF にする。変えた行の数を返す。
     * @param savingId 同じトランザクションで保存し直すアラーム。OFF にしない
     */
    private suspend fun writeMissed(stale: List<ScheduledInstanceEntity>, now: Long, savingId: Long? = null): Int {
        val cutoff = now - AlarmExpander.FIRE_GRACE.inWholeMilliseconds
        // WHY: OFF を後から書くと、その間に利用者が入れ直したアラームまで OFF にする
        return db.withTransaction {
            val missed = stale.filter { db.scheduledInstances().setMissedIfOverduePending(it.id, cutoff) > 0 }
            missed.forEach { audit("MISS", it.id, it) }
            disableConsumedOneShots(missed.mapNotNull { it.standaloneAlarmId }.toSet() - setOfNotNull(savingId))
            missed.size
        }
    }

    private fun announceMissed(count: Int): Job? = if (count == 0) null else appScope.launch(Dispatchers.IO) {
        onMissed?.invoke(count)
        onScheduleChanged?.invoke()
    }

    /** 単発アラームの終端到達をアラーム本体の OFF に反映する。 */
    private suspend fun disableConsumedOneShots(alarmIds: Set<Long>) {
        if (alarmIds.isEmpty()) return
        val alarms = db.standaloneAlarms().all().associateBy { it.id }
        for (id in alarmIds) {
            val e = alarms[id] ?: continue
            // 消費されるのは「1回のみ」のアラームだけ (繰返しは消費しない)
            if (e.enabled && (e.repeatMode == "ONCE" || (e.repeatMode == null && e.daysMask == 0))) {
                db.standaloneAlarms().upsert(e.copy(enabled = false))
                audit("ALARM_OFF", "単発アラーム消費で停止: ${e.label} (id=$id)")
            }
        }
    }

    // ---- 設定更新 ----

    /**
     * 保存して予約し直すまで待ち、保存した id を返す。見逃しの知らせとウィジェットの更新は待たない。
     * WHY: 画面を閉じると呼び出し側は打ち切られる。保存だけ済んで予約が消えないよう、appScope で最後まで動かす
     */
    suspend fun upsertStandaloneAlarm(alarm: StandaloneAlarm): Long = appScope.async(Dispatchers.IO) {
        try {
            saveAndRebook(alarm)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // WHY: 画面を閉じた後は、例外を受け取る相手がいない
            audit("ERROR", "アラームの保存か予約に失敗: ${e.javaClass.simpleName}")
            throw e
        }
    }.await()

    private suspend fun saveAndRebook(alarm: StandaloneAlarm): Long {
        // WHY: 復元した別の端末の行を、下で見逃しと数えない (#269)
        restoreGate?.await()
        val entity = alarm.toEntity()
        val muteAll = ScheduleSettings.of(settings.flow.first()).muteAll
        val (id, missed) = ringTransitionLock.withLock {
            val now = nowMillis()
            var dropped = emptyList<String>()
            var upcoming = emptyList<AlarmInstance>()
            val saved = db.withTransaction {
                // WHY: 過ぎた回が残っていると、後の整理が保存したばかりの1回のみのアラームを使い切ったと見て OFF にする
                val missed = writeMissed(overduePending(now), now, savingId = entity.id)
                // WHY: 下の再同期を待つ間に、変える前の時刻で鳴る・期限切れになるのを防ぐ
                // スヌーズの子は、残すかどうかを再同期の判断に任せる
                dropped = db.scheduledInstances().pending()
                    .filter { it.standaloneAlarmId == entity.id && it.snoozeSeq == 0 }.map { it.id }
                dropped.forEach { db.scheduledInstances().setCancelledIfLive(it) }
                val rowId = db.standaloneAlarms().upsert(entity)
                val id = if (entity.id == 0L) rowId else entity.id
                if (alarm.enabled && alarm.effectiveRepeatMode() == RepeatMode.ONCE) {
                    // 単発アラームの再有効化は消費のリセット。終端行を消して
                    // 消費判定 (終端行の有無) に引っかからないようにする
                    db.scheduledInstances().deleteTerminalByAlarmId(id)
                }
                // WHY: この後すぐプロセスが終わっても、鳴る行を DB に残す。再起動の張り直しは PENDING の行だけを見る
                if (!muteAll) upcoming = upcomingOf(alarm.copy(id = id), now)
                db.scheduledInstances().upsert(upcoming.map { ScheduledInstanceEntity.of(it) })
                id to missed
            }
            // WHY: 前の保存で鳴り始めた回を、今回の保存で鳴る回と取り違えない (#280)
            standaloneAccepted.update { all -> all.filterKeys { !it.startsWith("sa:${saved.first}:") } }
            upcoming.forEach {
                // WHY: ここで投げると、残りの予約も下の再同期も行われない
                val accepted = runCatching { scheduler.schedule(it) }.getOrDefault(false)
                noteAccepted(it, accepted)
                if (!accepted) audit("EXACT_DENIED", it.id)
            }
            (dropped - upcoming.map { it.id }.toSet()).forEach { scheduler.cancel(it) }
            saved
        }
        announceMissed(missed)
        val reason = "alarm:$id updated"
        try {
            rebook(reason, googleTypes = null)
        } finally {
            resyncLater(reason)
        }
        onScheduleChanged?.let { appScope.launch(Dispatchers.IO) { it() } }
        return id
    }

    /**
     * 保存する [alarm] の、これから鳴る回。止めた回・飛ばす日などの決まりは再同期と同じ関数に任せる。
     * 時刻を過ぎた猶予内の回は入れない (今すぐ鳴らすかは、続く再同期がその時の時計で決める)
     */
    private suspend fun upcomingOf(alarm: StandaloneAlarm, now: Long): List<AlarmInstance> {
        val at = Instant.fromEpochMilliseconds(now)
        val rows = db.scheduledInstances().all().filter { it.standaloneAlarmId == alarm.id }.mapNotNull { it.toRowOrNull() }
        return ScheduleReconciler.reconcile(
            ScheduleReconciler.Input(
                nowMillis = now,
                rowsAtRead = rows,
                rowsNow = rows,
                expanded = AlarmExpander.expandStandalone(alarm, now = at, days = 14),
                standalone = listOf(alarm),
            ),
        ).arm.filter { it.snoozeSeq == 0 }
    }

    /** カレンダーも含めた再同期を、待たずに頼む。失敗は鳴動ログに残す */
    private fun resyncLater(reason: String): Job = appScope.launch(Dispatchers.IO) {
        try {
            resync(reason)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            audit("ERROR", "保存の後の再同期に失敗: ${e.javaClass.simpleName}")
        }
    }

    /** 保存した直後の [alarmId] が次に鳴る時刻。実際に予約した行から読む。予約が無ければ null (#280) */
    suspend fun nextStandaloneTriggerAt(alarmId: Long): Long? {
        val rows = db.scheduledInstances().liveForAlarm(alarmId)
        val accepted = standaloneAccepted.value
        // WHY: 今回の保存で予約した回は、ここで読む前に鳴り始めて FIRED になる事がある。前から鳴っている回は数えない
        return rows.firstOrNull {
            if (it.state == AlarmState.FIRED.name) accepted[it.id] == true else accepted[it.id] != false
        }?.triggerAtMillis
    }

    /** 保存した直後の [alarmId] に、これから鳴る回があるか。予約できたかは問わない */
    fun hasStandaloneOccurrence(alarmId: Long): Boolean =
        standaloneAccepted.value.keys.any { it.startsWith("sa:$alarmId:") }

    suspend fun deleteStandaloneAlarm(id: Long) {
        db.standaloneAlarms().delete(id)
        resync("alarm:$id deleted")
    }

    suspend fun setCalendarPref(
        calendarId: String,
        enabled: Boolean,
        /** null = このカレンダーでは選ばず、アカウントの既定に従う */
        minutesBefore: Int?,
        allDayMinutes: Int? = null,
        extraOffsets: List<Int>? = null,
        startAction: EventAction? = null,
        reminderAction: EventAction? = null,
    ) {
        // 設定は端末をまたいで変わらない鍵で保存する (#268)
        val (binding, identities) = readBoundCalendarPrefs()
        val bound = binding.bound[calendarId]
        // 識別情報を読めない (null か空の) 間は、記録の行番号が指す共有の行を別のカレンダーの物かもしれないので引き継がない
        val current = bound?.row?.takeIf {
            !identities.isNullOrEmpty() || CalendarPrefBinding.kindOf(it.calendarKey) == null
        }
        val identity = identities?.firstOrNull { it.id == calendarId }
        // 鍵が今の別のカレンダーと重なる時は共有の鍵へ移さず、今の鍵のまま保存する (片方の変更がもう片方に効かないように)
        val key = CalendarPrefBinding.saveKey(calendarId, identities, current)
        // WHY: 初めて保存する行に決め打ちの「鳴る」を入れると、ほかの項目を触っただけで全体の「鳴らさない」が効かなくなる
        val defaults = ScheduleSettings.of(settings.flow.first())
        db.withTransaction {
            // 共有の鍵の行から専用の旧形式の鍵へ移す時は、共有の行を他のカレンダーのために残す
            val leavesSharedRow = key == CalendarPrefEntity.legacyKey(calendarId) &&
                CalendarPrefBinding.kindOf(bound?.stored?.calendarKey.orEmpty()) != null
            if (bound != null && bound.stored.calendarKey != key && !leavesSharedRow) {
                db.calendarPrefs().delete(bound.stored.calendarKey)
            }
            db.calendarPrefs().upsert(
                CalendarPrefEntity(
                    calendarId = calendarId,
                    enabled = enabled,
                    minutesBefore = minutesBefore,
                    allDayMinutes = allDayMinutes ?: current?.allDayMinutes ?: 540,
                    extraOffsetsCsv = extraOffsets?.toCsv() ?: current?.extraOffsetsCsv ?: "",
                    startAction = startAction?.name ?: current?.startAction ?: defaults.defaultStartAction.name,
                    reminderAction = reminderAction?.name
                        ?: current?.reminderAction ?: defaults.defaultReminderAction.name,
                    calendarKey = key,
                    accountType = identity?.accountType ?: current?.accountType ?: "",
                    accountName = identity?.accountName ?: current?.accountName ?: "",
                ),
            )
        }
        resync("calendar pref")
    }

    /** [OverrideCarry] の結果を DB へ書く。古いキーの行を新しいキーで作り直し、元の回の印を書き足し、終わった回の行を消す (#243) */
    private suspend fun applyOverrideCarry(
        rows: List<EventOverrideEntity>,
        carry: jp.calendaralarm.app.shared.logic.OverrideCarry.Result,
    ) {
        if (carry.moved.isEmpty() && carry.dropped.isEmpty() && carry.originAdded.isEmpty()) return
        val readRows = rows.associateBy { it.instanceKey }
        try {
            var moved = 0
            // 途中で失敗して古いキーと新しいキーが両方残らないよう、まとめて 1 つのトランザクションで書く
            db.withTransaction {
                // WHY: カレンダーを読む間に利用者が指定を変えていることがある。読んだ時の写しで書くと、その指定が消える (#222)
                val current = db.eventOverrides().all().associateBy { it.instanceKey }
                // WHY: 繰り返しは全部の回が同じだけずれた時に限り付け替える。変わった回だけを残すとその形が崩れ、
                // 次の再同期でも移らない。予定ごと見送り、変えた後の再同期に新しい値でまとめて移させる。
                // 消された指定は移す物が無いので、残りを見送る理由にしない
                val changedSeries = carry.moved.keys
                    .filter { old -> current[old].let { it != null && it != readRows[old] } }
                    .map { it.substringBeforeLast(':') }.toSet()
                carry.moved.forEach { (old, new) ->
                    val row = current[old] ?: return@forEach
                    if (old.substringBeforeLast(':') in changedSeries) return@forEach
                    // WHY: 動いた後の回に先に付いた指定は、触った項目だけを持つ。残りは前の指定で埋める。
                    // 動作だけは埋めない。前の回の「鳴らさない」を写すと、いま触った回が黙って鳴らなくなる
                    val newer = current[new]
                    val originKey = carry.overrides[new]?.originKey
                    db.eventOverrides().upsert(
                        newer?.copy(
                            minutesBefore = newer.minutesBefore ?: row.minutesBefore,
                            extraOffsetsCsv = newer.extraOffsetsCsv ?: row.extraOffsetsCsv,
                            originKey = originKey,
                        ) ?: row.copy(instanceKey = new, originKey = originKey),
                    )
                    moved++
                    db.eventOverrides().delete(old)
                }
                carry.originAdded.forEach { key ->
                    current[key]?.let { db.eventOverrides().upsert(it.copy(originKey = carry.overrides[key]?.originKey)) }
                }
                carry.dropped.forEach { db.eventOverrides().delete(it) }
            }
            audit("OVERRIDE_CARRY", "moved=$moved dropped=${carry.dropped.size} origin=${carry.originAdded.size}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 今回の展開は付け替えた後の指定で済んでいる。次の再同期でもう一度付け替える
            audit("ERROR", "予定ごとの指定の付け替えに失敗: ${e.javaClass.simpleName}")
        }
    }

    /**
     * 指定を付け替えた予定の、動く前のキー → 今のキー。
     * WHY: 付け替えは先に走っていた再同期で済んでいる事がある。1回分の結果だけでは分からない
     */
    private val movedKeys = MutableStateFlow(emptyMap<String, String>())

    private val eventChangeLock = Mutex()

    /** @property saved 保存した後の指定。保存できなければ null */
    class EventChange(val saved: EventOverride?, val trouble: EventSwitchTrouble?)

    /**
     * 予定ごとの指定を、DB の今の値に [change] を当てて保存し、再同期する。保存した値は、再同期が落ちても戻さない。
     * 次の再同期で予約が追いつく
     */
    private suspend fun changeEvent(
        instanceKey: String,
        reason: String,
        change: (EventOverride) -> EventOverride,
    ): EventChange {
        val saved = runCatching { eventChangeLock.withLock { writeOverride(instanceKey, change) } }
        currentCoroutineContext().ensureActive()
        val booked = saved.mapCatching { resync(reason) }
        currentCoroutineContext().ensureActive()
        booked.exceptionOrNull()?.let { e ->
            // WHY: 記録も同じ DB に書く。DB の失敗でここも投げると、行が押せないまま固まる
            runCatching { audit("ERROR", "$reason: ${e.javaClass.simpleName}") }
        }
        val result = booked.getOrNull()
        // WHY: 予定の時刻が動いていると、指定は動いた後のキーへ移り、断られた予約もそのキーで返る。
        // 予定が元の時刻へ戻っている事もあるので、頼まれたキーも見る
        val prefixes = listOfNotNull(instanceKey, result?.movedKeys?.get(instanceKey)).map { "ev:$it:" }
        val trouble = when {
            saved.isFailure -> EventSwitchTrouble.NOT_SAVED
            // NOTE: カレンダーを読めなかった再同期は、予定の予約を前のまま残す
            result == null || result.calendar == ResyncResult.CalendarRead.FAILED -> EventSwitchTrouble.NOT_BOOKED
            result.calendar == ResyncResult.CalendarRead.NO_PERMISSION -> EventSwitchTrouble.NO_CALENDAR_PERMISSION
            result.refusedIds.any { id -> prefixes.any(id::startsWith) } -> EventSwitchTrouble.NOT_BOOKED
            else -> null
        }
        return EventChange(saved.getOrNull(), trouble)
    }

    private suspend fun writeOverride(instanceKey: String, change: (EventOverride) -> EventOverride): EventOverride {
        val current = db.eventOverrides().all().firstOrNull { it.instanceKey == instanceKey }
        val next = change(current?.toModel() ?: EventOverride())
        if (next == EventOverride()) {
            db.eventOverrides().delete(instanceKey)
        } else {
            db.eventOverrides().upsert(
                EventOverrideEntity(
                    instanceKey, next.action?.name, next.minutesBefore, next.extraOffsets?.toCsv(), current?.originKey,
                ),
            )
        }
        return next
    }

    /** null の項目は、今の指定のまま残す */
    suspend fun setEventOverride(
        instanceKey: String,
        action: EventAction?,
        minutesBefore: Int?,
        extraOffsets: List<Int>? = null,
    ): EventChange = changeEvent(instanceKey, "event override") { it.with(EventOverride(action, minutesBefore, extraOffsets)) }

    /**
     * 一覧の行のスイッチ (#51 PR2)。OFF は「鳴らさない」を書く。
     * ON は、指定を外すとそのまま鳴る予定なら指定を外してカレンダーの既定に戻す (通知だけの予定は通知のまま)。
     * 外すと鳴らない予定だけ「アラーム」を書く。何分前などの個別指定は残す
     */
    suspend fun setEventSwitch(item: AgendaItem, on: Boolean): EventChange =
        changeEvent(item.event.instanceKey, "event switch") { it.switched(item, on) }

    private fun EventOverride.switched(item: AgendaItem, on: Boolean) = copy(
        action = when {
            !on -> EventAction.MUTE
            item.defaultSilenced -> EventAction.ALARM
            else -> null
        },
    )

    private fun EventOverride.with(touched: EventOverride) = EventOverride(
        action = touched.action ?: action,
        minutesBefore = touched.minutesBefore ?: minutesBefore,
        extraOffsets = touched.extraOffsets ?: extraOffsets,
    )

    /**
     * 終了済み (PENDING 以外) インスタンス行を7日で削除する。
     * 7日以上前の発火は展開窓 (現在〜+14日) に二度と入らないため、
     * 削除しても終了状態の蘇生 (止めたアラームが再予約される) は起きない。
     */
    suspend fun pruneOldInstances() {
        val cutoff = Clock.System.now().toEpochMilliseconds() - 7L * 24 * 60 * 60 * 1000
        db.scheduledInstances().pruneTerminal(cutoff)
    }

    private suspend fun pruneOldLogs() {
        val cutoff = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
        // resync から独立したコルーチンで走るので、DB 障害を外へ出すとプロセスごと落ちる (#46)。
        // 古いログが残るだけなので、失敗は記録して次の resync に任せる
        try {
            db.auditLog().prune(cutoff)
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "古い鳴動ログの掃除に失敗", e)
        } catch (e: Exception) {
            Log.w(TAG, "古い鳴動ログの掃除に失敗", e)
        }
    }

    // ---- 変換 ----

    private fun EventOverrideEntity.toModel() = EventOverride(
        action = action.toActionOrNull(),
        minutesBefore = minutesBefore,
        extraOffsets = extraOffsetsCsv?.toOffsets(),
    )

    private fun String?.toAction(): EventAction =
        runCatching { EventAction.valueOf(this ?: "") }.getOrDefault(EventAction.ALARM)

    private fun String?.toActionOrNull(): EventAction? =
        this?.let { runCatching { EventAction.valueOf(it) }.getOrNull() }

    private fun StandaloneAlarmEntity.toModel() = StandaloneAlarm(
        id = id,
        enabled = enabled,
        hour = hour,
        minute = minute,
        daysOfWeek = maskToDays(daysMask),
        label = label,
        soundUri = soundUri,
        snoozeMinutes = snoozeMinutes,
        exceptions = exceptionsCsv.split(',')
            .filter { it.isNotBlank() }
            .mapNotNull { runCatching { LocalDate.parse(it.trim()) }.getOrNull() }
            .toSet(),
        muteUntilUnlock = muteUntilUnlock,
        repeatMode = repeatMode?.let { runCatching { RepeatMode.valueOf(it) }.getOrNull() },
        repeatInterval = repeatInterval,
        repeatAnchorMillis = repeatAnchorMillis,
    )

    private fun StandaloneAlarm.toEntity() = StandaloneAlarmEntity(
        id = id,
        enabled = enabled,
        hour = hour,
        minute = minute,
        daysMask = daysToMask(daysOfWeek),
        label = label,
        soundUri = soundUri,
        snoozeMinutes = snoozeMinutes,
        exceptionsCsv = exceptions.joinToString(",") { it.toString() },
        muteUntilUnlock = muteUntilUnlock,
        repeatMode = repeatMode?.name,
        repeatInterval = repeatInterval,
        repeatAnchorMillis = repeatAnchorMillis,
    )

    companion object {
        /** 終わった行。遅れて届いたスヌーズで子を作らない (#145) */
        private val TERMINAL_STATES = setOf(
            AlarmState.DISMISSED.name, AlarmState.MISSED.name,
            AlarmState.CANCELLED.name, AlarmState.SKIPPED.name,
        )
        /** 自動スヌーズの直後に届いた停止を「同時に押した」とみなす長さ (#145) */
        const val AUTO_SNOOZE_RACE_MS = 30_000L

        /** 予定が消えたかをカレンダーに聞く時間の上限 (#567)。放送の枠 (約10秒) の中で、鳴り始めを遅らせない長さ */
        internal const val CALENDAR_CHECK_TIMEOUT_MS = 1_000L
        /** 通知アラームを利用者が止めてから、同じ鎖の出し直しを鳴らさない長さ (#371) */
        const val NOTIFICATION_REPOST_WINDOW_MS = 10 * 60_000L
        /** 鳴らし直しの発火までの間。停止した鳴動の後始末 (通知の掃除など) が済んでから鳴らす */
        private const val REARM_DELAY_MS = 1_500L
        /** 待ちが複数ある時の発火のずらし幅。同じ時刻に重ねず、押し出しの順を安定させる */
        private const val REARM_STAGGER_MS = 500L
        private const val TAG = "AlarmRepository"
        private val MANUAL_SYNC_MIN_RUNNING = 400.milliseconds

        /** 「最近の鳴動」に出す結果 (停止・スヌーズ・鳴らず)。鳴った (FIRE) は必ずどれかと対になるので出さない */
        val RING_OUTCOME_ACTIONS = listOf("DISMISS", "SNOOZE", "MISS")

        // ビット: 1=SUN,2=MON,4=TUE,8=WED,16=THU,32=FRI,64=SAT
        fun daysToMask(days: Set<DayOfWeek>): Int = days.fold(0) { acc, d ->
            acc or (1 shl ((d.ordinal + 1) % 7))
        }

        fun maskToDays(mask: Int): Set<DayOfWeek> = DayOfWeek.entries
            .filter { mask and (1 shl ((it.ordinal + 1) % 7)) != 0 }
            .toSet()
    }
}
