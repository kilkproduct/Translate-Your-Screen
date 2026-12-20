package com.translatescreen.pipeline

/**
 * Sliding-window event rate used for the real FPS counters.
 *
 * Records the monotonic arrival time of each event and reports how many
 * occurred inside the trailing [windowMs]. Pure Kotlin with an injected
 * clock so the math is unit-testable on the JVM.
 *
 * Rate semantics:
 * - `null` before any event has been recorded: measurement unavailable
 *   (distinct from a measured zero).
 * - `0.0` once events exist but none fall inside the window: a real zero.
 * - Values are events per second within the window.
 */
class FpsRate(
    private val windowMs: Long = 1_000L,
    private val capacity: Int = 256,
) {
    init {
        require(windowMs > 0) { "Window must be positive" }
        require(capacity > 0) { "Capacity must be positive" }
    }

    private val stamps = LongArray(capacity)
    private var count = 0
    private var head = 0

    /** Records one event at [nowMs] (monotonic clock, same epoch as prior ticks). */
    fun tick(nowMs: Long) {
        stamps[head] = nowMs
        head = (head + 1) % capacity
        if (count < capacity) count += 1
    }

    /** Events per second inside the trailing window, or null when no event was ever recorded. */
    fun rate(nowMs: Long): Double? {
        if (count == 0) return null
        var inside = 0
        // Walk newest to oldest; stamps are inserted in time order, so the
        // first stamp older than the window ends the count.
        for (i in 0 until count) {
            val idx = (head - 1 - i + capacity * 2) % capacity
            if (nowMs - stamps[idx] > windowMs) break
            inside += 1
        }
        return inside * 1000.0 / windowMs
    }

    /** Timestamp of the newest event, or null when none was recorded. */
    fun newestStamp(): Long? = if (count == 0) null else stamps[(head - 1 + capacity) % capacity]

    /** Forgets all events (session start/stop reset). */
    fun reset() {
        count = 0
        head = 0
    }
}
