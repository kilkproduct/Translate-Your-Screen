package com.translatescreen.capture

/** Cancel obsolete work only after a substantially different scene settles. */
internal class FrameChangeGuard(private val stableMs: Long = 1200) {
    private var baseline: IntArray? = null
    private var candidate: IntArray? = null
    private var candidateSince: Long? = null

    fun reset(sample: IntArray?) { baseline = sample; candidate = null; candidateSince = null }

    fun hasChanged(sample: IntArray?, nowMs: Long): Boolean {
        val old = baseline ?: return false
        if (sample == null || sample.size != old.size || old.isEmpty()) return false
        if (changedPercent(old, sample) < 45) { candidate = null; candidateSince = null; return false }
        val previous = candidate
        if (previous == null || changedPercent(previous, sample) >= 20) {
            candidate = sample.copyOf(); candidateSince = nowMs
            return false
        }
        return nowMs - (candidateSince ?: nowMs) >= stableMs
    }

    private fun changedPercent(a: IntArray, b: IntArray): Int {
        var changed = 0
        for (i in a.indices) {
            val x = a[i]; val y = b[i]
            val delta = kotlin.math.abs((x and 255) - (y and 255)) +
                kotlin.math.abs(((x shr 8) and 255) - ((y shr 8) and 255)) +
                kotlin.math.abs(((x shr 16) and 255) - ((y shr 16) and 255))
            if (delta > 105) changed++
        }
        return changed * 100 / a.size
    }
}
