package com.calendaralarm

import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 画面の試験の片付けが、走っている読み取りの途中で DB を閉じない */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreenTestDbTest {
    @Test
    fun `読み取りが走っている間は、終わるまで待ってから閉じる`() {
        val testDb = ScreenTestDb(ApplicationProvider.getApplicationContext())
        val reading = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val counted = CompletableFuture<Int>()
        testDb.db.queryExecutor.execute {
            // WHY: 行は最初に数えた時に読む。閉じた後に数えると、画面の試験が落ちた時と同じ所で落ちる
            testDb.db.openHelper.writableDatabase.query("SELECT 1").use { rows ->
                reading.countDown()
                resume.await()
                runCatching { rows.count }.fold(counted::complete, counted::completeExceptionally)
            }
        }
        assertTrue(reading.await(10, TimeUnit.SECONDS))
        val closing = thread { testDb.close() }
        closing.join(500)
        resume.countDown()
        assertEquals(1, counted.get(10, TimeUnit.SECONDS))
        closing.join(10_000)
        assertFalse("閉じ終わっていない", closing.isAlive)
    }
}
