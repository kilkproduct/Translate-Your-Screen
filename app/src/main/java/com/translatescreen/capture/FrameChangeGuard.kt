package com.translatescreen.capture

/** Detects large scene changes, not small cursor or animation changes. */
internal class FrameChangeGuard(private val requiredConsecutive: Int = 2) {
    private var baseline: IntArray? = null
    private var differing = 0

    fun reset(sample: IntArray?) { baseline = sample; differing = 0 }

    fun hasChanged(sample: IntArray?): Boolean {
        val old = baseline ?: return false
        if (sample == null || sample.size != old.size || old.isEmpty()) return false
        var changed = 0
        for (i in old.indices) {
            val a = old[i]; val b = sample[i]
            val delta = kotlin.math.abs((a and 255) - (b and 255)) +
                kotlin.math.abs(((a shr 8) and 255) - ((b shr 8) and 255)) +
                kotlin.math.abs(((a shr 16) and 255) - ((b shr 16) and 255))
            if (delta > 105) changed++
        }
        if (changed * 100 >= old.size * 45) differing++ else differing = 0
        return differing >= requiredConsecutive
    }
}
