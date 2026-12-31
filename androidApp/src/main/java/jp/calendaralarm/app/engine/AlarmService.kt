package jp.calendaralarm.app.engine

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import jp.calendaralarm.app.CalendarAlarmApp
import jp.calendaralarm.app.CrashReporter
import jp.calendaralarm.app.R
import jp.calendaralarm.app.data.SettingsRepository
import jp.calendaralarm.app.shared.logic.AlarmExpander
import jp.calendaralarm.app.shared.logic.RingRecord
import jp.calendaralarm.app.shared.model.AlarmInstance
import jp.calendaralarm.app.shared.model.AlarmState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 鳴動中のフォアグラウンドサービス。
 * 音とバイブを出し続け、鳴動画面を全面に上げるフルスクリーン通知を出す。
 * DISMISS/SNOOZE の全操作をここに集約し、鳴動状態は DB の監査ログに残す。
 */
class AlarmService : Service() {

    // MediaPlayer#prepare 等のブロッキングが鳴動開始を遅らせないよう IO で回す
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CrashReporter.coroutineHandler("AlarmService.scope"),
    )
    // mediaPlayer と同じく、生成スレッドと停止スレッドが異なるため
    // 世代撤退時の同一性判定 (===) が正しく見えるよう volatile にする
    @Volatile private var vibrator: Vibrator? = null
    @Volatile private var wakeLock: PowerManager.WakeLock? = null
    private var currentInstance: AlarmInstance? = null
    private var crescendoJob: kotlinx.coroutines.Job? = null
    private var ringTimeoutJob: kotlinx.coroutines.Job? = null

    // サービス死滅後に滞留中の beginRinging コルーチンが MediaPlayer を
    // 開始するのを防ぐフラグ。鳴り始めの一瞬に停止が押されると onDestroy の
    // 全体停止は mediaPlayer=null で空振りし、その後 start() が走って
    // サービス不在のまま音だけ鳴り続けるゾンビ状態になる (実機報告)。
    // IO ディスパッチャ上で開始されるので volatile で可視性を確保する。
    @Volatile private var destroyed = false
    // 停止 (stopRingingLocked) が走るたびに進む世代番号。beginRinging/startAudio は
    // 途中で世代が進んでいたら鳴動を開始しない。DISMISS/SNOOZE の
    // 停止直後に滞留コルーチンが start() へ滑り込む窓を塞ぐ
    @Volatile private var ringGen = 0
    // 書き込みと停止時の読み出しは ringLock 内だが、クレッシェンドの同一性判定
    // (mediaPlayer !== player) はロック外の別スレッドから読むので volatile にする。
    @Volatile private var mediaPlayer: MediaPlayer? = null

    // 世代検査と共有状態への代入を同じクリティカルセクションで行うための
    // ロック。検査〜代入を分けると旧世代の代入が新世代の参照を上書きして
    // その鳴動を停止不能にする (Devin Review BUG 指摘)。teardown 側の
    // ringGen++ も同じロック下で行い、adopt/claim との順序を一意にする
    private val ringLock = Any()
    // 鳴動座席を確保済み (先代を畳んだ) だが鳴動開始に至っていない対象の id。
    // 実際に鳴動を開始し得た時点で ringingInstanceId へ繰り上げられる。
    // 全アクセスは ringLock 内のみ (claim の対象判定に使う)
    private var pendingStartId: String? = null
    // ACTION_START を受理したがまだ座席を確保していない id 群。座席確保前の
    // 要求への停止は墓標だけで潰せるので、世代を進めて現行鳴動の上限タイマー等を
    // 巻き添えにしない。全アクセスは ringLock 内のみ
    private val requestedIds = mutableSetOf<String>()
    // 鳴動通知のチャンネル・全画面の入力 (バイブ・おやすみモード無視・全画面の強制)。サービス全体の 1 つの値にすると、
    // おやすみモードで鳴らさない後発の START が読み直して、鳴動中の先行の通知を後発の設定で張り替えてしまう。
    // そこで要求ごと (requestInputs) と、鳴動座席を取った鳴動 (seat) に分けて持つ。
    // requestInputs: 前面化前に読んだその要求自身の値。鳴らす経路へ進む時に prepareToRing で読んだ確定値へ更新する
    private val requestInputs = java.util.concurrent.ConcurrentHashMap<String, RingChannelInputs>()
    // 座席を取った (pendingStartId を立てた) 鳴動の id と入力。ringLock 内でだけ書き (畳む時に消す)、読みはロックなし。
    // 鳴動中・座席確保済みの鳴動の通知は、後発の要求が何を読んでも必ずこれで組む。
    // 前面化の通知は ringLock の外で組む (座席確保の待ちで startForeground の期限を食わない) ので、読みでロックを取らない
    @Volatile private var seat: Pair<String, RingChannelInputs>? = null
    // おやすみモードで鳴らさない要求の id (#149)。前面化の通知を出す前に決め、その要求の通知から全画面とバイブを外す。
    // サービス全体の 1 つの値にすると、同時に始まった別の要求が書き換えて取り違えるので、要求ごとに持つ
    private val dndSilentIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    // 直近に受け取ったコマンドの startId (ringLock 内のみ)。終了判定時点の値で
    // stopSelfResult すると、判定後に届いた ACTION_START があればサービスは止まらない
    // (引数なし stopSelf は判定〜停止の間に届いた新しい鳴動ごと殺す)
    private var latestStartId = 0
    // 直近に「アラートあり」で出した鳴動通知の対象。同じ鳴動の張替えでは再アラートせず、
    // 別の鳴動へ差し替わった時はヘッズアップ/FSI をもう一度出す
    @Volatile private var alertedInstanceId: String? = null
    // 鳴り始めの端末の状態 (#481)。鳴動の終わりに RING_END の1行を書くために id ごとに覚える。
    // 終わらせた経路が remove で取り出した時だけ書くので、1回の鳴動に記録は1行だけになる。
    // 記録のためだけの値で、鳴動・停止の判断には使わない
    private val ringStarts = java.util.concurrent.ConcurrentHashMap<String, RingFacts.Started>()

    private val app get() = application as CalendarAlarmApp

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        synchronized(ringLock) { latestStartId = startId }
        when (intent?.action) {
            ACTION_DISMISS -> {
                // 物理停止を最優先に潰す。DB記録が例外/遅延しても
                // 「UIは閉じたのに音だけ鳴り続ける」事故にしないため。
                // 対象一致の判定・世代奪取・資源の畳みを不可分に行う:
                // 別インスタンス宛の遅延 DISMISS が現行鳴動を殺したり、
                // 判定〜畳みの間に後発鳴動が生まれてそれを殺さないようにする
                val (claim, targetId) = claimTeardownFor(intent.getStringExtra(EXTRA_INSTANCE_ID)) {
                    // IDLE確定時に同じロック内で実行される。判定〜畳みの間に
                    // 新鳴動が始まってもその adopt はロック待ちになるので、
                    // ここで畳むUIは必ず滞留分 (BUG_0003)
                    removeRingNotification()
                    RingingOverlay.hide(this@AlarmService)
                }
                when (claim) {
                    // MATCHED/PENDING は claimTeardownFor のロック内で畳み済み。
                    // PENDING (座席確保済みの未開始鳴動) は先代を畳み済みなので、守るべき
                    // 他の鳴動は無い。採用済みの資源ごと現行と同じく畳んである
                    TeardownClaim.MATCHED, TeardownClaim.PENDING -> {
                        // 鳴動を畳んだ後に、止め方と秒数を読む (#481)。畳みと記録は独立で、記録の失敗は停止に響かない
                        val end = takeRingEnd(targetId, RingRecord.How.of(intent.getStringExtra(EXTRA_STOP_SOURCE)))
                        scope.launch {
                            runCatching { app.container.repository.onDismissed(targetId) }
                            recordRingEndDetached(targetId, end)
                            releaseWaitingRings(targetId)
                            finishIfIdle()
                        }
                    }
                    TeardownClaim.REQUESTED -> scope.launch {
                        // 座席確保前の要求は墓標で抑止済み。現行鳴動には触れない
                        // (後続の beginRinging が STALE_FIRE で通知を現行へ戻す)
                        runCatching { app.container.repository.onDismissed(targetId) }
                    }
                    TeardownClaim.BUSY -> {
                        // 別の鳴動が資源を持っている。それを殺さず対象の終端だけ記録する
                        scope.launch {
                            runCatching { app.container.repository.onDismissed(targetId) }
                            app.container.repository.audit(
                                "DISMISS_LATE", "${targetId ?: "(id不明)"}: 現行鳴動と不一致のため記録のみ")
                        }
                    }
                    TeardownClaim.IDLE -> scope.launch {
                        // 鳴動中・要求中ともに無し: 滞留UIは onIdle で畳み済み
                        runCatching { app.container.repository.onDismissed(targetId) }
                        releaseWaitingRings(targetId)
                        finishIfIdle()
                    }
                }
            }
            ACTION_SNOOZE -> {
                // 鳴動画面のプリセットからの分数指定 (未指定=インスタンス既定)
                val mins = intent.getIntExtra(EXTRA_SNOOZE_MINUTES, 0).takeIf { it > 0 }
                val (claim, targetId) = claimTeardownFor(intent.getStringExtra(EXTRA_INSTANCE_ID)) {
                    removeRingNotification()
                    RingingOverlay.hide(this@AlarmService)
                }
                when (claim) {
                    TeardownClaim.MATCHED, TeardownClaim.PENDING -> {
                        val end = takeRingEnd(targetId, RingRecord.How.of(intent.getStringExtra(EXTRA_STOP_SOURCE)))
                        scope.launch {
                            runCatching { app.container.repository.onSnoozed(targetId, mins) }
                            recordRingEndDetached(targetId, end)
                            releaseWaitingRings(targetId)
                            finishIfIdle()
                        }
                    }
                    TeardownClaim.REQUESTED -> scope.launch {
                        runCatching { app.container.repository.onSnoozed(targetId, mins) }
                    }
                    TeardownClaim.BUSY -> scope.launch {
                        runCatching { app.container.repository.onSnoozed(targetId, mins) }
                        app.container.repository.audit(
                            "SNOOZE_LATE", "${targetId ?: "(id不明)"}: 現行鳴動と不一致のため記録のみ")
                    }
                    TeardownClaim.IDLE -> scope.launch {
                        runCatching { app.container.repository.onSnoozed(targetId, mins) }
                        releaseWaitingRings(targetId)
                        finishIfIdle()
                    }
                }
            }
            else -> {
                // ACTION_START、または鳴動中にプロセスが殺された後の
                // START_STICKY null-intent 再起動。後者は明示 id が無いので
                // 鳴動猶予内の FIRED 行をDBから拾って鳴動を再開する。
                val explicitId = intent?.getStringExtra(EXTRA_INSTANCE_ID)
                if (explicitId != null) {
                    // コルーチン起動前に鳴動「要求」の対象 id を同期公開する。
                    // 通知表示〜鳴動開始までの窓に届く DISMISS を対象一致で畳める
                    // ようになる。鳴動中ID (ringingInstanceId) はここでは上書き
                    // しない: 要求時点で上書きすると A鳴動中にBが要求されただけで
                    // Aへの停止がBUSY化してAが殺せなくなる (BUG_0002)
                    synchronized(ringLock) { requestedIds += explicitId }
                }
                scope.launch {
                    val id = explicitId
                        ?: app.container.repository.firedWithinGrace()?.id
                    if (id == null) {
                        finishIfIdle()
                        return@launch
                    }
                    // チャンネル (バイブ有無・DND尊重か) と全画面の強制は前面化の通知で決まるので先に設定を読む。
                    // 前面化の期限があるので読めなければ「未確認」(鳴らす側の既定: バイブあり・おやすみモード中も鳴らす・全画面あり) で進み、
                    // 鳴らす経路へ進む時に確定値で張り替える。鳴らさないと読めた要求だけ、仮の通知に全画面とバイブを付けない
                    if (readRingChannelSettings(id)) dndSilentIds += id else dndSilentIds -= id
                    if (!startForegroundWithNotification(id)) {
                        // BOOT_COMPLETED 処理中など、鳴動 FGS の起動が
                        // 禁止されているコンテキスト。ここで例外を上げると
                        // クラッシュループになるので見逃し扱いにして静かに畳む。
                        synchronized(ringLock) { requestedIds -= id }
                        requestInputs.remove(id)
                        if (!isDismissed(id)) {
                            if (app.container.repository.markMissed(id, "鳴動サービスの前面化がOSに拒否")) {
                                MissedNotifier.post(this@AlarmService, null, id)
                            }
                        }
                        releaseWaitingRings(id)
                        finishIfIdle()
                        return@launch
                    }
                    beginRinging(id)
                }
            }
        }
        return START_STICKY
    }

    private suspend fun beginRinging(instanceId: String) {
        // 鳴らせるかどうか (行の有無・終端済み・猶予超過・ロック解除まで留保) は、座席を取る前に決める。
        // 座席を取ってから判定すると、鳴らずに抜ける後発が鳴動中の先行を黙らせてしまう (#84)。
        // 判定の間に届いた停止は、要求中 (requestedIds) として墓標に載るので座席確保で弾ける
        val ready = try {
            prepareToRing(instanceId)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // scope の handler は記録するだけで後始末をしない。ここで畳まないと requestedIds が残り、
            // 通知とサービスが居座り、待っている鳴動も鳴り直さない
            abortRingAfterFailure(instanceId, e)
            return
        }
        if (ready == null) {
            synchronized(ringLock) { requestedIds -= instanceId }
            requestInputs.remove(instanceId)
            // この要求が最後の要求だった場合、先に片付いた鳴動の時に保留された鳴らし直しをここで行う
            releaseWaitingRings(instanceId)
            // 自分の前面化で通知 (停止の宛先を含む) を差し替えているので、
            // 現行鳴動があればその停止UIへ戻す。無ければ滞留通知ごと畳む
            restoreOrFinish()
            return
        }
        val (instance, ringSettings) = ready
        // 利用者が「おやすみモード中も鳴らす」を OFF にしていて、おやすみモードが有効 (すべて許可以外のフィルタ) なら鳴らさない (#149、盤 p149)。
        // ON は許可が無くてもここでは止めない (OS のおやすみモード設定に任せる)。
        // 音は USAGE_ALARM なので、チャンネルの bypassDnd を外すだけではアラームのみ等のおやすみモードを素通りして鳴る。
        // 座席を取る前に判定し、音を出さないまま前面サービスと座席を上限まで握らず、すぐ「鳴らせなかった」で終える
        // (鳴動中の別アラームにも触れない)。後で気づけるよう見逃しの通知は出す
        val filterNow = readInterruptionFilter(this)
        val silenced = silencedByDnd(ringSettings.ignoreDnd, filterNow)
        // 同じ鳴動の二重 START (鳴動中・座席確保済み) や、判定中に届いた停止は通常の経路に任せる。
        // ここで MISSED を書くと、鳴っている最中の行や止めた行を「鳴らせなかった」で上書きしてしまう
        val handledElsewhere = synchronized(ringLock) {
            isDismissed(instanceId) || ringingInstanceId.value == instanceId || pendingStartId == instanceId
        }
        if (!handledElsewhere && silenced) {
            synchronized(ringLock) { requestedIds -= instanceId }
            withContext(NonCancellable) {
                // DB への書き込みが失敗しても、音は鳴らさず MISSED にも残らないので、通知まで消すと利用者は気づけない。
                // 通知は DB に依らないため、失敗は記録した上で出す。書けなかった false (先に停止された行) だけは出さない
                val marked = try {
                    app.container.repository.markDndSuppressed(
                        instanceId, "おやすみモード中は鳴らさない (おやすみモード中も鳴らす=OFF, filter=$filterNow)",
                    )
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.e(TAG, "おやすみモード中の見逃しを DB に書けなかった: $instanceId", e)
                    true
                }
                if (marked) MissedNotifier.post(this@AlarmService, alarmTitle(resources, instance), instanceId)
            }
            dndSilentIds -= instanceId
            requestInputs.remove(instanceId)
            releaseWaitingRings(instanceId)
            restoreOrFinish()
            return
        }
        // ここから先は鳴らす経路 (または二重 START・停止済みを通常の経路で処理)。この要求の全画面・バイブを戻し、
        // 前面化前に読めていなかった場合に備えて、いま読めた確定値へ入力を更新する (座席確保時にこれを取り込む)
        dndSilentIds -= instanceId
        requestInputs[instanceId] = RingChannelInputs.of(ringSettings)
        // 墓標確認・自世代確定・現行鳴動の停止・鳴動要求公開をひとつの
        // クリティカルセクションで行う。分割すると、その間に届く DISMISS が
        // 「確認〜停止」の窓で墓標済み要求を殺せずに現行鳴動が犠牲になるか、
        // 「確認〜公開」の窓で鳴動ゼロ(IDLE)判定のまま素通りして墓標済み
        // 要求が鳴る、という同族レースが残る。先に自世代を確定してから先代を
        // 畳むので、公開直後に届く DISMISS も PENDING 判定でこの要求だけ潰せる
        // 座席確保で押し出した先代 (鳴動中または座席確保済み) の id。押し出された側は
        // 止められたわけではないので墓標は立てず、待ち行列に載せて、
        // この鳴動が片付いた後に鳴らし直す (同時刻衝突ポリシー、#84)
        var displaced: String? = null
        var duplicate = false
        val gen = synchronized(ringLock) {
            requestedIds -= instanceId
            if (destroyed || isDismissed(instanceId)) {
                null
            } else if (ringingInstanceId.value == instanceId || pendingStartId == instanceId) {
                // 鳴らし直しの予約と元の発火が重なった等で、同じ鳴動の START が二重に届いた。
                // 座席を取り直すと自分の音を止めて鳴らし直すだけなので、何もしない
                duplicate = true
                null
            } else {
                displaced = (ringingInstanceId.value ?: pendingStartId)?.takeIf { it != instanceId }
                // 押し出された先代は鳴らし直す時に覚え直す。古い鳴り始めの値で後から記録しないよう捨てる (#481)
                displaced?.let { ringStarts.remove(it) }
                ringGen++
                // 前面化は維持する: 直前に自分の startForeground で出した通知を
                // ここで外すと、以後の鳴動は前面サービスでなくなり OS に畳まれ得る
                teardownRingLocked(keepForeground = true)
                pendingStartId = instanceId
                // 座席を取った鳴動の入力を確定する。以後この鳴動の通知はこれで組む
                seat = instanceId to (requestInputs[instanceId] ?: RingChannelInputs.of(ringSettings))
                requestInputs.remove(instanceId)
                ringGen
            }
        }
        if (gen == null) {
            if (!duplicate) {
                // 墓標済みか破棄済み: 他の鳴動へ一切触れず終端のみ記録して抜ける
                runCatching {
                    app.container.repository.audit("STALE_FIRE", "$instanceId: DISMISS済みのため鳴動を抑止")
                }
            }
            requestInputs.remove(instanceId)
            releaseWaitingRings(instanceId)
            restoreOrFinish()
            return
        }
        // 押し出した先代を鳴らし直しの待ち行列へ載せる。後発を鳴動中として公開したあとに行う:
        // 先に戻すと、先代の鳴動画面が後発へ追従する前に行の変化を見てしまう。
        // サービス停止 (onDestroy の scope.cancel) に埋もれないよう、アプリ寿命のスコープで最後まで走らせる。
        // 載せる前にプロセスが死んでも、先代は FIRED のまま残り、停止後の鳴らし直しが拾う
        val returnDisplaced: suspend () -> Unit = {
            displaced?.let { prev ->
                app.container.appScope.launch {
                    app.container.repository.onDisplaced(prev, instanceId)
                }.join()
                // 載せる前に後発が停止されていたら、その停止の解放は先代を見落としている。ここで解放し直す。
                // 別の鳴動が生きていれば解放は何もせず、その鳴動の終了時に任せる
                val tornDown = synchronized(ringLock) { destroyed || ringGen != gen }
                if (tornDown) releaseWaitingRings(instanceId)
            }
        }
        // 停止が先に届いていたら通知を出し直さない。
        // 放送経路の DISMISS は NotificationManager.cancel を先に実行済みなので、
        // ここで notify してしまうと取消後に通知だけが残るゾンビになる。
        // 世代が進んでいても全体停止は呼ばない (新しい鳴動を殺すので BUG_0001)。
        // この時点ではリソースを何も生成していないので、そのまま抜ければよい
        if (destroyed || ringGen != gen) {
            returnDisplaced()
            return
        }
        // 世代確定後にだけ自分のインスタンスを共有状態へ書く (stale 世代が
        // 書き残すと DISMISS の id フォールバックや救出経路が古い id を見る)
        // 鳴り始めの端末の状態 (#481)。ロックの外で読み、世代が現行の時だけ覚える
        val started = RingFacts.probeStart(this, ringSettings)
        if (!adoptIfCurrent(gen) {
            currentInstance = instance
            if (started != null) ringStarts[instanceId] = started else ringStarts.remove(instanceId)
            // タイトルが取れたので通知を張り替える。停止の世代前進と同じロック下で行う:
            // ロック外だと停止が通知を消した直後に張り替えが出し直し、通知だけ残る
            postRingNotification(instanceId)
        }) {
            returnDisplaced()
            return
        }
        startAudio(
            instance.soundUri ?: ringSettings.defaultSoundUri,
            volumePercent = ringSettings.alarmVolumePercent,
            crescendo = ringSettings.volumeCrescendo,
            gen = gen,
        )
        // 鳴動を実際に開始し得た時点で、公開IDを「要求中」から「鳴動中」へ
        // 繰り上げる (繰上げ前の要求は宛先違いの DISMISS で個別に潰せる)
        adoptIfCurrent(gen) {
            ringingInstanceId.value = instanceId
            pendingStartId = null
        }
        returnDisplaced()
        // startAudio 内で自分のプレイヤーは世代検査つきで畳まれているので、
        // 世代が進んでいたら新鳴動のリソースに触れないよう静かに抜ける
        if (destroyed || ringGen != gen) return
        // リソースは局所参照で生成し、世代がまだ現行の時だけ共有フィールド
        // へ adopt する。採用されなかったものは局所参照で畳み (新世代のもの
        // は止めない)、採用後に世代が進んだ分は新世代側の停止が畳む
        val myVibrator = if (ringSettings.vibrateWhileRinging) startVibration() else null
        if (myVibrator != null && !adoptIfCurrent(gen) { vibrator = myVibrator }) {
            runCatching { myVibrator.cancel() }
            return
        }
        val myWakeLock = acquireWakeLock()
        if (!adoptIfCurrent(gen) { wakeLock = myWakeLock }) {
            runCatching { myWakeLock?.let { if (it.isHeld) it.release() } }
            return
        }
        // 停止UIの確保: フルスクリーン Intent は API34+ で権限拒否され得るし、
        // 端末ロック解除中に他アプリが前面だと heads-up が畳まれて画面上の停止手段が無くなる。
        // SYSTEM_ALERT_WINDOW は BAL 対象外なので、許可済みなら FSI の可否に関係なく
        // 停止画面をオーバーレイでも出す (鳴動画面と共存しないよう後者が出れば畳む)。
        // 「フルスクリーンを強制」OFF なら通知の FSI と同じく全画面のオーバーレイも出さない (#153)
        val plan = StopUiPlan.of(
            StopUiPermissions.probe(this, ringSettings.vibrateWhileRinging, ringSettings.ignoreDnd),
            forceFullScreen = ringSettings.forceFullScreen,
            lockedOrScreenOff = lockedOrScreenOff(),
        )
        if (plan.showOverlay) {
            // 表示自体はメインスレッドで行い、成否はオーバーレイ側が鳴動ログへ記録する。
            // stillValid は addView 直前にメインスレッド上で評価される: 停止の hide が
            // 先に走っていたら attach を抑止し、ゾンビオーバーレイを防ぐ
            RingingOverlay.show(
                this, instance.id, alarmTitle(resources, instance),
                instance.snoozeMinutes.takeIf { it > 0 } ?: ringSettings.defaultSnoozeMinutes,
                ringSettings.snoozePresets,
                largeButtons = ringSettings.largeButtons,
                // 鳴動画面と同じ時刻・開始までの残り・テーマ色を出すために渡す (#336)
                triggerAtMillis = instance.triggerAtMillis,
                eventStartMillis = instance.eventStartMillis,
                themeId = ringSettings.themeId,
                stillValid = { synchronized(ringLock) { !destroyed && ringGen == gen } },
            )
        }
        if (plan.openScreen) openRingingScreen(instance.id, gen)
        // 停止経路が欠けた状態を鳴動ログに残し、次の「止まらない」報告をログだけで切り分ける。
        // 監査の失敗で鳴動処理ごと落とさない
        plan.warnings.forEach { w ->
            runCatching { app.container.repository.audit("WARN", "${instance.id}: $w") }
        }
        // 最終防衛線: 通知権限なし + FSI拒否 だと停止UIが1つも存在せず
        // 電源断まで鳴り続ける。上限に達したら自動停止して MISSED 扱いにする。
        // 「鳴動持続時間」(#148) を設定していればその秒数で自動停止。
        // 制限なし (0) は従来どおり10分の安全上限とする — 停止UIが無い構成で
        // 本当に無制限に鳴らすと電源断まで止まらないため、ここは競合の
        // infinite 相当を安全側に読み替える。
        // 上限タイマーの差し替えも世代ゲートの内側で行う。ゲート外で
        // cancel/assign すると新世代のタイマーを殺したり、stale 世代の
        // タイマーが残って後から現行世代の鳴動を止め得る
        // 鳴動ごとの設定の写し (ringSettings) から決める。サービス全体の値だと、同時に鳴り始めた
        // 別の鳴動が先に上書きして、この鳴動の上限を取り違える
        val ringTimeoutMs = if (ringSettings.ringDurationSec > 0) {
            ringSettings.ringDurationSec * 1000L
        } else {
            RING_TIMEOUT_MS
        }
        adoptIfCurrent(gen) {
            ringTimeoutJob?.cancel()
            ringTimeoutJob = scope.launch {
                kotlinx.coroutines.delay(ringTimeoutMs)
                // 発火時点で後始末権を奪取できた場合だけ、同じロック内で自分の鳴動を畳む。
                // 畳みの中でこのジョブ自身もキャンセルされるので、以降は NonCancellable で行う
                if (!stopIfCurrent(gen)) return@launch
                withContext(NonCancellable) {
                    // 自動スヌーズ (#145): 放置時に既定分数の再鳴動へ置き換える。
                    // 上限 (snoozeSeq が回数に達した連鎖) または OFF なら従来どおり MISSED。
                    // 「Alarm missed」相当の扱いは MISSED 一本化 — 上限到達後は
                    // 鳴らせなかった履歴として残すのが競合の見え方と同じ。
                    val autoSnooze = ringSettings.autoSnooze &&
                        instance.snoozeSeq < ringSettings.autoSnoozeMax
                    // 放置で終わった鳴動の記録 (#481)。上の畳みで音は止まっているので、ここで読む
                    val end = takeRingEnd(
                        instance.id,
                        if (autoSnooze) RingRecord.How.AUTO_SNOOZE else RingRecord.How.TIMEOUT,
                    )
                    if (autoSnooze) {
                        val mins = instance.snoozeMinutes.takeIf { it > 0 }
                            ?: ringSettings.defaultSnoozeMinutes
                        // 停止と重なったら停止を優先する (先に停止済みなら子を作らない)
                        val snoozed = runCatching {
                            app.container.repository.onAutoSnoozed(instance.id, mins)
                        }.getOrDefault(false)
                        if (snoozed) {
                            runCatching {
                                app.container.repository.audit(
                                    "SNOOZE", "${instance.id}: 放置${ringTimeoutMs / 1000}秒で自動スヌーズ ${mins}分 (seq ${instance.snoozeSeq})")
                            }
                        }
                    } else {
                        // 停止と重なったら停止を優先する: 先に停止済みなら見逃しにせず通知も出さない
                        val missed = runCatching {
                            app.container.repository.markMissedIfFired(instance.id, "鳴動が${ringTimeoutMs / 1000}秒続き自動停止")
                        }.getOrDefault(false)
                        if (missed) {
                            runCatching {
                                app.container.repository.audit("ERROR", "${instance.id}: 鳴動上限到達で自動停止")
                            }
                            MissedNotifier.post(this@AlarmService, alarmTitle(resources, instance), instance.id)
                        }
                    }
                    recordRingEndDetached(instance.id, end)
                    releaseWaitingRings(instance.id)
                    finishIfIdle()
                }
            }
        }
    }

    /**
     * 鳴動を終わらせた経路が、その鳴動の鳴り始めの値を取り出して RING_END の detail を組む (#481)。
     * 取り出せた1回だけが記録を書く。鳴り始めの値が無い (鳴り始める前に止めた・覚え損ねた) 時は null。
     * 記録のためだけなので、何が起きても例外を外へ出さない
     */
    private fun takeRingEnd(id: String?, how: RingRecord.How): String? = try {
        val started = id?.let { ringStarts.remove(it) }
        if (id == null || started == null) null else RingFacts.endDetail(id, how, started, RingFacts.isLocked(this))
    } catch (e: Exception) {
        null
    }

    /**
     * RING_END をアプリ寿命のスコープで書く。サービスのスコープだと、別の停止が先に finishIfIdle で
     * サービスを畳んだ時に書きかけの記録ごと取り消されて消える (#481)
     */
    private fun recordRingEndDetached(id: String?, detail: String?) {
        if (id == null || detail == null) return
        app.container.appScope.launch { recordRingEnd(id, detail) }
    }

    /** RING_END を書く。書けなくても停止の後始末を続けられるよう例外は外へ出さない */
    private suspend fun recordRingEnd(id: String?, detail: String?) {
        if (id == null || detail == null) return
        try {
            app.container.repository.auditRing(RingRecord.ACTION, id, detail)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w(TAG, "鳴動の終わりの記録に失敗: $id", e)
        }
    }

    /** 鳴動の準備で例外が出た時の後始末。要求を外し、見逃しとして知らせ、待っている鳴動とサービスを片付ける */
    private suspend fun abortRingAfterFailure(instanceId: String, cause: Exception) {
        CrashReporter.record("AlarmService.prepareToRing", cause)
        // 鳴動中か座席確保済みの同じ id への重複 START が失敗した時は、生きている鳴動に属する要求なので
        // 見逃しとして記録も通知もしない (鳴っているアラームを見逃し扱いにしてしまうため)
        val belongsToLiveRing = synchronized(ringLock) {
            requestedIds -= instanceId
            ringingInstanceId.value == instanceId || pendingStartId == instanceId
        }
        if (!belongsToLiveRing && !isDismissed(instanceId)) {
            try {
                if (app.container.repository.markMissed(instanceId, "鳴動の準備に失敗: ${cause.javaClass.simpleName}")) {
                    MissedNotifier.post(this, null, instanceId)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // 見逃しの記録に失敗しても後始末は続ける。原因は記録しておく
                CrashReporter.record("AlarmService.markMissedAfterFailure", e)
            }
        }
        releaseWaitingRings(instanceId)
        restoreOrFinish()
    }

    /**
     * 鳴らしてよい鳴動かを座席確保の前に判定し、よければ PENDING→FIRED にして中身と設定を返す。
     * 鳴らさない場合 (行が無い・終端済み・猶予超過・ロック解除まで留保) は記録だけして null。
     * ここでは鳴動中の別アラームに一切触れない (#84)
     */
    private suspend fun prepareToRing(instanceId: String): Pair<AlarmInstance, SettingsRepository.Settings>? {
        if (destroyed || isDismissed(instanceId)) return null
        val repo = app.container.repository
        val instance = repo.instanceById(instanceId)
        if (instance == null) {
            runCatching { repo.audit("ERROR", "鳴動要求されたがインスタンス不明: $instanceId") }
            return null
        }
        // 停止済み/見逃し済みのインスタンスへの遅延・重複起動は鳴らさない。
        // (receivers 側でも抑止するが、SNOOZE→DISMISS 直後の滞留放送等
        //  こちら側で二度と鳴らないことが絶対条件なので二重化する)
        val state = repo.instanceState(instanceId)
        if (state != AlarmState.PENDING && state != AlarmState.FIRED) {
            runCatching { repo.audit("STALE_FIRE", "$instanceId: state=$state のため鳴動を抑止") }
            return null
        }
        // グレース超過の過去分は鳴らさない。端末OFF中に過ぎたアラームを
        // 起動直後に延々鳴らし続けるより、見逃した事実を知らせる方が正しい。
        val overdueBy = System.currentTimeMillis() - instance.triggerAtMillis
        if (overdueBy > AlarmExpander.FIRE_GRACE.inWholeMilliseconds) {
            if (repo.markMissed(id = instanceId, detail = "鳴動時刻から${overdueBy / 60_000}分経過")) {
                MissedNotifier.post(this, alarmTitle(resources, instance), instanceId)
            }
            return null
        }
        // 「ロック解除までミュート」: 端末がロック中なら鳴らさず留保し、
        // ACTION_USER_PRESENT で再発火する。予約は PENDING のまま残る。
        if (instance.muteUntilUnlock &&
            getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        ) {
            UnlockRingReceiver.defer(this, instance.id)
            runCatching { repo.audit("DEFER", "${instance.id}: ロック解除まで鳴動を遅延") }
            return null
        }
        val ringSettings = app.container.settings.forRing()
        // PENDING→FIRED のみ遷移 (DISMISSED を FIRED に戻さない atomic 制限)。
        // 座席を取る前に FIRED にしておくと、この後に押し出されても行は FIRED のまま残り、
        // 鳴動が片付いた後の鳴らし直しが確実に拾える
        // WHY: 上で状態を確かめてからここまでの間に、確認・停止などで行が終わる事がある (#483)。
        // 行が消えた・状態を読めない (null) 時は終わったと言い切れないので鳴らす
        val fired = repo.onFired(instanceId)
        if (fired != null && fired != AlarmState.PENDING && fired != AlarmState.FIRED) return null
        return instance to ringSettings
    }

    /** FGS 前面化を試みる。OS に拒否された場合と通知を組めない場合は false (例外は Crashlytics へ記録する)。 */
    private fun startForegroundWithNotification(instanceId: String): Boolean {
        return try {
            // チャンネル作成と通知の組み立ても try に入れる。外で投げるとコルーチンごと落ち、
            // 呼び出し側の見逃し化へ進めない
            createChannel()
            val notification = buildNotification(instanceId)
            synchronized(notificationLock) {
                if (Build.VERSION.SDK_INT >= 34) {
                    startForeground(
                        NOTIFICATION_ID, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED,
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
                // 前面化を拒否された時は何も投稿していないので、先代の遅延掃除を止めない
                notificationEpoch++
            }
            true
        } catch (e: Exception) {
            // BOOT_COMPLETED 等では ForegroundServiceStartNotAllowedException。
            // 落とすとクラッシュループになるので、呼び出し側で見逃し化する。
            CrashReporter.record("AlarmService.startForegroundWithNotification", e)
            false
        }
    }

    private fun postRingNotification(instanceId: String) {
        val notification = buildNotification(instanceId)
        synchronized(notificationLock) {
            notificationEpoch++
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
        }
    }

    /**
     * 前面化を解いて鳴動通知を消す。NotificationManagerService は投稿を遅延処理するため、
     * 鳴り始め直後の停止では cancel の後に前面化通知が着弾して残ることがある (エミュレータ E2E で再現)。
     * 残った通知は次の鳴動の投稿を「更新」扱いにして FSI (ロック中の鳴動画面) を出させないので、
     * 少し後にもう一度消す。その間に次の鳴動通知が出ていれば (世代が進んでいれば) 触らない
     */
    private fun removeRingNotification() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        val epoch = synchronized(notificationLock) {
            nm.cancel(NOTIFICATION_ID)
            notificationEpoch
        }
        Handler(Looper.getMainLooper()).postDelayed({
            synchronized(notificationLock) {
                if (notificationEpoch == epoch) nm.cancel(NOTIFICATION_ID)
            }
        }, LATE_POST_SWEEP_MS)
    }

    /**
     * 通知を組む入力。鳴動中・座席確保済みの鳴動の通知は座席を取った時の値 (後発が何を読んでも変わらない)、
     * それ以外 (これから座席を取る要求の仮の通知) はその要求自身が読んだ値
     */
    private fun inputsFor(instanceId: String): RingChannelInputs {
        seat?.let { if (it.first == instanceId) return it.second }
        return requestInputs[instanceId] ?: RingChannelInputs.UNKNOWN
    }

    private fun buildNotification(instanceId: String): Notification {
        val sameRing = alertedInstanceId == instanceId
        alertedInstanceId = instanceId
        val fullScreen = PendingIntent.getActivity(
            this, 0,
            RingingActivity.intent(this, instanceId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        // 「停止」は放送経路で受ける (AlarmReceiver)。getService だとサービスが
        // 死んでいる時に OS 側で起動拒否され、押しても何も起きず残るゾンビ通知になる。
        // 放送は起動制限の適用外なので必ず届き、receiver が service 停止+終端化を行う。
        // FSI が拒否/抑止されている環境 (Android 14+ の「アラームとリマインダー」
        // 特別アクセス未許可、OEM 独自抑制など) ではこのアクション付き
        // ヘッズアップ通知が唯一の停止導線になる。障害調査で判別できるよう記録する
        if (Build.VERSION.SDK_INT >= 34 &&
            !getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
        ) {
            scope.launch {
                app.container.repository.audit(
                    "FSI_DENIED",
                    "フルスクリーンIntent未許可のためヘッズアップ通知へフォールバック",
                )
            }
        }
        // 「停止」ボタンと通知を払った時は同じ停止だが、記録で分けられるよう別の PendingIntent にする (#481)。
        // extra は PendingIntent の同一性に数えられないので、request code を変えて別物にする
        fun dismissIntent(requestCode: Int, source: RingRecord.How) = PendingIntent.getBroadcast(
            this, requestCode,
            Intent(this, AlarmReceiver::class.java).apply {
                action = ACTION_DISMISS
                putExtra(EXTRA_INSTANCE_ID, instanceId)
                putExtra(EXTRA_STOP_SOURCE, source.key)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopButton = dismissIntent(DISMISS_REQUEST_BUTTON, RingRecord.How.NOTIF_BUTTON)
        val swiped = dismissIntent(DISMISS_REQUEST_SWIPE, RingRecord.How.NOTIF_SWIPE)
        // おやすみモードで鳴らさない要求は、すぐ畳むまでの間もバイブ・全画面を出さない (#149)。
        // CATEGORY_ALARM の通知は「アラームは許可」のおやすみモードを素通りするため
        // 設定を読めていない (タイムアウト) 間は、鳴らす側の既定 (バイブあり・DND無視・全画面) で出す。
        // 静かな仮の通知にすると、後で鳴らす時の張り替えが「更新」扱いになり、全画面 (ロック中の鳴動画面) が出ない。
        // 鳴らないより鳴る方が安全なので、OFF の人の設定を読めなかった短い間に通知が DND を素通りする方を取る
        val inputs = inputsFor(instanceId)
        val dndSilent = instanceId in dndSilentIds
        val channel = if (dndSilent) CHANNEL_ID_NOVIB_DND else ringChannelId(inputs.vibrate, inputs.ignoreDnd)
        return NotificationCompat.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle(currentInstance?.let { alarmTitle(resources, it) } ?: getString(R.string.alarm_title_default))
            .setContentText(getString(R.string.ring_notification_body))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            // 前面化→タイトル張替えで同じ鳴動の通知を2回 post するため、2回目で再アラート
            // (heads-up の出し直し・チャンネル振動の重複) させない。別の鳴動へ差し替わる
            // 時はアラートを出し直し、新しい鳴動の heads-up/FSI を出す
            .setOnlyAlertOnce(sameRing)
            // setSilent(true) は入れない: Android 15 で「抑制グループ」扱いされ
            // フルスクリーン Intent が自動起動しない (E2E 実測)。無音化は
            // チャンネル側の setSound(null) に一本化し、音は MediaPlayer が出す。
            // 「フルスクリーンを強制」OFF なら FSI を付けずヘッズアップだけにする (#153)。
            // 既定ON=従来どおり。OFF中も「停止」アクションと contentIntent で止められる。
            // おやすみモードで鳴らさない要求にも付けない (#149)
            .apply { if (inputs.forceFullScreen && !dndSilent) setFullScreenIntent(fullScreen, true) }
            .setContentIntent(fullScreen)
            .setDeleteIntent(swiped)
            // 鳴動画面に辿り着けなくても通知シェードから必ず止められる退路
            .addAction(0, getString(R.string.common_stop), stopButton)
            .build()
    }

    private fun createChannel() = ensureChannels(this)

    private fun startAudio(soundUri: String?, volumePercent: Int, crescendo: Boolean, gen: Int) {
        // カスタム音が失効していても無音にはしない。候補を順に試す。
        val candidates = listOfNotNull(
            soundUri?.let(Uri::parse),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
        ).distinct()
        val plan = RingVolume.plan(volumePercent, crescendo)
        for (uri in candidates) {
            val player = MediaPlayer()
            if (destroyed || ringGen != gen) { player.release(); return }
            val ok = runCatching {
                player.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                player.setDataSource(this@AlarmService, uri)
                player.isLooping = true
                plan.start?.let { player.setVolume(it, it) }
                player.prepare()
                player.start()
            }.isSuccess
            if (ok) {
                // 共有フィールドへの代入は世代検査と同じクリティカル
                // セクションで行う。先に代入して再検査すると、旧世代の
                // 代入が新世代の mediaPlayer 参照を上書きして新しい音を
                // 停止不能にする
                // クレッシェンドのジョブも同じゲート内で採用する (ゲート外だと旧世代の
                // 代入が新世代のジョブ参照を上書きし、停止時にキャンセルされなくなる)
                if (!adoptIfCurrent(gen) {
                    mediaPlayer = player
                    if (plan.start != null && plan.rampTo != null) {
                        crescendoJob = startCrescendo(player, plan.start, plan.rampTo)
                    }
                }) {
                    // 世代が進んだ/破棄済み: 全体停止は新鳴動を殺すので
                    // 呼ばず、自分のプレイヤーだけ局所参照で畳む
                    runCatching { player.stop() }
                    player.release()
                    return
                }
                if (uri != candidates.firstOrNull()) {
                    scope.launch {
                        app.container.repository.audit("ERROR", "希望の音が使えず代替音へ: $uri")
                    }
                }
                return
            }
            player.release()
            scope.launch {
                app.container.repository.audit("ERROR", "音源 prepare 失敗 (次候補へ): $uri")
            }
        }
        scope.launch { app.container.repository.audit("ERROR", "全音源が失敗、無音のまま鳴動継続") }
    }

    /** 30秒かけて音量を目標値まで滑らかに上げる。 */
    private fun startCrescendo(player: MediaPlayer, from: Float, target: Float): kotlinx.coroutines.Job {
        val steps = 20
        return scope.launch {
            repeat(steps) { i ->
                kotlinx.coroutines.delay(crescendoMs / steps)
                // WHY: 再生が一瞬止まっただけで抜けると、小さい音のまま上がらなくなる。やめるのは鳴動が入れ替わった時だけ
                if (mediaPlayer !== player) return@launch
                val v = from + (target - from) * (i + 1) / steps
                runCatching { player.setVolume(v, v) }
            }
        }
    }

    // 共有フィールド vibrator/wakeLock へは触れず、生成したものを局所
    // 参照で返す。共有フィールドへの adopt は呼び出し側が世代ゲートの
    // 内側で行う (旧世代の代入が新世代の参照を上書きしないように)
    private fun startVibration(): Vibrator? {
        return try {
            val v = if (Build.VERSION.SDK_INT >= 31) {
                getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            val pattern = VIBRATION_PATTERN
            if (Build.VERSION.SDK_INT >= 33) {
                v?.vibrate(
                    VibrationEffect.createWaveform(pattern, 0),
                    VibrationAttributes.Builder()
                        .setUsage(VibrationAttributes.USAGE_ALARM)
                        .build(),
                )
            } else {
                @Suppress("DEPRECATION")
                v?.vibrate(pattern, 0)
            }
            v
        } catch (e: Exception) {
            scope.launch { app.container.repository.audit("ERROR", "バイブ開始失敗: ${e.message}") }
            null
        }
    }

    private fun lockedOrScreenOff(): Boolean = runCatching {
        !getSystemService(PowerManager::class.java).isInteractive ||
            getSystemService(KeyguardManager::class.java).isKeyguardLocked
    }.getOrDefault(false)

    private fun openRingingScreen(instanceId: String, gen: Int) {
        // WHY: オーバーレイの表示と同じメインスレッドに後から積み、画面が開いた時にオーバーレイを畳ませる。
        //      止めた後や、ロックを解いて使い始めた後に開かないよう、開く直前にもう一度確かめる
        Handler(Looper.getMainLooper()).post {
            // NOTE: 端末への問い合わせは、止める処理が待つ ringLock の外で済ませる
            if (!lockedOrScreenOff()) return@post
            val result = synchronized(ringLock) {
                if (destroyed || ringGen != gen) return@post
                runCatching { startActivity(RingingActivity.intent(this, instanceId)) }
            }
            scope.launch {
                app.container.repository.audit(
                    if (result.isSuccess) "SCREEN_REQUESTED" else "ERROR",
                    result.exceptionOrNull()?.let { "$instanceId: 鳴動画面を開けない: ${it.javaClass.simpleName}" }
                        ?: "$instanceId: ロック中か消灯中のため鳴動画面を直接開く",
                )
            }
        }
    }

    private fun acquireWakeLock(): PowerManager.WakeLock? {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        // 安全側に10分で自動リリース。鳴動継続の上限でもある
        return pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "calendaralarm:ringing")
            .apply { acquire(10 * 60 * 1000L) }
    }

    /**
     * 鳴動しない判断が出た後の後始末。世代が進んでいなければ従来通り
     * 全体停止してサービスを畳む。世代が進んでいる=新しい鳴動が共有
     * リソースを所有しているので、それを殺さないよう何もせず抜ける
     * (gen 不一致で全体停止や stopSelf を呼ぶと onDestroy→全体停止
     *  経由で新鳴動まで消える)。
     */
    private fun finishIfCurrent(gen: Int) {
        if (!stopIfCurrent(gen)) return
        finishIfIdle()
    }

    /** gen が現行かつ未破棄なら assign を実行して true。共有フィールドへの代入は必ずこれを通す。 */
    private fun adoptIfCurrent(gen: Int, assign: () -> Unit): Boolean =
        synchronized(ringLock) {
            if (!destroyed && ringGen == gen) { assign(); true } else false
        }

    /**
     * 後始末権を世代単位で奪取し、奪取できたら同じロック内で鳴動を畳む。
     * 奪取と畳みを分けると、その間に座席確保した後続鳴動の世代を無効化したり、
     * 後続が採用したプレイヤー参照を止めずに捨てたりする (停止不能な音)
     */
    private fun stopIfCurrent(gen: Int): Boolean =
        synchronized(ringLock) {
            if (!destroyed && ringGen == gen) { stopRingingLocked(); true } else false
        }

    private enum class TeardownClaim { MATCHED, PENDING, REQUESTED, BUSY, IDLE }

    /**
     * DISMISS/SNOOZE が指す対象の後始末権を、対象判定・世代前進・資源の畳みを
     * 同じロック内で不可分に行って奪取する。
     * - MATCHED:   対象が現行の鳴動 → ロック内で畳み済み
     * - PENDING:   対象が座席確保済みの未開始鳴動 → その要求 (と採用済みの資源) をロック内で畳み済み
     * - REQUESTED: 対象が座席確保前の要求 → 墓標だけで抑止し、現行鳴動の世代は進めない
     * - BUSY:      別の鳴動が資源を持つ → 殺さず終端記録のみ
     * - IDLE:      鳴動中・要求中ともに無し → onIdle (滞留UIの後始末) を
     *              同じロック内で実行してから返す。判定〜畳みの間に新鳴動が
     *              生まれてもその adopt はロック待ちなので畳んでよい
     * 対象 id は判定と同時に墓標へも書く (終端化を DB 書込みに先行させる)。
     * id 不明の停止はフェイルセーフで「今鳴っている → 座席確保済み → 最新の要求」の順に
     * 宛先を解決し、その id を墓標に書く (書かないと座席確保前の要求がそのまま鳴り出す)。
     * 戻り値の second は解決後の宛先 id (DB 終端化に使う)
     */
    private fun claimTeardownFor(
        targetId: String?,
        onIdle: () -> Unit = {},
    ): Pair<TeardownClaim, String?> =
        synchronized(ringLock) {
            if (destroyed) { onIdle(); return@synchronized TeardownClaim.IDLE to targetId }
            val cur = ringingInstanceId.value
            val target = targetId ?: cur ?: pendingStartId ?: requestedIds.lastOrNull()
            markDismissed(target)
            val wasRequested = target != null && requestedIds.remove(target)
            val claim = when {
                cur != null && target == cur -> { stopRingingLocked(); TeardownClaim.MATCHED }
                pendingStartId != null && target == pendingStartId -> {
                    stopRingingLocked(); TeardownClaim.PENDING
                }
                wasRequested -> TeardownClaim.REQUESTED
                cur == null && pendingStartId == null && requestedIds.isEmpty() -> {
                    onIdle(); TeardownClaim.IDLE
                }
                else -> TeardownClaim.BUSY
            }
            claim to target
        }

    /**
     * 潰した要求が差し替えた通知を、鳴動中 (または座席確保済み) の鳴動の停止UIへ戻す。
     * どちらも未開始の要求も無ければ滞留通知・オーバーレイを畳んで終了する。
     * 判定と前面解除を同じロック内で行う: 判定後に届いた ACTION_START は requestedIds に
     * 載ってから自分で前面化するので、その通知を消してしまうことがない
     */
    private fun restoreOrFinish() {
        var finishId: Int? = null
        synchronized(ringLock) {
            val live = ringingInstanceId.value ?: pendingStartId
            if (live != null) {
                // 判定と同じロック下で張り替える (判定後に現行鳴動が止まると通知だけ残るため)
                postRingNotification(live)
            } else if (requestedIds.isEmpty()) {
                removeRingNotification()
                RingingOverlay.hide(this)
                finishId = latestStartId
            }
        }
        finishId?.let { stopSelfResult(it) }
    }

    /**
     * 鳴動が片付いた後に、押し出されて待っている鳴動を鳴らし直す (同時刻衝突ポリシー、#84)。
     * 鳴動中・座席確保済み・未開始の要求のどれかがあれば何もしない: その鳴動が片付いた時にまた呼ばれる。
     * サービスが畳まれても予約し直しが消えないよう、アプリ寿命のスコープで行う
     */
    private fun releaseWaitingRings(resolvedId: String?) {
        fun idleNow() = synchronized(ringLock) {
            ringingInstanceId.value == null && pendingStartId == null && requestedIds.isEmpty()
        }
        if (!idleNow()) return
        app.container.appScope.launch {
            // 判定から実行までの間に別の鳴動が始まっていたら、その鳴動の終了時に任せる
            if (!idleNow()) return@launch
            runCatching { app.container.repository.rearmWaitingRings(resolvedId) }
        }
    }

    /** 鳴動中・座席確保済み・未開始の要求がどれも無い時だけサービスを終了する。 */
    private fun finishIfIdle() {
        val finishId = synchronized(ringLock) {
            if (ringingInstanceId.value != null || pendingStartId != null || requestedIds.isNotEmpty()) {
                return
            }
            latestStartId
        }
        stopSelfResult(finishId)
    }

    /** チャンネルと全画面の強制 (#153) を決める設定を読む。おやすみモードで鳴らさない要求なら true を返す (#149) */
    private suspend fun readRingChannelSettings(instanceId: String): Boolean {
        val st = try {
            withTimeoutOrNull(settingsReadTimeoutMs) {
                app.container.settings.forRing()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        val inputs = if (st != null) RingChannelInputs.of(st) else RingChannelInputs.UNKNOWN
        requestInputs[instanceId] = inputs
        return silencedByDnd(inputs.ignoreDnd, readInterruptionFilter(this))
    }

    /**
     * 世代前進から資源の畳みまでを ringLock 内で一続きに行う (呼び出し側がロック保持)。
     * 途中でロックを手放すと、その隙に座席確保・採用した後続鳴動の世代や資源を
     * この停止が無効化・破棄してしまう (BUG: 停止不能な音)。
     * 滞留中の鳴動要求は世代が進んだ時点で全て死ぬのでマーカーも消す。
     * 座席確保前の要求が待っていれば、その鳴動のために前面化と通知は残す
     */
    private fun stopRingingLocked() {
        ringGen++; pendingStartId = null
        teardownRingLocked(keepForeground = !destroyed && requestedIds.isNotEmpty())
    }

    /**
     * 現行の鳴動資源を畳む本体。必ず ringLock 内で、世代前進と同じクリティカル
     * セクションから呼ぶ (stopRingingLocked と beginRinging の座席確定)。
     * 共有フィールドから局所参照へ切り離してから止めるので、参照を捨てる
     * 対象は必ずここで止めた資源そのものになる。
     * keepForeground: 座席確定時は自分の前面化通知を残し、前面サービスのまま鳴動へ進む
     */
    private fun teardownRingLocked(keepForeground: Boolean = false) {
        val timeout = ringTimeoutJob; ringTimeoutJob = null
        val crescendo = crescendoJob; crescendoJob = null
        val player = mediaPlayer; mediaPlayer = null
        val vib = vibrator; vibrator = null
        val lock = wakeLock; wakeLock = null
        timeout?.cancel()
        crescendo?.cancel()
        if (player != null) {
            runCatching { player.stop() }
            runCatching { player.release() }
        }
        runCatching { vib?.cancel() }
        runCatching { lock?.release() }
        if (!keepForeground) {
            // FGS 状態も確実に抜く (通知だけ消すと前面化中サービスとして残り得る)
            removeRingNotification()
        }
        RingingOverlay.hide(this)
        currentInstance = null
        ringingInstanceId.value = null
        seat = null
    }

    override fun onDestroy() {
        synchronized(ringLock) {
            destroyed = true
            stopRingingLocked()
        }
        scope.cancel()
        super.onDestroy()
    }

    /** タスク除去時は再鳴動を仕掛けない。 */
    override fun onTaskRemoved(rootIntent: Intent?) {
        // foreground の started service はタスク除去ではプロセスごと死なない。
        // 以前ここで +15s の再鳴動を予約していたが、ユーザーが「アプリを全部
        // 閉じて止めた」直後に再度鳴り出す「止まらない」ループの原因だった。
        // プロセスを本当に殺された場合の復帰は START_STICKY の null-intent
        // 再起動 + firedWithinGrace 経路に一本化する。
        super.onTaskRemoved(rootIntent)
    }

    companion object {
        private const val TAG = "AlarmService"
        /** 鳴動の絶対上限 (停止UIが皆無でもこれ以上は鳴り続けない)。 */
        private const val RING_TIMEOUT_MS = 10L * 60 * 1000
        /** 前面化前の設定読込の上限。startForeground の期限を設定読込で食い潰さない。テストだけが 0 などへ変える */
        @Volatile internal var settingsReadTimeoutMs = 500L
        const val ACTION_START = "jp.calendaralarm.app.action.START"
        const val ACTION_DISMISS = "jp.calendaralarm.app.action.DISMISS"
        const val ACTION_SNOOZE = "jp.calendaralarm.app.action.SNOOZE"
        const val EXTRA_INSTANCE_ID = "instance_id"
        const val EXTRA_SNOOZE_MINUTES = "snooze_minutes"
        /** 停止・スヌーズの経路 (RingRecord.How.key)。鳴動の終わりの記録に書く (#481)。無ければ other */
        const val EXTRA_STOP_SOURCE = "stop_source"
        // 鳴動通知の「停止」と、払った時の削除の Intent の request code (#481)。
        // 「停止」は以前から 0 なので、更新の前に出ていた通知のボタンもそのまま効く
        private const val DISMISS_REQUEST_BUTTON = 0
        private const val DISMISS_REQUEST_SWIPE = 1
        // トラブルシューティング画面がチャンネルの重要度・ロック画面表示を検査するので公開
        const val CHANNEL_ID = "alarm_vib"
        const val CHANNEL_ID_NOVIB = "alarm_novib"
        /** おやすみモードを尊重する側のチャンネル (#149)。bypassDnd は作成後に変えられないので別IDにする */
        const val CHANNEL_ID_VIB_DND = "alarm_vib_dnd"
        const val CHANNEL_ID_NOVIB_DND = "alarm_novib_dnd"
        private const val LEGACY_CHANNEL_ID = "alarm_v1"

        /**
         * おやすみモード中は鳴らさない状態か (#149、盤 p149「おやすみモード中は鳴らさず、通知だけ残す」)。
         * 利用者が「おやすみモード中も鳴らす」を自分で OFF にしている時だけ、おやすみモードが有効
         * (すべて許可以外のフィルタ) の間は鳴らさない。ON は通知ポリシーの許可が無くてもここでは止めず、
         * OS のおやすみモード設定に任せる (許可が無いだけで黙って鳴らさなくなるのを避ける。持ち主の決定 2026-11-15)。
         * 読めない時は鳴らす側に倒す。判定は [dndActive]
         */
        fun silencedByDnd(ignoreDnd: Boolean, interruptionFilter: Int?): Boolean =
            !ignoreDnd && dndActive(interruptionFilter)

        /**
         * 鳴動通知を出すチャンネル。停止手段が見えるかの判定 (StopUiPermissions.notificationsUsable) と
         * 検査画面も必ずこれで同じチャンネルを見る (#153)。チャンネルの選び方を変える時はここだけを変える。
         * ignoreDnd=ON は既存チャンネル (bypassDnd=true)、OFF はおやすみモード尊重側 (#149)
         */
        fun ringChannelId(vibrate: Boolean, ignoreDnd: Boolean): String = when {
            ignoreDnd && vibrate -> CHANNEL_ID
            ignoreDnd -> CHANNEL_ID_NOVIB
            vibrate -> CHANNEL_ID_VIB_DND
            else -> CHANNEL_ID_NOVIB_DND
        }
        private val VIBRATION_PATTERN = longArrayOf(0, 800, 400, 800, 400)
        /** クレッシェンドの立ち上がり時間。 */
        private const val CRESCENDO_MS = 30_000L
        /** 試験用: 30 秒待たずに上がり切る所まで見る */
        @Volatile internal var crescendoMs = CRESCENDO_MS
        // AlarmReceiver が DISMISS 受信時に通知を直接畳むため公開
        const val NOTIFICATION_ID = 1
        /** 停止後に遅れて着弾した鳴動通知を掃除するまでの待ち。NMS の投稿遅延 (~200ms) より十分長く。 */
        private const val LATE_POST_SWEEP_MS = 1_500L

        // 鳴動通知の投稿世代。サービス個体をまたいで共有し、停止後の遅延掃除が
        // 次の鳴動 (新しいサービス個体) の通知を消さないようにする
        private val notificationLock = Any()
        private var notificationEpoch = 0

        /**
         * 鳴動中インスタンス id。通知権限が無い等で鳴動画面が上がらない時の
         * 救出経路として、メイン画面がこれを監視して鳴動画面へ誘導する。
         */
        val ringingInstanceId = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

        // DISMISS の終端化を DB 書込みより先に記録する墓標。DISMISS の
        // DB 書込みは非同期なので、これがないと「通知表示→停止→DB終端化前に
        // 鳴動処理が状態を読む」窓で終端済みの鳴動が起きる。
        // beginRinging 冒頭で必ず引く。サイズは最新32件に制限
        private val dismissTombstone = LinkedHashSet<String>()
        private val tombstoneLock = Any()

        /**
         * 鳴動通知チャンネルを作る (冪等)。チャンネルの振動属性は作成後に変更できないため、
         * 鳴動中バイブの ON/OFF でチャンネルを分ける。旧 1 チャンネル (alarm_v1) は消す。
         * 鳴動前でもトラブルシューティング画面から検査・設定できるよう公開する
         */
        fun ensureChannels(context: Context) {
            val mgr = context.getSystemService(NotificationManager::class.java) ?: return
            mgr.deleteNotificationChannel(LEGACY_CHANNEL_ID)
            fun channel(id: String, label: String, vibrate: Boolean, bypassDnd: Boolean) =
                NotificationChannel(id, label, NotificationManager.IMPORTANCE_HIGH).apply {
                    description = context.getString(R.string.ring_channel_desc)
                    // 音は MediaPlayer が出すのでチャンネルは無音
                    setSound(null, null)
                    enableVibration(vibrate)
                    if (vibrate) vibrationPattern = VIBRATION_PATTERN
                    setBypassDnd(bypassDnd)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
            mgr.createNotificationChannels(
                listOf(
                    channel(CHANNEL_ID, context.getString(R.string.ring_channel_name), vibrate = true, bypassDnd = true),
                    channel(CHANNEL_ID_NOVIB, context.getString(R.string.ring_channel_name_no_vibration), vibrate = false, bypassDnd = true),
                    channel(CHANNEL_ID_VIB_DND, context.getString(R.string.alarm_channel_vib_dnd), vibrate = true, bypassDnd = false),
                    channel(CHANNEL_ID_NOVIB_DND, context.getString(R.string.alarm_channel_novib_dnd), vibrate = false, bypassDnd = false),
                ),
            )
        }

        fun markDismissed(id: String?) {
            if (id == null) return
            synchronized(tombstoneLock) {
                if (dismissTombstone.add(id) && dismissTombstone.size > 32) {
                    dismissTombstone.remove(dismissTombstone.first())
                }
            }
        }

        fun isDismissed(id: String): Boolean =
            synchronized(tombstoneLock) { dismissTombstone.contains(id) }

        fun clearDismissed(id: String) {
            synchronized(tombstoneLock) { dismissTombstone.remove(id) }
        }
    }
}

/**
 * 鳴動通知のチャンネル・全画面の入力 (#149, #153)。要求ごとに持ち、鳴動の座席を取った時の値を鳴動中の通知に使う
 */
internal data class RingChannelInputs(
    val vibrate: Boolean,
    val ignoreDnd: Boolean,
    val forceFullScreen: Boolean,
) {
    companion object {
        /**
         * 設定を読めなかった時。鳴らす経路の既定 (バイブあり・DND無視・全画面) で出す。
         * 静かな仮の通知にすると、後で鳴らす時の張り替えが「更新」扱いになり全画面が出ないため
         */
        val UNKNOWN = RingChannelInputs(vibrate = true, ignoreDnd = true, forceFullScreen = true)

        fun of(s: SettingsRepository.Settings) = RingChannelInputs(
            vibrate = s.vibrateWhileRinging,
            ignoreDnd = s.ignoreDnd,
            forceFullScreen = s.forceFullScreen,
        )
    }
}

