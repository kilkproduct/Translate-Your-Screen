package com.translatescreen.pipeline

import android.os.Debug
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * Single source of truth for runtime diagnostics.
 *
 * Every counter and rate here is fed by an actual event at the pipeline
 * boundary it names; nothing is derived from UI recomposition or from a
 * single frame's latency. FPS values are sliding-window rates and stay
 * `null` (unavailable) while no session is running, so the UI can show
 * the difference between "not measuring" and a measured zero.
 */
class PipelineTelemetry {
    private val mutable = MutableStateFlow(DiagnosticsSnapshot())
    val snapshots: StateFlow<DiagnosticsSnapshot> = mutable
    private val peakPss = AtomicLong(0)
    private var lastPssSampleAtMs = Long.MIN_VALUE
    private var lastPssBytes = 0L

    private val history = DiagnosticHistory()
    private val timings = mutableMapOf<String, TimingSummary>()
    private var sessionStartMs = 0L
    private var sessionEndMs: Long? = null
    private val captureRate = FpsRate()
    private val processRate = FpsRate()
    private val ocrRate = FpsRate()
    private val translationRate = FpsRate()
    private val overlayRate = FpsRate()

    private fun now() = SystemClock.elapsedRealtime()

    @Synchronized fun update(transform: DiagnosticsSnapshot.() -> DiagnosticsSnapshot) {
        val now = now()
        if (lastPssSampleAtMs == Long.MIN_VALUE || now - lastPssSampleAtMs >= 1_000) {
            lastPssBytes = Debug.getPss().toLong() * 1024
            lastPssSampleAtMs = now
            peakPss.accumulateAndGet(lastPssBytes) { old, current -> maxOf(old, current) }
        }
        val transformed = mutable.value.transform()
        mutable.value = transformed.copy(
            currentRamBytes = lastPssBytes,
            peakRamBytes = peakPss.get(),
            captureFps = if (transformed.sessionActive) captureRate.rate(now) else null,
            processingFps = if (transformed.sessionActive) processRate.rate(now) else null,
            ocrFps = if (transformed.sessionActive) ocrRate.rate(now) else null,
            translationUpdateFps = if (transformed.sessionActive) translationRate.rate(now) else null,
            overlayFps = if (transformed.sessionActive) overlayRate.rate(now) else null,
        )
    }

    @Synchronized internal fun beginStep(step: DiagnosticStep) { history.begin(step, now()) }
    @Synchronized internal fun endStep(step: DiagnosticStep, success: Boolean = true, error: Throwable? = null) {
        val category = when (error) {
            is MissingLanguagePackException -> DiagnosticFailure.MISSING_PACK
            is kotlinx.coroutines.CancellationException -> DiagnosticFailure.CANCELLED
            is IllegalArgumentException -> DiagnosticFailure.INVALID_INPUT
            is IllegalStateException -> DiagnosticFailure.INVALID_STATE
            is LinkageError -> DiagnosticFailure.NATIVE_LINK
            null -> null
            else -> DiagnosticFailure.OTHER
        }
        history.finish(step, if (success) DiagnosticOutcome.COMPLETED else DiagnosticOutcome.FAILED, now(), category)
    }
    @Synchronized internal fun historySnapshot(): DiagnosticHistorySnapshot = DiagnosticHistorySnapshot(
        history.currentStep(), history.currentElapsedMs(now()), history.snapshot(), history.failureSnapshot(), history.totalsSnapshot(),
        (if (sessionStartMs == 0L) 0L else (sessionEndMs ?: now()).minus(sessionStartMs).coerceAtLeast(0)), timings.mapValues { it.value.snapshot() }
    )

    @Synchronized fun transitionSession(next: SessionState): Boolean {
        if (!mutable.value.sessionState.canTransitionTo(next)) return false
        update { copy(sessionState = next) }
        return true
    }

    fun sampleMemory() { update { this } }

