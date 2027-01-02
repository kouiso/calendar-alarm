package jp.calendaralarm.app

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import androidx.glance.appwidget.updateAll
import androidx.room.Room
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import jp.calendaralarm.app.data.AlarmRepository
import jp.calendaralarm.app.data.DeviceStorage
import jp.calendaralarm.app.data.SettingsRepository
import jp.calendaralarm.app.data.calendar.CalendarContractReader
import jp.calendaralarm.app.data.db.AppDatabase
import jp.calendaralarm.app.data.sync.SyncWorker
import jp.calendaralarm.app.engine.AlarmScheduler
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** 手動DIコンテナ。規模から見て DI フレームワークを入れる必要がない。 */
class AppContainer(val app: Application) {

    // Service/Activity の破棄に連動してキャンセルされるスコープでは
    // 「鳴動の終端化・タップ監査の書き込み」が途中で消えるため、
    // アプリ寿命で生きるスコープとして公開する
    val appScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CrashReporter.coroutineHandler("AppContainer.appScope"),
    )

    /**
     * 復元直後の削除 (#269) が済むまで resync を待たせる門。[repository] を作る時に渡す。
     * Application.onCreate の途中で置くと、それより前に始まった resync (前のプロセスから残った SyncWorker など) が素通りする。
     * 開けるのは [startRestoreReset] だけ
     */
    internal val restoreGate = CompletableDeferred<Unit>()

    val db: AppDatabase by lazy {
        Room.databaseBuilder(DeviceStorage.databaseContext(app), AppDatabase::class.java, DeviceStorage.DB_NAME)
            .addMigrations(
                object : androidx.room.migration.Migration(1, 2) {
                    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        // v2: 終日イベントの鳴動時刻 + 複数リマインダーの列を追加
                        db.execSQL("ALTER TABLE calendar_prefs ADD COLUMN allDayMinutes INTEGER NOT NULL DEFAULT 540")
                        db.execSQL("ALTER TABLE calendar_prefs ADD COLUMN extraOffsetsCsv TEXT NOT NULL DEFAULT ''")
                        db.execSQL("ALTER TABLE event_overrides ADD COLUMN extraOffsetsCsv TEXT")
                    }
                },
                *AppDatabase.MIGRATIONS,
                // 移行は DB を開く裏スレッドで1回だけ走る。その時点のアプリ既定の分数で旧行を見分ける
                jp.calendaralarm.app.data.db.Migration5To6 {
                    kotlinx.coroutines.runBlocking {
                        settings.flow.first().defaultMinutesBefore
                    }
                },
            )
            .build()
    }

    val settings: SettingsRepository by lazy { SettingsRepository(app) }

    val scheduler: AlarmScheduler by lazy { AlarmScheduler(app) }

    val calendarReader: CalendarContractReader by lazy { CalendarContractReader(app) }


    val repository: AlarmRepository by lazy {
        AlarmRepository(
            db = db,
            scheduler = scheduler,
            calendarReader = calendarReader,
            settings = settings,
            hasCalendarPermission = {
                ContextCompat.checkSelfPermission(
                    app, android.Manifest.permission.READ_CALENDAR,
                ) == PackageManager.PERMISSION_GRANTED
            },
            appScope = appScope,
            onScheduleChanged = {
                runCatching {
                    jp.calendaralarm.app.widget.NextAlarmWidget().updateAll(app)
                }
            },
            onMissed = { n ->
                runCatching {
                    jp.calendaralarm.app.engine.MissedNotifier.postMissed(app, n)
                }
            },
            restoreGate = restoreGate,
            // 止めた後の確認の通知と画面 (#483)
            onStopConfirmArmed = { notice ->
                runCatching { jp.calendaralarm.app.engine.StopConfirmNotifier.post(app, notice) }
                    .onFailure { CrashReporter.record("StopConfirmNotifier.post", it) }
            },
            onStopConfirmCleared = { rootId ->
                runCatching { jp.calendaralarm.app.engine.StopConfirmNotifier.cancel(app, rootId) }
            },
            // 鳴動中に予定が消された時 (#567)。通知の「停止」と同じ放送に id を付けて送る。
            // 別の鳴動に替わっていたら、サービスが id の違いを見て記録だけにする
            onRingingEventDeleted = { id ->
                runCatching {
                    app.sendBroadcast(
                        Intent(app, jp.calendaralarm.app.engine.AlarmReceiver::class.java).apply {
                            action = jp.calendaralarm.app.engine.AlarmService.ACTION_DISMISS
                            putExtra(jp.calendaralarm.app.engine.AlarmService.EXTRA_INSTANCE_ID, id)
                        },
                    )
                }.onFailure { CrashReporter.record("CalendarAlarmApp.stopDeletedEventRing", it) }
            },
        )
    }

    /** 復元の印があれば行を捨てて再同期し、[restoreGate] を開ける (#269)。ロック解除の後の起動の処理から1回だけ呼ぶ */
    fun startRestoreReset(): Job = RestoreReset.launchAtStart(appScope, app, db, restoreGate) {
        repository.resync("restored from backup")
    }
}

