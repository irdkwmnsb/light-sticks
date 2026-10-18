package com.lightsticks.remote

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DebouncerTest {
    @Test
    fun sendsOnlyTheLastChangeAfterAQuietPeriod() = runTest {
        val sent = ArrayList<Int>()
        val d = Debouncer(this, SEND_DEBOUNCE_MS)
        for (v in 1..5) {
            d.submit { sent += v }
            advanceTimeBy(100)
        }
        // The last change was 100 ms ago.
        advanceTimeBy(SEND_DEBOUNCE_MS - 101)
        runCurrent()
        assertEquals(emptyList<Int>(), sent)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf(5), sent)
    }

    @Test
    fun separateChangesAreSentSeparately() = runTest {
        val sent = ArrayList<Int>()
        val d = Debouncer(this, SEND_DEBOUNCE_MS)
        d.submit { sent += 1 }
        advanceTimeBy(SEND_DEBOUNCE_MS + 1)
        d.submit { sent += 2 }
        advanceTimeBy(SEND_DEBOUNCE_MS + 1)
        assertEquals(listOf(1, 2), sent)
    }
}
