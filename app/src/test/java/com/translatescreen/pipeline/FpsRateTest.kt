package com.translatescreen.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FpsRateTest {
    @Test
    fun unavailableBeforeAnyEvent() {
        val rate = FpsRate(windowMs = 1_000)
        assertNull("no events must read as unavailable, not zero", rate.rate(10_000))
    }

    @Test
    fun steadyEventsReportRealRate() {
        val rate = FpsRate(windowMs = 1_000)
        // Ten events spread across one second => 10/s.
        for (i in 0 until 10) rate.tick(1_000L + i * 100L)
        assertEquals(10.0, rate.rate(2_000L)!!, 0.001)
    }

    @Test
    fun staleEventsReadAsMeasuredZeroNotUnavailable() {
        val rate = FpsRate(windowMs = 1_000)
        rate.tick(1_000)
        rate.tick(1_100)
        val now = 5_000L
        val value = rate.rate(now)
        assertEquals("events outside the window are a real 0.0", 0.0, value!!, 0.001)
    }

    @Test
    fun windowTrailingEdgeDropsOldest() {
        val rate = FpsRate(windowMs = 1_000)
        rate.tick(1_000) // outside the window at t=2_500
        rate.tick(2_000)
        rate.tick(2_200)
        rate.tick(2_400)
        assertEquals(3.0, rate.rate(2_500L)!!, 0.001)
    }

    @Test
    fun capacityOverflowKeepsNewestEvents() {
        val rate = FpsRate(windowMs = 10_000, capacity = 4)
        for (i in 0 until 10) rate.tick(1_000L + i)
        // Only the last 4 stamps survive; all are inside the window.
        assertEquals(0.4, rate.rate(1_010L)!!, 0.001)
    }

    @Test
    fun resetReturnsToUnavailable() {
        val rate = FpsRate(windowMs = 1_000)
        rate.tick(1_000)
        assertEquals(1.0, rate.rate(1_500L)!!, 0.001)
        rate.reset()
        assertNull(rate.rate(1_600L))
    }

    @Test
    fun partialWindowCountsPerSecond() {
        val rate = FpsRate(windowMs = 500)
        // 5 events in the last 500 ms => 5 * 1000 / 500 = 10/s.
        for (i in 0 until 5) rate.tick(2_000L + i * 100L)
        assertEquals(10.0, rate.rate(2_500L)!!, 0.001)
    }
}