class CalendarAlarmApp : Application() {

    val container by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        container
        if (DeviceStorage.isUserUnlocked(this)) startUnlockedWork() else awaitUserUnlock()
    }

    private val unlockedWorkStarted = AtomicBoolean(false)

    /**
     * DB と設定に触る起動の処理。最初のロック解除の前は何もしない。何度呼んでも 1 回だけ走る。
     * WHY: 解除の途中にもプロセスは起きる。その時に DB を開くと、移行前の端末では例外で起動ごと落ちる (#266)
     */
    internal fun startUnlockedWork() {
        if (!DeviceStorage.isUserUnlocked(this)) return
        // WHY: 作るのに失敗した時、印を先に付けていると誰もやり直せず、復元の門が閉じたまま残る
        val repository = container.repository
        if (!unlockedWorkStarted.compareAndSet(false, true)) return
        // 予約に効く設定の変更を、アプリが生きている間ずっと再同期へつなぐ (#231)。
        // 画面のスコープで呼ぶと、保存の直後に画面を閉じた時に再同期が消える
        repository.watchScheduleSettings(container.appScope)
        // バックアップから復元された直後なら、端末と時刻に結びつく行を捨てて再同期する (#269)。
        // 削除が済むまで resync を待たせる門は、リポジトリを作る時に置いてある
        container.startRestoreReset()
        scheduleHealthCheck()
        ensureCalendarObserver()
        // 冪等なので毎回走らせてよい。書込み失敗で起動ごと落とさない
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching { container.settings.dropLegacyAiKey() }
        }
        // 止めた後の確認を切った直後にプロセスが終わり、鳴り直しの取り消しが済んでいなかった時の後始末 (#483)。
        // 確認を待つ鳴動が無ければ何もしない
        container.appScope.launch {
            runCatching {
                if (!container.settings.flow.first().confirmAfterStop) repository.cancelStopConfirms()
            }
        }
        container.settings.watchRingSnapshot(container.appScope)
        // WHY: DB の版の移行は設定を読むので、ロック中に初めて開くと終わらない。解除の間に済ませる
        container.appScope.launch(Dispatchers.IO) {
            runCatching { container.db.openHelper.writableDatabase }
                .onFailure { CrashReporter.record("CalendarAlarmApp.openDatabase", it) }
        }
    }

    private fun awaitUserUnlock() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                startUnlockedWork()
                if (unlockedWorkStarted.get()) unregisterReceiver(this)
            }
        }
        ContextCompat.registerReceiver(
            this, receiver, IntentFilter(Intent.ACTION_USER_UNLOCKED), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        // WHY: 登録の直前に解除されていたら知らせは届かない
        startUnlockedWork()
        if (unlockedWorkStarted.get()) unregisterReceiver(receiver)
    }

    private var calendarObserverRegistered = false

    /**
     * カレンダー内容の変更検知。イベントの追加/移動/削除を拾って
     * 即時 WorkManager 経由で予約を再整合させる (12h 周期待ちを防ぐ)。
     * enqueueUniqueWork(REPLACE) により連続変更はデバウンスされる。
     *
     * READ_CALENDAR 未付与で登録すると SecurityException で
     * Application.onCreate ごと落ちる (権限なし初回起動で実害が出た)。
     * そのため権限がある時だけ登録し、オンボーディングや設定アプリで
     * 後から権限が付いたケースは MainActivity.onResume からの呼び出しで拾う。
     *
     * WHY: SyncWorker の裏スレッドと画面から同時に呼ばれうる。排他にしないと二重に登録する (#266)
     */
    @Synchronized
    fun ensureCalendarObserver() {
        if (calendarObserverRegistered) return
        if (ContextCompat.checkSelfPermission(
                this, android.Manifest.permission.READ_CALENDAR,
            ) != PackageManager.PERMISSION_GRANTED
        ) return
        calendarObserverRegistered = runCatching {
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    runCatching { SyncWorker.enqueueNow(this@CalendarAlarmApp, "calendar change") }
                }
            }
            contentResolver.registerContentObserver(
                CalendarContract.Events.CONTENT_URI, true, observer,
            )
            // リマインダー単独の変更が Events URI に通知されない端末でも
            // 「○分前」の変更を拾って再予約する。
            contentResolver.registerContentObserver(
                CalendarContract.Reminders.CONTENT_URI, true, observer,
            )
            true
        }.getOrDefault(false)
    }

    /** 12時間ごとの健全性チェック。DB の PENDING 予約を AlarmManager に再主張する。 */
    private fun scheduleHealthCheck() {
        // WorkManager が初期化されていない環境 (テスト等) でもアプリを落とさない
        runCatching {
            val request = PeriodicWorkRequestBuilder<SyncWorker>(12, TimeUnit.HOURS).build()
            WorkManager.getInstance(this).enqueueUniquePeriodicWork(
                SyncWorker.PERIODIC_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }
}
