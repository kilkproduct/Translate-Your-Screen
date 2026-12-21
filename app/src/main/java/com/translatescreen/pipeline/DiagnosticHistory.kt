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

internal data class DiagnosticStepTotals(
    val started: Long = 0, val completed: Long = 0, val failed: Long = 0,
    val cancelled: Long = 0, val maxCompletedMs: Long = 0,
)

/** Bounded, session-relative and content-free; callers provide a monotonic timestamp. */
internal class DiagnosticHistory(private val capacity: Int = 128) {
    init { require(capacity > 0) }
    private val events = ArrayDeque<DiagnosticEvent>()
    private val failures = ArrayDeque<DiagnosticEvent>()
    private var sessionStartMs = 0L
    private val active = linkedMapOf<DiagnosticStep, Long>()
    private val totals = mutableMapOf<DiagnosticStep, DiagnosticStepTotals>()

    fun reset(nowMs: Long) {
        events.clear(); failures.clear(); totals.clear(); sessionStartMs = nowMs; active.clear()
    }

    fun begin(step: DiagnosticStep, nowMs: Long) {
        active.remove(step)
        active[step] = nowMs
        val previous = totals[step] ?: DiagnosticStepTotals()
        totals[step] = previous.copy(started = previous.started + 1)
        add(DiagnosticEvent((nowMs - sessionStartMs).coerceAtLeast(0), step, DiagnosticOutcome.STARTED))
    }

    fun finish(step: DiagnosticStep, outcome: DiagnosticOutcome, nowMs: Long, failure: DiagnosticFailure? = null) {
        require(outcome != DiagnosticOutcome.STARTED)
        val started = active.remove(step) ?: return
        val elapsed = (nowMs - started).coerceAtLeast(0)
        val previous = totals[step] ?: DiagnosticStepTotals()
        totals[step] = previous.copy(
            completed = previous.completed + if (outcome == DiagnosticOutcome.COMPLETED) 1 else 0,
            failed = previous.failed + if (outcome == DiagnosticOutcome.FAILED) 1 else 0,
            cancelled = previous.cancelled + if (failure == DiagnosticFailure.CANCELLED) 1 else 0,
            maxCompletedMs = if (outcome == DiagnosticOutcome.COMPLETED) maxOf(previous.maxCompletedMs, elapsed) else previous.maxCompletedMs,
        )
        add(DiagnosticEvent((nowMs - sessionStartMs).coerceAtLeast(0), step, outcome, elapsed, failure))
    }

    fun finish(outcome: DiagnosticOutcome, nowMs: Long, failure: DiagnosticFailure? = null) {
        val step = active.keys.lastOrNull() ?: return
        finish(step, outcome, nowMs, failure)
    }
    fun finishAll(nowMs: Long) {
        active.keys.toList().asReversed().forEach { finish(it, DiagnosticOutcome.FAILED, nowMs, DiagnosticFailure.CANCELLED) }
    }
    fun snapshot(): List<DiagnosticEvent> = events.toList()
    fun failureSnapshot(): List<DiagnosticEvent> = failures.toList()
    fun totalsSnapshot(): Map<DiagnosticStep, DiagnosticStepTotals> = totals.toMap()
    fun currentStep(): DiagnosticStep? = active.keys.lastOrNull()
    fun currentElapsedMs(nowMs: Long): Long? = currentStep()?.let { step -> active[step]?.let { (nowMs - it).coerceAtLeast(0) } }
    private fun add(event: DiagnosticEvent) {
        if (event.outcome == DiagnosticOutcome.FAILED) {
            if (failures.size == capacity) failures.removeFirst()
            failures.addLast(event)
        }
        if (events.size == capacity) events.removeFirst()
        events.addLast(event)
    }
}
