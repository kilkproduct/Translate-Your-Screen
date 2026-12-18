package com.translatescreen.pipeline

import android.os.Debug
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicLong

class PipelineTelemetry {
    private val mutable = MutableStateFlow(DiagnosticsSnapshot())
    val snapshots: StateFlow<DiagnosticsSnapshot> = mutable
    private val peakPss = AtomicLong(0)
    private var lastPssSampleAtMs = Long.MIN_VALUE
    private var lastPssBytes = 0L

    @Synchronized fun update(transform: DiagnosticsSnapshot.() -> DiagnosticsSnapshot) {
        val now = SystemClock.elapsedRealtime()
        if (lastPssSampleAtMs == Long.MIN_VALUE || now - lastPssSampleAtMs >= 1_000) {
            lastPssBytes = Debug.getPss().toLong() * 1024
            lastPssSampleAtMs = now
            peakPss.accumulateAndGet(lastPssBytes) { old, current -> maxOf(old, current) }
        }
        mutable.value = mutable.value.transform().copy(currentRamBytes = lastPssBytes, peakRamBytes = peakPss.get())
    }

    fun sampleMemory() { update { this } }

    fun stage(name: String, elapsedMs: Long) {
        update { copy(stageMs = stageMs + (name to elapsedMs)) }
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
    val framesCaptured: Long = 0,
    val framesProcessed: Long = 0,
    val framesDropped: Long = 0,
    val regionsDetected: Long = 0,
    val currentRamBytes: Long = 0,
    val peakRamBytes: Long = 0,
    val endToEndMs: Long = 0,
    val stageMs: Map<String, Long> = emptyMap()
) {
    val framesPerSecond: Double get() = if (endToEndMs > 0) 1000.0 / endToEndMs else 0.0
}
