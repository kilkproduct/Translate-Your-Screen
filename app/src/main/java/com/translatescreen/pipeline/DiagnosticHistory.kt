package com.translatescreen.pipeline

/** Fixed vocabulary prevents recognized text, paths and exception messages entering exports. */
internal enum class DiagnosticStep {
    FRAME_CONVERSION, FRAME, CHANGE_DETECTION, OCR, TRANSLATION, MODEL_LOAD, INFERENCE, RECONSTRUCTION, PUBLISH
}

internal enum class DiagnosticOutcome { STARTED, COMPLETED, FAILED }
internal enum class DiagnosticFailure { MISSING_PACK, INVALID_INPUT, INVALID_STATE, NATIVE_LINK, CANCELLED, OTHER }

internal data class DiagnosticEvent(
    val atMs: Long,
    val step: DiagnosticStep,
    val outcome: DiagnosticOutcome,
    val elapsedMs: Long? = null,
    val failure: DiagnosticFailure? = null,
)

/** Bounded, session-relative and content-free; callers provide a monotonic timestamp. */
internal class DiagnosticHistory(private val capacity: Int = 128) {
    init { require(capacity > 0) }
    private val events = ArrayDeque<DiagnosticEvent>()
    private var sessionStartMs = 0L
    private var startedAtMs: Long? = null
    private var active: DiagnosticStep? = null

    fun reset(nowMs: Long) {
        events.clear(); sessionStartMs = nowMs; startedAtMs = null; active = null
    }

    fun begin(step: DiagnosticStep, nowMs: Long) {
        active = step; startedAtMs = nowMs
        add(DiagnosticEvent((nowMs - sessionStartMs).coerceAtLeast(0), step, DiagnosticOutcome.STARTED))
    }

    fun finish(outcome: DiagnosticOutcome, nowMs: Long, failure: DiagnosticFailure? = null) {
        require(outcome != DiagnosticOutcome.STARTED)
        val step = active ?: return
        val elapsed = (nowMs - (startedAtMs ?: nowMs)).coerceAtLeast(0)
        add(DiagnosticEvent((nowMs - sessionStartMs).coerceAtLeast(0), step, outcome, elapsed, failure))
        active = null; startedAtMs = null
    }

    fun snapshot(): List<DiagnosticEvent> = events.toList()
    fun currentStep(): DiagnosticStep? = active
    fun currentElapsedMs(nowMs: Long): Long? = startedAtMs?.let { (nowMs - it).coerceAtLeast(0) }
    private fun add(event: DiagnosticEvent) {
        if (events.size == capacity) events.removeFirst()
        events.addLast(event)
    }
}
