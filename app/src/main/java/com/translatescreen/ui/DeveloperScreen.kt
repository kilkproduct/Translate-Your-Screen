package com.translatescreen.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.translatescreen.TysApplication
import com.translatescreen.pipeline.DiagnosticsSnapshot
import com.translatescreen.pipeline.NativeImageOps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import android.os.Build
import android.provider.Settings
import com.translatescreen.BuildConfig
import java.util.Locale

/**
 * Developer mode: real runtime state only: installed models, backend,
 * pipeline stage status, measured stage latencies, frame counters, memory,
 * native benchmarks and a privacy-safe export.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun DeveloperScreen(snapshot: DiagnosticsSnapshot, app: TysApplication, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var installedPacks by remember { mutableStateOf(emptyList<com.translatescreen.packs.PackStatus>()) }
    LaunchedEffect(app) {
        installedPacks = withContext(Dispatchers.IO) { app.packManager.installed() }
        while (true) {
            app.telemetry.sampleMemory()
            delay(1_000)
        }
    }
    var benchmark by remember { mutableStateOf<String?>(null) }
    var benchmarkRunning by remember { mutableStateOf(false) }
    val payload = remember { mutableStateOf("") }
    var exportResult by remember { mutableStateOf<String?>(null) }
    val documentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runCatching {
            context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(payload.value) }
                ?: error("Could not open export destination")
            exportResult = "Diagnostics saved. Screenshots, recognized text and error messages are not included."
        }.onFailure { exportResult = "Export failed: ${it.message ?: "storage error"}" }
    }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = TysSpacing.screen, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Icon(Icons.Default.Terminal, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text("Live runtime diagnostics", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        }

        SectionHeader("Models and backend")
        if (installedPacks.isEmpty()) {
            Text("No compatible packs are installed.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        installedPacks.forEach { pack ->
            KeyValueRow(
                "${languageName(pack.source)} to ${languageName(pack.target)}",
                "${pack.format} · ${formatBytes(pack.storageBytes)}",
            )
        }
        KeyValueRow("Inference backend", snapshot.activeBackend)
        KeyValueRow("Accelerators", snapshot.acceleratorAvailability)
        KeyValueRow("Per-operator placement", "Not exposed by this implementation")

        val liveHistory = app.telemetry.historySnapshot()
        SectionHeader("Current work")
        DiagnosticRow("In progress", liveHistory.currentStep?.name?.replace('_', ' ') ?: "None")
        DiagnosticRow("Time in current step", liveHistory.currentElapsedMs?.let { formatLatency(it) } ?: "Unavailable")
        DiagnosticRow("Recent events retained", liveHistory.events.size.toString())
        Text("The export includes device model, Android version and a bounded stage history. It excludes screenshots, recognized text and error messages.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        SectionHeader("Pipeline stages")
        DiagnosticRow("Session", snapshot.sessionState.name)
        DiagnosticRow("Screen capture", snapshot.capture)
        DiagnosticRow("Change detection", snapshot.changeDetection)
        DiagnosticRow("Text detection", snapshot.textDetection)
        DiagnosticRow("Recognition", snapshot.recognition)
        DiagnosticRow("Layout", snapshot.layout)
        DiagnosticRow("Translation", snapshot.translation)
        DiagnosticRow("Mask reconstruction", snapshot.reconstruction)
        DiagnosticRow("Rendering", snapshot.rendering)

        SectionHeader("Performance", caption = "on this device")
        DiagnosticRow("Frame pipeline time", if (snapshot.framesProcessed > 0) formatLatency(snapshot.endToEndMs) else "Unavailable")
        DiagnosticRow("Capture rate", formatRate(snapshot.captureFps))
        DiagnosticRow("Processing rate", formatRate(snapshot.processingFps))
        DiagnosticRow("OCR completion rate", formatRate(snapshot.ocrFps))
        DiagnosticRow("Translation update rate", formatRate(snapshot.translationUpdateFps))
        DiagnosticRow("Overlay draw rate", formatRate(snapshot.overlayFps))
        Text("Rates count events over the last second, not device display FPS.", style = MaterialTheme.typography.bodySmall)
        if (snapshot.stageMs.isEmpty()) {
            Text("No stage timings yet. Start a translation to record them.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        snapshot.stageMs.toSortedMap().forEach { (name, ms) -> DiagnosticRow(stageLabel(name), formatLatency(ms)) }

        SectionHeader("Frames and memory")
        DiagnosticRow("Captured frames", snapshot.framesCaptured.toString())
        DiagnosticRow("Processed frames", snapshot.framesProcessed.toString())
        DiagnosticRow("Dropped frames", snapshot.framesDropped.toString())
        DiagnosticRow("Empty OCR results", snapshot.ocrEmptyResults.toString())
        DiagnosticRow("OCR blocks / lines / elements", "${snapshot.ocrBlocks} / ${snapshot.ocrLines} / ${snapshot.ocrElements}")
        DiagnosticRow("OCR candidates / control exclusions", "${snapshot.ocrCandidates} / ${snapshot.controlExcludedCandidates}")
        DiagnosticRow("Empty-screen OCR retries", snapshot.emptyRescans.toString())
        DiagnosticRow("Blank translations", snapshot.blankTranslations.toString())
        DiagnosticRow("Translation errors", snapshot.translationErrors.toString())
        DiagnosticRow("Reconstruction failures", snapshot.reconstructFailures.toString())
        DiagnosticRow("Flat-color background fallbacks", snapshot.reconstructionFallbacks.toString())
        DiagnosticRow("Last source / output tokens", if (snapshot.lastSourceTokens > 0) "${snapshot.lastSourceTokens} / ${snapshot.lastOutputTokens}" else "Unavailable")
        DiagnosticRow("Last decode steps", if (snapshot.lastDecodeSteps > 0) snapshot.lastDecodeSteps.toString() else "Unavailable")
        DiagnosticRow("Translated blocks", snapshot.regionsDetected.toString())
        DiagnosticRow("Deferred blocks", snapshot.deferredBlocks.toString())
        DiagnosticRow("Translation cache hits / misses", "${snapshot.cacheHits} / ${snapshot.cacheMisses}")
        DiagnosticRow("Current / peak process PSS", "${formatBytes(snapshot.currentRamBytes)} / ${formatBytes(snapshot.peakRamBytes)}")
        if (snapshot.currentRamBytes > 0) {
            val ratio = (snapshot.currentRamBytes / (512.0 * 1024 * 1024)).coerceIn(0.0, 1.0)
            LinearProgressIndicator(progress = { ratio.toFloat() }, modifier = Modifier.fillMaxWidth())
            Text("512 MB reference budget", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        if (snapshot.lastError != null) {
            HorizontalDivider()
            Text("Runtime issue: ${snapshot.lastError}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }

        SectionHeader("Native benchmarks")
        Button(
            enabled = !benchmarkRunning,
            onClick = {
                benchmarkRunning = true
                scope.launch(Dispatchers.Default) {
                    try {
                        val width = 256; val height = 256
                        val old = ByteArray(width * height * 4)
                        val changed = old.clone()
                        // One whole tile (96..127): every sampled point of tile
                        // (96,96)-(128,128) differs from the black frame, so the
                        // mean channel diff (~85) clears threshold 18 and the
                        // detector returns a non-empty region list.
                        for (y in 96 until 128) for (x in 96 until 128) changed[(y * width + x) * 4] = 255.toByte()
                        repeat(3) { NativeImageOps.changedRegions(changed, old, width, height, 32, 18) }
                        val samples = (0 until 12).map {
                            val start = System.nanoTime()
                            val result = NativeImageOps.changedRegions(changed, old, width, height, 32, 18)
                            check(result.isNotEmpty())
                            (System.nanoTime() - start) / 1_000_000.0
                        }.sorted()
                        val median = samples[samples.size / 2]
                        withContext(Dispatchers.Main) {
                            benchmark = "${"%.3f".format(Locale.ROOT, median)} ms median, Rust change detector, 12 runs on a 256x256 RGBA frame"
                            benchmarkRunning = false
                        }
                    } catch (error: Exception) {
                        withContext(Dispatchers.Main) {
                            benchmark = "Benchmark failed: ${(error.message ?: error.javaClass.simpleName).take(140)}"
                            benchmarkRunning = false
                        }
                    } catch (error: LinkageError) {
                        withContext(Dispatchers.Main) {
                            benchmark = "Benchmark unavailable: native Rust library was not loaded"
                            benchmarkRunning = false
                        }
                    }
                }
            },
        ) {
            if (benchmarkRunning) LoadingIndicator(Modifier.size(18.dp)) else Icon(Icons.Default.Speed, contentDescription = null)
            Spacer(Modifier.size(8.dp))
            Text("Run change-detection benchmark")
        }
        if (benchmark != null) Text(benchmark!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        HorizontalDivider(Modifier.padding(top = 8.dp))
        OutlinedButton(onClick = {
            // Capture a consistent recent snapshot at the moment the user chooses export.
            // Never serialize runtime error messages, model names, paths, OCR or translated text.
            val current = app.telemetry.snapshots.value
            val history = app.telemetry.historySnapshot()
            val rates = JSONObject().apply {
                put("windowMs", 1000)
                put("capturePerSecond", current.captureFps ?: JSONObject.NULL)
                put("processedPerSecond", current.processingFps ?: JSONObject.NULL)
                put("ocrPerSecond", current.ocrFps ?: JSONObject.NULL)
                put("translationUpdatesPerSecond", current.translationUpdateFps ?: JSONObject.NULL)
                put("overlayDrawsPerSecond", current.overlayFps ?: JSONObject.NULL)
            }
            val events = JSONArray().apply {
                history.events.forEach { event -> put(JSONObject().apply {
                    put("sessionElapsedMs", event.atMs)
                    put("step", event.step.name)
                    put("outcome", event.outcome.name)
                    put("elapsedMs", event.elapsedMs ?: JSONObject.NULL)
                    put("failureCategory", event.failure?.name ?: JSONObject.NULL)
                }) }
            }
            val failures = JSONArray().apply {
                history.failures.forEach { event -> put(JSONObject().apply {
                    put("sessionElapsedMs", event.atMs)
                    put("step", event.step.name)
                    put("elapsedMs", event.elapsedMs ?: JSONObject.NULL)
                    put("failureCategory", event.failure?.name ?: JSONObject.NULL)
                }) }
            }
            val stepTotals = JSONObject().apply {
                history.stepTotals.forEach { (step, total) -> put(step.name, JSONObject().apply {
                    put("started", total.started)
                    put("completed", total.completed)
                    put("failed", total.failed)
                    put("cancelled", total.cancelled)
                    put("maxCompletedMs", if (total.completed > 0) total.maxCompletedMs else JSONObject.NULL)
                }) }
            }
            val timingSummaries = JSONObject().apply {
                history.timingSummaries.forEach { (stage, timing) -> put(stage, JSONObject().apply {
                    put("count", timing.count)
                    put("p50UpperMs", timing.p50UpperMs ?: JSONObject.NULL)
                    put("p95UpperMs", timing.p95UpperMs ?: JSONObject.NULL)
                    put("maxMs", timing.maxMs ?: JSONObject.NULL)
                }) }
            }
            val observations = JSONArray().apply {
                if (current.framesCaptured > 0 && current.framesProcessed == 0L) put("NO_PROCESSED_FRAMES")
                if (current.ocrCropCount > 0 && current.ocrCandidates == 0L) put("NO_OCR_CANDIDATES")
                if (current.ocrCandidates > 0 && current.cacheMisses + current.cacheHits == 0L) put("NO_TRANSLATION_ATTEMPTS")
                if (current.frameCancellations > 0) put("FRAME_CANCELLATIONS_OCCURRED")
                if (current.framesCaptured > 0 && current.framesDropped * 100 / current.framesCaptured >= 75) put("HIGH_BUSY_DROP_RATE")
                if (current.deferredQueueOverflows > 0) put("DEFERRED_QUEUE_OVERFLOW")
                if ((history.timingSummaries["ocrSingle"]?.p50UpperMs ?: 0) >= 2500) put("SLOW_OCR_MEDIAN_BOUND")
                if ((history.timingSummaries["mtBeam"]?.p50UpperMs ?: 0) >= 2500) put("SLOW_BEAM_MEDIAN_BOUND")
            }
            payload.value = JSONObject().apply {
                put("format", "tys-diagnostics-v3")
                put("appVersion", BuildConfig.VERSION_NAME)
                put("appVersionCode", BuildConfig.VERSION_CODE)
                put("buildRevision", BuildConfig.BUILD_REVISION)
                put("sessionDurationMs", history.sessionDurationMs)
                put("timingPercentilesAreBucketUpperBounds", true)
                put("timingNotes", "OCR and model summaries contain completed samples; frameProcessing also includes cancelled or failed work. These are not capture-to-display latency. Recent events track nested stages independently but are bounded; simultaneous operations of the same stage are not distinguished.")
                put("timingSummaries", timingSummaries)
                put("stepTotals", stepTotals)
                put("observations", observations)
                put("recentFailures", failures)
                put("languagePair", JSONObject().apply {
                    val allowed = setOf("zh", "en", "ja", "ko", "fr", "de", "es", "pt", "it", "ru")
                    put("source", current.sessionSource.takeIf { it in allowed } ?: JSONObject.NULL)
                    put("target", current.sessionTarget.takeIf { it in allowed } ?: JSONObject.NULL)
                })
                put("captureGeometry", JSONObject().apply {
                    put("widthPx", current.captureWidth)
                    put("heightPx", current.captureHeight)
                    put("densityDpi", current.captureDensity)
                    put("overlayOriginXPx", current.overlayOriginX)
                    put("overlayOriginYPx", current.overlayOriginY)
                    put("overlayWidthPx", current.overlayWidth)
                    put("overlayHeightPx", current.overlayHeight)
                    put("overlayWindowAlpha", current.overlayWindowAlpha.toDouble())
                })
                put("androidApi", Build.VERSION.SDK_INT)
                put("deviceModel", Build.MODEL)
                put("supportedAbis", JSONArray(Build.SUPPORTED_ABIS.toList()))
                put("overlayPermissionGranted", Settings.canDrawOverlays(context))
                put("installedPackCount", installedPacks.size)
                put("modelInitialized", current.stageMs.containsKey("modelInitialization"))
                put("backend", if (current.modelBackendWasCpu) "ONNX Runtime CPU" else JSONObject.NULL)
                put("sessionActive", current.sessionActive)
                put("sessionState", current.sessionState.name)
                put("errorPresent", current.lastError != null)
                put("currentStep", history.currentStep?.name ?: JSONObject.NULL)
                put("currentStepElapsedMs", history.currentElapsedMs ?: JSONObject.NULL)
                put("recentEvents", events)
                put("rates", rates)
                put("counters", JSONObject().apply {
                    put("framesCaptured", current.framesCaptured)
                    put("framesProcessed", current.framesProcessed)
                    put("framesDropped", current.framesDropped)
                    put("framesOwnActivity", current.framesOwnActivity)
                    put("framesPaused", current.framesPaused)
                    put("frameCancellations", current.frameCancellations)
                    put("frameErrors", current.frameErrors)
                    put("sceneInvalidations", current.sceneInvalidations)
                    put("activityVisibilityInvalidations", current.activityVisibilityInvalidations)
                    put("resizeInvalidations", current.resizeInvalidations)
                    put("pauseInvalidations", current.pauseInvalidations)
                    put("dirtyRegions", current.dirtyRegionCount)
                    put("ocrCrops", current.ocrCropCount)
                    put("deferredQueueOverflows", current.deferredQueueOverflows)
                    put("overlaySubmissions", current.overlaySubmissions)
                    put("overlayUpdatesApplied", current.overlayUpdatesApplied)
                    put("staleUpdatesSuppressed", current.staleUpdatesSuppressed)
                    put("overlayDraws", current.overlayDrawCount)
                    put("lastCompletedVisibleLayers", current.visibleLayers)
                    put("lastCompletedPendingRegions", current.pendingRegions)
                    put("translatedBlocks", current.regionsDetected)
                    put("deferredBlocks", current.deferredBlocks)
                    put("translationCacheHits", current.cacheHits)
                    put("translationCacheMisses", current.cacheMisses)
                    put("emptyOcrResults", current.ocrEmptyResults)
                    put("ocrBlocks", current.ocrBlocks)
                    put("ocrLines", current.ocrLines)
                    put("ocrElements", current.ocrElements)
                    put("ocrCandidates", current.ocrCandidates)
                    put("controlExcludedCandidates", current.controlExcludedCandidates)
                    put("emptyRescans", current.emptyRescans)
                    put("blankTranslations", current.blankTranslations)
                    put("translationErrors", current.translationErrors)
                    put("reconstructionFailures", current.reconstructFailures)
                    put("reconstructionFallbacks", current.reconstructionFallbacks)
                    put("lastDecodeSteps", current.lastDecodeSteps)
                    put("lastSourceTokens", current.lastSourceTokens)
                    put("lastOutputTokens", current.lastOutputTokens)
                })
                put("currentPssBytes", current.currentRamBytes)
                put("peakPssBytes", current.peakRamBytes)
                put("lastPipelineMs", if (current.framesProcessed > 0) current.endToEndMs else JSONObject.NULL)
                put("lastStageLatencyMs", JSONObject(current.stageMs))
                put("containsScreenshots", false)
                put("containsRecognizedText", false)
                put("containsErrorMessages", false)
            }.toString(2)
            exportResult = null
            documentLauncher.launch("translate-your-screen-diagnostics.json")
        }) { Text("Export privacy-safe diagnostics") }
        if (exportResult != null) Text(exportResult!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun DiagnosticRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = androidx.compose.ui.Alignment.Top,
    ) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(
            value,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
        )
    }
}

private fun formatRate(rate: Double?): String = rate?.let { "%.1f / s".format(Locale.ROOT, it) } ?: "Unavailable"
private fun formatLatency(ms: Long): String = if (ms >= 1_000) "%.1f s".format(Locale.ROOT, ms / 1000.0) else "$ms ms"
private fun stageLabel(name: String): String = when (name) {
    "mtBeam" -> "Translation decoding"
    "mtEncode" -> "Translation encoder"
    "textDetection+recognition" -> "OCR"
    "modelInitialization" -> "Model initialization"
    "overlayDraw" -> "Overlay draw"
    "captureConversion" -> "Frame conversion"
    "captureDelivery" -> "Capture delivery"
    "changeDetection" -> "Change detection"
    else -> name.replaceFirstChar { it.uppercase() }
}
