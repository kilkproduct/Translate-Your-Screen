package com.translatescreen.pipeline

/** Bound full-frame OCR retries when no visible or deferred translation exists. */
internal class EmptyRescan(private val intervalMs: Long = 2500L) {
    private var nextAt = 0L
    fun shouldRescan(now: Long, changed: Boolean, pending: Boolean, visible: Boolean): Boolean {
        val retry = !changed && !pending && !visible && now >= nextAt
        if (changed || retry) nextAt = now + intervalMs
        return retry
    }
    fun reset() { nextAt = 0L }
}
