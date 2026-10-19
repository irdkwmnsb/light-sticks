package com.lightsticks.remote

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ThrottlerTest {
    @Test
    fun firstChangeGoesAtOnce() = runTest {
        val sent = ArrayList<Int>()
        val t = Throttler(this, SEND_THROTTLE_MS)
        t.submit { sent += 1 }
        assertEquals(listOf(1), sent)
        advanceUntilIdle()
        assertEquals(listOf(1), sent)
    }

    @Test
    fun aDragGoesOutOncePerPeriodAndEndsWithTheLastChange() = runTest {
        val sent = ArrayList<Int>()
        val t = Throttler(this, SEND_THROTTLE_MS)
        // A change every 30 ms for 300 ms.
        for (v in 1..10) {
            t.submit { sent += v }
            advanceTimeBy(30)
            runCurrent()
        }
        advanceUntilIdle()
        assertEquals(listOf(1, 4, 7, 10), sent)
    }

    @Test
    fun cancelDropsTheWaitingChange() = runTest {
        val sent = ArrayList<Int>()
        val t = Throttler(this, SEND_THROTTLE_MS)
        t.submit { sent += 1 }
        t.submit { sent += 2 }
        t.cancel()
        advanceUntilIdle()
        assertEquals(listOf(1), sent)
    }
}