    /** Forces a rate refresh with no other state change (periodic tick while a session runs). */
    fun tickRates() { update { this } }

    @Synchronized fun stage(name: String, elapsedMs: Long) {
        // Only fixed stage names are collected; never accept arbitrary strings in export.
        if (name !in TIMING_NAMES) return
        timings.getOrPut(name) { TimingSummary() }.add(elapsedMs)
        update { copy(stageMs = stageMs + (name to elapsedMs)) }
    }

    private companion object {
        val TIMING_NAMES = setOf("captureDelivery", "captureConversion", "changeDetection", "textDetection+recognition", "ocrSingle", "mtEncode", "mtBeam", "modelInitialization", "translation", "reconstruction", "overlayDraw", "frameProcessing")
    }

    // ---- session lifecycle -------------------------------------------------

    /** Called when capture starts: counters and rates restart with the session. */
    @Synchronized fun sessionStarted() {
        captureRate.reset(); processRate.reset(); ocrRate.reset(); translationRate.reset(); overlayRate.reset()
        sessionStartMs = now(); sessionEndMs = null; history.reset(sessionStartMs); timings.clear()
        update {
            copy(
                sessionActive = true,
                sessionState = SessionState.ACTIVE,
                lastError = null,
                framesCaptured = 0,
                framesProcessed = 0,
                framesDropped = 0,
                framesPaused = 0,
                framesOwnActivity = 0,
                sceneInvalidations = 0,
                activityVisibilityInvalidations = 0,
                resizeInvalidations = 0,
                pauseInvalidations = 0,
                frameCancellations = 0,
                frameErrors = 0,
                modelBackendWasCpu = false,
                overlaySubmissions = 0,
                overlayUpdatesApplied = 0,
                staleUpdatesSuppressed = 0,
                overlayDrawCount = 0,
                dirtyRegionCount = 0,
                ocrCropCount = 0,
                deferredQueueOverflows = 0,
                visibleLayers = 0,
                pendingRegions = 0,
                regionsDetected = 0,
                deferredBlocks = 0,
                cacheHits = 0,
                cacheMisses = 0,
                ocrEmptyResults = 0,
                ocrBlocks = 0,
                ocrLines = 0,
                ocrElements = 0,
                ocrCandidates = 0,
                controlExcludedCandidates = 0,
                emptyRescans = 0,
                blankTranslations = 0,
                translationErrors = 0,
                reconstructFailures = 0,
                reconstructionFallbacks = 0,
                truncatedDecodes = 0,
                lastDecodeSteps = 0,
                lastSourceTokens = 0,
                lastOutputTokens = 0,
                endToEndMs = 0,
                stageMs = emptyMap(),
            )
        }
    }

    /** Called when capture stops: rates go back to unavailable. */
    @Synchronized fun sessionStopped() {
        sessionEndMs = now()
        history.finishAll(sessionEndMs!!)
        captureRate.reset(); processRate.reset(); ocrRate.reset(); translationRate.reset(); overlayRate.reset()
        update { copy(sessionActive = false, sessionState = if (sessionState == SessionState.ERROR) SessionState.ERROR else SessionState.STOPPED) }
    }

    // ---- event feeds (one call per real event) -----------------------------

    @Synchronized fun onFrameCaptured() {
        captureRate.tick(now())
        update { copy(framesCaptured = framesCaptured + 1) }
    }

    @Synchronized fun onFrameProcessed() {
        processRate.tick(now())
        update { copy(framesProcessed = framesProcessed + 1) }
    }

    @Synchronized fun onOcrCompleted() { ocrRate.tick(now()) }

    /** A publish that actually carried at least one translated layer. */
    @Synchronized fun onTranslationPublished() {
        translationRate.tick(now())
    }

    @Synchronized fun onOverlayDrawn() {
        overlayRate.tick(now())
        update { copy(overlayDrawCount = overlayDrawCount + 1) }
    }

