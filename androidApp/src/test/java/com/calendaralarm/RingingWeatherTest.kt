package com.calendaralarm

import com.calendaralarm.engine.loadRingingWeather
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 鳴り始めに通信が通らなくても、鳴っている間に天気を取り直す。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RingingWeatherTest {
    private val delays = listOf(1L, 1L, 1L)

    @Test
    fun loadsAgainAfterFailureAndEmptyAnswer() {
        var calls = 0
        val got = runBlocking {
            loadRingingWeather(delays) {
                calls++
                when (calls) {
                    1 -> throw IOException("offline")
                    2 -> null
                    else -> "clear"
                }
            }
        }
        assertEquals("clear", got)
        assertEquals(3, calls)
    }

    @Test
    fun stopsAskingOnceLoaded() {
        var calls = 0
        runBlocking { loadRingingWeather(delays) { calls++; "clear" } }
        assertEquals(1, calls)
    }

    @Test
    fun givesUpAfterTheLastDelay() {
        var calls = 0
        val got = runBlocking { loadRingingWeather<String>(delays) { calls++; throw IOException("offline") } }
        assertNull(got)
        assertEquals(delays.size + 1, calls)
    }

    @Test
    fun loadsAgainWhenTheAnswerNeverComes() {
        var calls = 0
        val got = runBlocking {
            loadRingingWeather(delays, loadTimeoutMs = 50) {
                calls++
                if (calls == 1) awaitCancellation() else "clear"
            }
        }
        assertEquals("clear", got)
        assertEquals(2, calls)
    }

    @Test
    fun closingTheScreenIsNotRetried() {
        var calls = 0
        assertThrows(CancellationException::class.java) {
            runBlocking { loadRingingWeather<String>(delays) { calls++; throw CancellationException("closed") } }
        }
        assertEquals(1, calls)
    }
}
