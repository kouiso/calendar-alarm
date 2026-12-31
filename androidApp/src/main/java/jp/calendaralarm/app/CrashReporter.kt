package jp.calendaralarm.app

import android.util.Log
import com.google.firebase.crashlytics.FirebaseCrashlytics
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.retryWhen

/**
 * アプリを落とさずに拾った例外を Crashlytics へ送る。
 * 鳴動の経路は例外の後も続けるが、黙って飲むと次の障害の原因が残らない。拾った所では必ずこれを通す。
 * 拾わずに落ちた例外は、Crashlytics が既定の uncaught handler で別に集める
 */
object CrashReporter {
    private const val TAG = "CrashReporter"

    /** [where] は Crashlytics のログに残す発生箇所。日本語は使わない (画面の文言の検査の対象外にするため) */
    fun record(where: String, e: Throwable) {
        Log.e(TAG, "例外を拾った: $where", e)
        try {
            val crashlytics = FirebaseCrashlytics.getInstance()
            crashlytics.log("caught at $where")
            crashlytics.recordException(e)
        } catch (notReady: IllegalStateException) {
            // google-services.json 無しのビルド (PR の CI・手元) では Firebase が初期化されず、getInstance が投げる。
            // 記録できないことで呼び出し元を落とさない。原因は上の Log.e に残っている
            Log.w(TAG, "Crashlytics が使えないため送れない: $where", notReady)
        }
    }

    /** スコープの中で拾われずに残った例外を記録する。CoroutineScope の context に足して使う */
    fun coroutineHandler(where: String): CoroutineExceptionHandler =
        CoroutineExceptionHandler { _, e -> record(where, e) }

    /**
     * 購読が例外で止まった時に、記録してから間隔を空けて購読し直す。
     * handler だけでは購読が終わったままになり、以後の値が届かない。キャンセルは retryWhen が通すので再試行しない
     */
    fun <T> Flow<T>.retryAfterRecording(where: String, baseDelayMs: Long = 1_000L, maxDelayMs: Long = 30_000L): Flow<T> =
        retryWhen { cause, attempt ->
            record(where, cause)
            delay(minOf(maxDelayMs, baseDelayMs shl attempt.toInt().coerceAtMost(10)))
            true
        }
}
