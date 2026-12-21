package com.translatescreen.pipeline

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.Closeable
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

internal data class TranslationLayer(val bounds: Rect, val textBounds: Rect, val cleanBackground: Bitmap, val translatedText: String)

internal class FrameProcessor(
    private val source: String,
    private val target: String,
    private val translator: OfflineTranslator,
    private val telemetry: PipelineTelemetry,
    private val publish: (List<TranslationLayer>, Long) -> Unit
) : Closeable {
    private val latin = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val chinese = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    private val recognizer get() = if (source == "zh") chinese else latin
    private var previousFrame: ByteArray? = null
    private var previousWidth = 0
    private var previousHeight = 0
    private val emptyRescan = EmptyRescan()
    private val visible = linkedMapOf<Long, TranslationLayer>()
    private val regionTracker = TextRegionTracker()
    // Bounded retry regions contain geometry only, never OCR text or bitmaps.
    private val pendingRegions = ArrayList<Rect>()
    private val translationCache = object : LinkedHashMap<String, String>(128, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 256
    }

    suspend fun process(frame: Bitmap, generation: Long, excludedControls: Rect? = null) {
        val coroutineContext = currentCoroutineContext()
        coroutineContext.ensureActive()
        val started = System.nanoTime()
        telemetry.update { copy(capture = "Active") }
        val width = frame.width; val height = frame.height
        val current = ByteArray(frame.byteCount)
        frame.copyPixelsToBuffer(ByteBuffer.wrap(current))
        telemetry.beginStep(DiagnosticStep.CHANGE_DETECTION)
        val dirtyStart = System.nanoTime()
        val old = previousFrame
        val dimensionsChanged = previousWidth != width || previousHeight != height
        val changed = if (old == null || previousWidth != width || previousHeight != height) {
            pendingRegions.clear()
            listOf(Rect(0, 0, width, height))
        } else {
            detectChangedRegions(current, old, width, height)
        }
        val nowMs = SystemClock.elapsedRealtime()
        val shouldRescan = emptyRescan.shouldRescan(nowMs, changed.isNotEmpty(), pendingRegions.isNotEmpty(), visible.isNotEmpty())
        if (shouldRescan) telemetry.update { copy(emptyRescans = emptyRescans + 1) }
        // An empty/cancelled first OCR must not permanently suppress recognition
        // of a static screen. Limit fallback full-screen OCR to one per interval.
        val dirty = changed + pendingRegions.toList() + if (shouldRescan) listOf(Rect(0, 0, width, height)) else emptyList()
        pendingRegions.clear()
        previousFrame = current; previousWidth = width; previousHeight = height
        telemetry.endStep(DiagnosticStep.CHANGE_DETECTION)
        telemetry.stage("changeDetection", elapsedMs(dirtyStart))
        telemetry.update { copy(changeDetection = "Active; ${dirty.size} changed regions", dirtyRegionCount = dirtyRegionCount + dirty.size) }
        if (dirty.isEmpty()) {
            val covered = visible.filterValues { excludedControls != null && Rect.intersects(it.textBounds, excludedControls) }.keys.toList()
            covered.forEach { visible.remove(it) }
            if (covered.isNotEmpty()) publish(visible.values.toList(), generation)
            telemetry.onFrameProcessed(); telemetry.update { copy(endToEndMs = elapsedMs(started)) }; return
        }
        // Remove genuinely changed content immediately, before OCR or a slow
        // inference. Retry-only crops must not erase already published neighbours.
        val stale = visible.filterValues { layer -> old == null || dimensionsChanged || (changed.any { Rect.intersects(layer.textBounds, it) } && RegionChange.hasChanged(current, old, width, height, layer.textBounds.left, layer.textBounds.top, layer.textBounds.right, layer.textBounds.bottom)) || (excludedControls != null && Rect.intersects(layer.textBounds, excludedControls)) }.keys.toList()
        stale.forEach { visible.remove(it) }
        if (stale.isNotEmpty()) publish(visible.values.toList(), generation)
        val roi = normalizeRegions(dirty, width, height)
        telemetry.update { copy(textDetection = "Processing ${roi.size} changed areas", recognition = "Running on-device ML Kit") }
        var recognitionNanos = 0L
        var translationNanos = 0L
        var reconstructionNanos = 0L
        regionTracker.beginFrame()
        val replacements = mutableListOf<TranslationLayer>()
        var inferenceStarted = false
        for (area in roi) {
            coroutineContext.ensureActive()
            val crop = Bitmap.createBitmap(frame, area.left, area.top, area.width(), area.height())
            try {
                telemetry.beginStep(DiagnosticStep.OCR)
                val recognitionStart = System.nanoTime()
                telemetry.update { copy(ocrCropCount = ocrCropCount + 1) }
                val result = try { recognizer.process(InputImage.fromBitmap(crop, 0)).await() }
                catch (error: Exception) { telemetry.endStep(DiagnosticStep.OCR, false, error); throw error }
                telemetry.endStep(DiagnosticStep.OCR)
                val ocrElapsed = System.nanoTime() - recognitionStart
                telemetry.stage("ocrSingle", ocrElapsed / 1_000_000)
                recognitionNanos += ocrElapsed
                telemetry.onOcrCompleted()
                telemetry.stage("textDetection+recognition", recognitionNanos / 1_000_000)
                val blocks = result.textBlocks
                val candidates = blocks.flatMap { units(it) }
                telemetry.update { copy(
                    recognition = "Completed; ${blocks.size} text blocks, ${candidates.size} candidate regions",
                    ocrBlocks = ocrBlocks + blocks.size,
                    ocrLines = ocrLines + blocks.sumOf { it.lines.size },
                    ocrElements = ocrElements + blocks.sumOf { block -> block.lines.sumOf { it.elements.size } },
                    ocrCandidates = ocrCandidates + candidates.size,
                ) }
                if (result.textBlocks.isEmpty()) {
                    telemetry.update { copy(ocrEmptyResults = ocrEmptyResults + 1) }
                }
                for (unit in candidates) {
                    coroutineContext.ensureActive()
                    val blockBox = unit.bounds
                    val global = Rect(blockBox).apply { offset(area.left, area.top); intersect(0, 0, width, height) }
                    if (global.isEmpty) continue
                    if (excludedControls != null && Rect.intersects(global, excludedControls)) {
                        telemetry.update { copy(controlExcludedCandidates = controlExcludedCandidates + 1) }
                        continue
                    }
                    if (unit.text.isBlank()) {
                        telemetry.update { copy(ocrEmptyResults = ocrEmptyResults + 1) }
                        continue
                    }
                    val key = "$source\u0000$target\u0000${unit.text.trim()}"
                    val cachedTranslation = translationCache[key]
                    if (cachedTranslation == null && inferenceStarted) {
                        // Retry using a fresh frame, so one slow model call cannot
                        // force every remaining region to wait in the same frame.
                        if (pendingRegions.size < 64) pendingRegions.add(Rect(global))
                        else { pendingRegions.clear(); pendingRegions.add(Rect(0, 0, width, height)); telemetry.update { copy(deferredQueueOverflows = deferredQueueOverflows + 1) } }
                        telemetry.update { copy(deferredBlocks = deferredBlocks + 1) }
                        continue
                    }
                    telemetry.update {
                        if (cachedTranslation != null) copy(cacheHits = cacheHits + 1)
                        else copy(cacheMisses = cacheMisses + 1)
                    }
                    val translated = if (cachedTranslation != null) cachedTranslation else {
                        inferenceStarted = true
                        telemetry.beginStep(DiagnosticStep.TRANSLATION)
                        val translationStart = System.nanoTime()
                        telemetry.update { copy(translation = "Running local inference") }
                        try { translator.translate(source, target, unit.text.trim()) { coroutineContext.ensureActive() }.also { if (it.isNotBlank()) translationCache[key] = it; telemetry.endStep(DiagnosticStep.TRANSLATION) } }
                        catch (error: kotlinx.coroutines.CancellationException) { telemetry.endStep(DiagnosticStep.TRANSLATION, false, error); throw error }
                        catch (error: Exception) {
                            telemetry.endStep(DiagnosticStep.TRANSLATION, false, error)
                            telemetry.update {
                                copy(
                                    translation = "Unavailable",
                                    lastError = safeMessage(error),
                                    translationErrors = translationErrors + 1,
                                )
                            }
                            continue
                        } finally { translationNanos += System.nanoTime() - translationStart }
                    }
                    coroutineContext.ensureActive()
                    if (translated.isBlank()) {
                        telemetry.update { copy(blankTranslations = blankTranslations + 1) }
                        continue
                    }
                    // A broad dirty crop can include a stable cached label. Its
                    // existing layer already has the right text and geometry.
                    if (cachedTranslation != null && visible.values.any { it.textBounds == global && it.translatedText == translated }) continue
                    telemetry.update {
                        copy(
                            translation = "Local ONNX model · ${translator.activeBackend}",
                            activeBackend = "Translation: ${translator.activeBackend}; Rust image kernels: CPU",
                            modelBackendWasCpu = translator.activeBackend.contains("ONNX Runtime CPU"),
                            lastError = translator.initializationIssue ?: lastError
                        )
                    }
                    telemetry.beginStep(DiagnosticStep.RECONSTRUCTION)
                    val reconstructionStart = System.nanoTime()
                    val reconstructed = reconstruct(frame, area, unit, global)
                    telemetry.endStep(DiagnosticStep.RECONSTRUCTION, reconstructed != null)
                    reconstructionNanos += System.nanoTime() - reconstructionStart
                    if (reconstructed == null) {
                        telemetry.update { copy(reconstructFailures = reconstructFailures + 1) }
                        continue
                    }
                    val (clean, imageBounds) = reconstructed
                    val layer = TranslationLayer(imageBounds, global, clean, translated)
                    // A retry crop can contain an already translated neighbour.
                    // Replace its layer rather than accumulating duplicates.
                    visible.filterValues { Rect.intersects(it.bounds, global) }.keys.toList().forEach { visible.remove(it) }
                    val regionId = regionTracker.identify(key, RegionBounds(global.left, global.top, global.right, global.bottom), visible.keys)
                    visible[regionId] = layer
                    replacements += layer
                    // Publish each completed region immediately. Waiting for every
                    // block in a frame can leave the screen blank for minutes on
                    // slower CPUs even though earlier translations succeeded.
                    telemetry.update { copy(regionsDetected = regionsDetected + 1, rendering = "Overlay update queued") }
                    telemetry.beginStep(DiagnosticStep.PUBLISH)
                    telemetry.onTranslationPublished()
                    publish(visible.values.toList(), generation)
                    telemetry.endStep(DiagnosticStep.PUBLISH)
                }
            } finally { if (crop !== frame) crop.recycle() }
        }
        telemetry.stage("textDetection+recognition", recognitionNanos / 1_000_000)
        telemetry.stage("translation", translationNanos / 1_000_000)
        telemetry.stage("reconstruction", reconstructionNanos / 1_000_000)
        telemetry.update {
            copy(
                textDetection = "On-device ML Kit",
                recognition = "On-device ML Kit",
                layout = "${visible.size} retained text blocks",
                reconstruction = if (replacements.isEmpty()) "No translated masks" else "Background reconstruction · ${replacements.size} regions",
                rendering = "Overlay update queued",
                visibleLayers = visible.size,
                pendingRegions = this@FrameProcessor.pendingRegions.size,
            )
        }
        publish(visible.values.toList(), generation)
        telemetry.onFrameProcessed()
        telemetry.update { copy(endToEndMs = elapsedMs(started)) }
    }

    private fun detectChangedRegions(current: ByteArray, previous: ByteArray, width: Int, height: Int): List<Rect> {
        val bounds = NativeImageOps.changedRegions(current, previous, width, height, 96, 18)
        return bounds.asList().chunked(4).filter { it.size == 4 }.map { Rect(it[0], it[1], it[2], it[3]) }
    }

    private data class OcrUnit(val text: String, val bounds: Rect, val masks: List<Rect>)

    // Prefer element boxes, but ML Kit may supply a line without elements.
    // Mixed Han/Latin elements are split into approximate code-point spans.
    private fun units(block: Text.TextBlock): List<OcrUnit> = block.lines.flatMap { line ->
        if (source != "zh") {
            val box = line.boundingBox
            if (box == null || line.text.isBlank()) emptyList() else listOf(OcrUnit(line.text, Rect(box), listOf(Rect(box))))
        } else {
            val pieces = if (line.elements.none { it.boundingBox != null }) listOf(line.text to line.boundingBox)
                else line.elements.map { it.text to it.boundingBox }
            val out = mutableListOf<OcrUnit>()
            var text = StringBuilder()
            var bounds: Rect? = null
            var masks = mutableListOf<Rect>()
            fun flush() {
                val box = bounds
                if (box != null) out.add(OcrUnit(text.toString(), box, masks.toList()))
                text = StringBuilder(); bounds = null; masks = mutableListOf()
            }
            for ((part, box) in pieces) {
                if (box == null || box.isEmpty) { flush(); continue }
                val spans = ChineseTextFilter.spans(part)
                if (spans.isEmpty()) { flush(); continue }
                for (span in spans) {
                    val fullElement = span.start == 0 && span.end == span.total
                    if (!fullElement) flush()
                    val left = box.left + (box.width().toLong() * span.start / span.total).toInt()
                    val right = box.left + (box.width().toLong() * span.end / span.total).toInt()
                    val spanBox = Rect(left, box.top, right.coerceAtLeast(left + 1).coerceAtMost(box.right), box.bottom)
                    if (spanBox.isEmpty) continue
                    text.append(span.text)
                    val currentBounds = bounds
                    if (currentBounds == null) bounds = Rect(spanBox) else currentBounds.union(spanBox)
                    masks.add(spanBox)
                    if (!fullElement) flush()
                }
            }
            flush()
            out
        }
    }

    private fun reconstruct(frame: Bitmap, area: Rect, unit: OcrUnit, blockBounds: Rect): Pair<Bitmap, Rect>? {
        val padding = max(20, min(blockBounds.height(), 48))
        val box = Rect(blockBounds).apply { inset(-padding, -padding); intersect(0, 0, frame.width, frame.height) }
        if (box.isEmpty) return null
        val extracted = Bitmap.createBitmap(frame, box.left, box.top, box.width(), box.height())
        val bitmap = extracted.copy(Bitmap.Config.ARGB_8888, true)
        if (extracted !== frame) extracted.recycle()
        val rgba = ByteArray(bitmap.byteCount)
        bitmap.copyPixelsToBuffer(ByteBuffer.wrap(rgba))
        val mask = ByteArray(box.width() * box.height())
        for (lineBox in unit.masks) {
            val global = Rect(lineBox).apply { offset(area.left, area.top); inset(-2, -2); intersect(box) }
            if (global.isEmpty) continue
            for (y in global.top - box.top until global.bottom - box.top) {
                for (x in global.left - box.left until global.right - box.left) mask[y * box.width() + x] = 1
            }
        }
        val ok = NativeImageOps.reconstruct(rgba, mask, bitmap.width, bitmap.height, bitmap.width * 4, 64) == 1L
        if (ok) {
            bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(rgba))
        } else {
            // Dense or large masks can exceed the native diffusion limits.
            // Fill masked pixels from an actual unmasked border sample instead
            // of silently discarding the translated layer. This is a flat-color
            // approximation, not content-aware reconstruction.
            val pixels = IntArray(box.width() * box.height())
            bitmap.getPixels(pixels, 0, box.width(), 0, 0, box.width(), box.height())
            var red = 0L; var green = 0L; var blue = 0L; var samples = 0L
            for (y in 0 until box.height()) for (x in 0 until box.width()) {
                val i = y * box.width() + x
                if (mask[i].toInt() == 0 && (x == 0 || y == 0 || x == box.width() - 1 || y == box.height() - 1)) {
                    val color = pixels[i]
                    red += android.graphics.Color.red(color); green += android.graphics.Color.green(color)
                    blue += android.graphics.Color.blue(color); samples++
                }
            }
            if (samples == 0L) {
                bitmap.recycle()
                telemetry.update { copy(lastError = "Background reconstruction failed: no unmasked border samples") }
                return null
            }
            val fill = android.graphics.Color.rgb((red / samples).toInt(), (green / samples).toInt(), (blue / samples).toInt())
            for (i in mask.indices) if (mask[i].toInt() != 0) pixels[i] = fill
            bitmap.setPixels(pixels, 0, box.width(), 0, 0, box.width(), box.height())
            telemetry.update { copy(reconstructionFallbacks = reconstructionFallbacks + 1) }
        }
        // Only paint the source text rectangle; the padding was needed for
        // reconstruction sampling and must not cover adjacent controls/labels.
        val result = Bitmap.createBitmap(bitmap, blockBounds.left - box.left, blockBounds.top - box.top, blockBounds.width(), blockBounds.height())
        if (result !== bitmap) bitmap.recycle()
        return result to Rect(blockBounds)
    }

    private fun normalizeRegions(input: List<Rect>, width: Int, height: Int): List<Rect> {
        val expanded = input.map { Rect(it).apply { inset(-96, -64); intersect(0, 0, width, height) } }
        val merged = try {
            val flat = IntArray(expanded.size * 4)
            expanded.forEachIndexed { index, rect ->
                flat[index * 4] = rect.left; flat[index * 4 + 1] = rect.top
                flat[index * 4 + 2] = rect.right; flat[index * 4 + 3] = rect.bottom
            }
            val result = NativeImageOps.mergeRegions(flat, 24)
            check(result.size % 4 == 0) { "native merge returned an odd rectangle count" }
            result.asList().chunked(4).map { Rect(it[0], it[1], it[2], it[3]) }
        } catch (error: IllegalStateException) {
            // Contract violation in the native merge: keep the unmerged rects
            // (still valid regions) rather than carrying a duplicate Kotlin kernel.
            telemetry.update { copy(lastError = "Native region merge rejected its input; using unmerged regions") }
            expanded
        }
        if (merged.size > 12) return listOf(Rect(0, 0, width, height))
        return merged
    }

    private fun safeMessage(error: Throwable): String = (error.message ?: error.javaClass.simpleName).take(180)
    private fun elapsedMs(start: Long) = ((System.nanoTime() - start) / 1_000_000).coerceAtLeast(0)

    fun invalidate() {
        visible.clear()
        telemetry.update { copy(visibleLayers = 0, pendingRegions = 0) }
        regionTracker.clear()
        pendingRegions.clear()
        previousFrame = null
        previousWidth = 0; previousHeight = 0; emptyRescan.reset()
    }

    override fun close() {
        latin.close(); chinese.close()
        visible.clear(); regionTracker.clear(); pendingRegions.clear(); previousFrame = null; translationCache.clear()
    }
}
