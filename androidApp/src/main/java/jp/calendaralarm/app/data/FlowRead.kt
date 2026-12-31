package jp.calendaralarm.app.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

/**
 * 最初の値を読む。読めなかった時は null。
 * WHY: runCatching は取り消しも失敗として飲み込む。null のまま進むと、画面を閉じた後に既定の値で動いてしまう
 */
internal suspend fun <T : Any> Flow<T>.firstOrNullOnFailure(): T? {
    val read = runCatching { first() }
    currentCoroutineContext().ensureActive()
    return read.getOrNull()
}
