package com.calendaralarm.engine

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

private const val TAG = "RingingWeather"

/** 鳴り始めからの取り直しの間。全部で約1分 */
private val RETRY_DELAYS_MS = listOf(2_000L, 4_000L, 8_000L, 15_000L, 30_000L)

/**
 * 鳴動画面の天気を、取れるまで間をあけて取り直す。全部だめなら null。
 *
 * WHY: アラームで起きた直後は通信がまだ通らない事がある。1回であきらめると、
 * 画面を消して寝ている間に鳴った時、止めるまで天気が出ない
 */
internal suspend fun <T : Any> loadRingingWeather(
    retryDelaysMs: List<Long> = RETRY_DELAYS_MS,
    load: suspend () -> T?,
): T? {
    for (wait in listOf(0L) + retryDelaysMs) {
        delay(wait)
        val reason = try {
            load()?.let { return it }
            "empty"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 圏外だと通信の例外が飛ぶ。受け止めないと、鳴っている最中に画面ごと落ちる
            e.javaClass.simpleName
        }
        Log.w(TAG, "天気を取れない: $reason")
    }
    return null
}
