package com.translatescreen.pipeline

/** Bounded histogram, approximate percentiles as bucket upper bounds. */
internal class TimingSummary {
    private val bounds = longArrayOf(10, 25, 50, 100, 250, 500, 1000, 2500, 5000, 10000, 30000, 60000, Long.MAX_VALUE)
    private val counts = LongArray(bounds.size)
    private var count = 0L
    private var max = 0L
    fun add(valueMs: Long) {
        val value = valueMs.coerceAtLeast(0)
        val index = bounds.indexOfFirst { value <= it }
        counts[index]++; count++; max = maxOf(max, value)
    }
    fun snapshot(): TimingSummarySnapshot = TimingSummarySnapshot(count, percentile(50), percentile(95), if (count == 0L) null else max)
    private fun percentile(percent: Int): Long? {
        if (count == 0L) return null
        val target = (count * percent + 99) / 100
        var total = 0L
        for (i in counts.indices) {
            total += counts[i]
            if (total >= target) return if (bounds[i] == Long.MAX_VALUE) max else bounds[i]
        }
        return max
    }
}
internal data class TimingSummarySnapshot(val count: Long, val p50UpperMs: Long?, val p95UpperMs: Long?, val maxMs: Long?)
