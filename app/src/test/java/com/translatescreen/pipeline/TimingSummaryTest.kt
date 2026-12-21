package com.translatescreen.pipeline

import org.junit.Assert.*
import org.junit.Test

class TimingSummaryTest {
    @Test fun boundedBucketsReportUpperBoundsAndMaximum() {
        val summary = TimingSummary()
        assertNull(summary.snapshot().p50UpperMs)
        listOf(1L, 20L, 300L, 1000L, 3200L).forEach(summary::add)
        val result = summary.snapshot()
        assertEquals(5L, result.count)
        assertEquals(500L, result.p50UpperMs!!)
        assertEquals(5000L, result.p95UpperMs!!)
        assertEquals(3200L, result.maxMs!!)
    }
    @Test fun reportsRealMaximumForOverflowBucket() {
        val summary = TimingSummary()
        summary.add(100000)
        assertEquals(100000L, summary.snapshot().p95UpperMs!!)
    }
}
