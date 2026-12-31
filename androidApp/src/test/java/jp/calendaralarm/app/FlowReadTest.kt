package jp.calendaralarm.app

import jp.calendaralarm.app.data.firstOrNullOnFailure
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FlowReadTest {
    @Test
    fun `読めた値をそのまま返す`() = runTest { assertEquals(3, flowOf(3).firstOrNullOnFailure()) }

    @Test
    fun `読めなかった時は null`() = runTest {
        assertNull(flow<Int> { throw IllegalStateException("壊れた保存") }.firstOrNullOnFailure())
    }

    @Test
    fun `読んでいる途中で取り消されたら、続きを動かさない`() = runTest {
        var wentOn = false
        val reading = launch {
            flow<Int> { awaitCancellation() }.firstOrNullOnFailure()
            wentOn = true
        }
        runCurrent()
        reading.cancel()
        reading.join()
        assertFalse(wentOn)
    }
}