    /** True when a translation update happened within [withinMs] (menu activity indicator). */
    @Synchronized
    fun recentTranslation(withinMs: Long): Boolean {
        val newest = translationRate.newestStamp() ?: return false
        return now() - newest <= withinMs
    }
}

data class DiagnosticsSnapshot(
    val capture: String = "Idle",
    val changeDetection: String = "Idle",
    val textDetection: String = "Idle",
    val recognition: String = "Idle",
    val layout: String = "Idle",
    val translation: String = "Idle",
    val reconstruction: String = "Idle",
    val rendering: String = "Idle",
    val activeBackend: String = "Not initialized",
    val acceleratorAvailability: String = "Not probed",
    val lastError: String? = null,
    val sessionActive: Boolean = false,
    val sessionState: SessionState = SessionState.STOPPED,
    val framesCaptured: Long = 0,
    val framesProcessed: Long = 0,
    val framesDropped: Long = 0,
    val framesPaused: Long = 0,
    val framesOwnActivity: Long = 0,
    val sceneInvalidations: Long = 0,
    val activityVisibilityInvalidations: Long = 0,
    val resizeInvalidations: Long = 0,
    val pauseInvalidations: Long = 0,
    val frameCancellations: Long = 0,
    val frameErrors: Long = 0,
    val modelBackendWasCpu: Boolean = false,
    val overlaySubmissions: Long = 0,
    val overlayUpdatesApplied: Long = 0,
    val staleUpdatesSuppressed: Long = 0,
    val overlayDrawCount: Long = 0,
    val dirtyRegionCount: Long = 0,
    val ocrCropCount: Long = 0,
    val deferredQueueOverflows: Long = 0,
    val visibleLayers: Int = 0,
    val pendingRegions: Int = 0,
    val sessionSource: String = "",
    val sessionTarget: String = "",
    val captureWidth: Int = 0,
    val captureHeight: Int = 0,
    val captureDensity: Int = 0,
    val overlayOriginX: Int = 0,
    val overlayOriginY: Int = 0,
    val overlayWidth: Int = 0,
    val overlayHeight: Int = 0,
    val overlayWindowAlpha: Float = 0f,
    val regionsDetected: Long = 0,
    val deferredBlocks: Long = 0,
    val cacheHits: Long = 0,
    val cacheMisses: Long = 0,
    val ocrEmptyResults: Long = 0,
    val ocrBlocks: Long = 0,
    val ocrLines: Long = 0,
    val ocrElements: Long = 0,
    val ocrCandidates: Long = 0,
    val controlExcludedCandidates: Long = 0,
    val emptyRescans: Long = 0,
    val blankTranslations: Long = 0,
    val translationErrors: Long = 0,
    val reconstructFailures: Long = 0,
    val reconstructionFallbacks: Long = 0,
    val truncatedDecodes: Long = 0,
    val lastDecodeSteps: Long = 0,
    val lastSourceTokens: Long = 0,
    val lastOutputTokens: Long = 0,
    val currentRamBytes: Long = 0,
    val peakRamBytes: Long = 0,
    val endToEndMs: Long = 0,
    val stageMs: Map<String, Long> = emptyMap(),
    /** Sliding-window rates, events per second. null = no session / not measuring. */
    val captureFps: Double? = null,
    val processingFps: Double? = null,
    val ocrFps: Double? = null,
    val translationUpdateFps: Double? = null,
    val overlayFps: Double? = null,
)

internal data class DiagnosticHistorySnapshot(
    val currentStep: DiagnosticStep?,
    val currentElapsedMs: Long?,
    val events: List<DiagnosticEvent>,
    val failures: List<DiagnosticEvent>,
    val stepTotals: Map<DiagnosticStep, DiagnosticStepTotals>,
    val sessionDurationMs: Long,
    val timingSummaries: Map<String, TimingSummarySnapshot>,
)
