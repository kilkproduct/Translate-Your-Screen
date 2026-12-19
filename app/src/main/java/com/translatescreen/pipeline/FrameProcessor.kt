package com.translatescreen.pipeline

import android.graphics.Bitmap
import android.graphics.Rect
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
    private val publish: (List<TranslationLayer>) -> Unit
) : Closeable {
    private val latin = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val chinese = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    private val recognizer get() = if (source == "zh") chinese else latin
    private var previousFrame: ByteArray? = null
    private var previousWidth = 0
    private var previousHeight = 0
    private val visible = linkedMapOf<String, TranslationLayer>()
    private val translationCache = object : LinkedHashMap<String, String>(128, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 256
    }

    suspend fun process(frame: Bitmap) {
        val coroutineContext = currentCoroutineContext()
        coroutineContext.ensureActive()
        val started = System.nanoTime()
        telemetry.update { copy(capture = "Active", lastError = null) }
        val width = frame.width; val height = frame.height
        val current = ByteArray(frame.byteCount)
        frame.copyPixelsToBuffer(ByteBuffer.wrap(current))
        val dirtyStart = System.nanoTime()
        val old = previousFrame
        val dirty = if (old == null || previousWidth != width || previousHeight != height) {
            listOf(Rect(0, 0, width, height))
        } else {
            detectChangedRegions(current, old, width, height)
        }
        previousFrame = current; previousWidth = width; previousHeight = height
        telemetry.stage("changeDetection", elapsedMs(dirtyStart))
        telemetry.update { copy(changeDetection = "Active; ${dirty.size} changed regions", framesProcessed = framesProcessed + 1) }
        if (dirty.isEmpty()) { telemetry.update { copy(endToEndMs = elapsedMs(started)) }; return }
        val roi = normalizeRegions(dirty, width, height)
        telemetry.update { copy(textDetection = "Processing ${roi.size} changed areas", recognition = "Running on-device ML Kit") }
        var recognitionNanos = 0L
        var translationNanos = 0L
        var reconstructionNanos = 0L
        val replacements = mutableListOf<TranslationLayer>()
        for (area in roi) {
            coroutineContext.ensureActive()
            val stale = visible.filterValues { Rect.intersects(it.bounds, area) }.keys.toList()
            stale.forEach { visible.remove(it) }
            val crop = Bitmap.createBitmap(frame, area.left, area.top, area.width(), area.height())
            try {
                val recognitionStart = System.nanoTime()
                val result = recognizer.process(InputImage.fromBitmap(crop, 0)).await()
                recognitionNanos += System.nanoTime() - recognitionStart
                for (block in result.textBlocks) {
                    coroutineContext.ensureActive()
                    val blockBox = block.boundingBox ?: continue
                    val global = Rect(blockBox).apply { offset(area.left, area.top); intersect(0, 0, width, height) }
                    if (global.isEmpty || block.text.isBlank()) continue
                    val key = "$source\u0000$target\u0000${block.text.trim()}"
                    val cachedTranslation = translationCache[key]
                    val translated = if (cachedTranslation != null) cachedTranslation else {
                        val translationStart = System.nanoTime()
                        try { translator.translate(source, target, block.text.trim()) { coroutineContext.ensureActive() }.also { translationCache[key] = it } }
                        catch (error: kotlinx.coroutines.CancellationException) { throw error }
                        catch (error: Exception) {
                            telemetry.update { copy(translation = "Unavailable", lastError = safeMessage(error)) }
                            continue
                        } finally { translationNanos += System.nanoTime() - translationStart }
                    }
                    if (translated.isBlank()) continue
                    telemetry.update {
                        copy(
                            translation = "Local ONNX model · ${translator.activeBackend}",
                            activeBackend = "Translation: ${translator.activeBackend}; Rust image kernels: CPU",
                            lastError = translator.initializationIssue ?: lastError
                        )
                    }
                    val reconstructionStart = System.nanoTime()
                    val reconstructed = reconstruct(frame, area, block, global)
                    reconstructionNanos += System.nanoTime() - reconstructionStart
                    reconstructed ?: continue
                    val (clean, imageBounds) = reconstructed
                    val layer = TranslationLayer(imageBounds, global, clean, translated)
                    visible["${global.left}:${global.top}:${global.right}:${global.bottom}:$key"] = layer
                    replacements += layer
                }
            } finally { crop.recycle() }
        }
        telemetry.stage("textDetection+recognition", recognitionNanos / 1_000_000)
        telemetry.stage("translation", translationNanos / 1_000_000)
        telemetry.stage("reconstruction", reconstructionNanos / 1_000_000)
        telemetry.update {
            copy(
                textDetection = "On-device ML Kit",
                recognition = "On-device ML Kit",
                layout = "${visible.size} retained text blocks",
                reconstruction = if (replacements.isEmpty()) "No translated masks" else "Local diffusion · ${replacements.size} regions",
                rendering = "Overlay update queued",
                regionsDetected = regionsDetected + replacements.size
            )
        }
        publish(visible.values.toList())
        telemetry.update { copy(endToEndMs = elapsedMs(started)) }
    }

    private fun detectChangedRegions(current: ByteArray, previous: ByteArray, width: Int, height: Int): List<Rect> {
        return try {
            val bounds = NativeImageOps.changedRegions(current, previous, width, height, 96, 18)
            bounds.asList().chunked(4).filter { it.size == 4 }.map { Rect(it[0], it[1], it[2], it[3]) }
        } catch (error: LinkageError) {
            telemetry.update { copy(activeBackend = "Kotlin CPU change-detection fallback; native library unavailable", lastError = "Native change detector unavailable; Kotlin fallback is active") }
            kotlinChangedRegions(current, previous, width, height, 96, 18)
        }
    }

    private fun kotlinChangedRegions(current: ByteArray, previous: ByteArray, width: Int, height: Int, tile: Int, threshold: Int): List<Rect> {
        val expectedSize = width.toLong() * height.toLong() * 4L
        if (width <= 0 || height <= 0 || expectedSize > Int.MAX_VALUE || current.size != expectedSize.toInt() || previous.size != current.size) return emptyList()
        val regions = mutableListOf<Rect>()
        val columns = (width + tile - 1) / tile
        val rows = (height + tile - 1) / tile
        for (tileY in 0 until rows) {
            var tileX = 0
            while (tileX < columns) {
                if (!tileChanged(current, previous, width, height, tileX, tileY, tile, threshold)) { tileX++; continue }
                val start = tileX++
                while (tileX < columns && tileChanged(current, previous, width, height, tileX, tileY, tile, threshold)) tileX++
                val next = Rect(start * tile, tileY * tile, min(tileX * tile, width), min((tileY + 1) * tile, height))
                val merged = regions.firstOrNull { it.left == next.left && it.right == next.right && it.bottom == next.top }
                if (merged != null) merged.bottom = next.bottom else regions += next
            }
        }
        return regions
    }

    private fun tileChanged(a: ByteArray, b: ByteArray, width: Int, height: Int, tileX: Int, tileY: Int, tile: Int, threshold: Int): Boolean {
        val x0 = tileX * tile; val y0 = tileY * tile
        val x1 = min(x0 + tile, width); val y1 = min(y0 + tile, height)
        var difference = 0L; var samples = 0L
        for (y in y0 until y1 step 2) for (x in x0 until x1 step 2) {
            val offset = (y * width + x) * 4
            for (channel in 0..2) {
                difference += kotlin.math.abs((a[offset + channel].toInt() and 0xff) - (b[offset + channel].toInt() and 0xff))
                samples++
            }
        }
        return samples > 0 && difference / samples > threshold
    }

    private fun reconstruct(frame: Bitmap, area: Rect, block: Text.TextBlock, blockBounds: Rect): Pair<Bitmap, Rect>? {
        val padding = max(20, min(blockBounds.height(), 48))
        val box = Rect(blockBounds).apply { inset(-padding, -padding); intersect(0, 0, frame.width, frame.height) }
        if (box.isEmpty) return null
        val extracted = Bitmap.createBitmap(frame, box.left, box.top, box.width(), box.height())
        val bitmap = extracted.copy(Bitmap.Config.ARGB_8888, true)
        extracted.recycle()
        val rgba = ByteArray(bitmap.byteCount)
        bitmap.copyPixelsToBuffer(ByteBuffer.wrap(rgba))
        val mask = ByteArray(box.width() * box.height())
        for (line in block.lines) {
            val lineBox = line.boundingBox ?: continue
            val global = Rect(lineBox).apply { offset(area.left, area.top); inset(-2, -2); intersect(box) }
            if (global.isEmpty) continue
            for (y in global.top - box.top until global.bottom - box.top) {
                for (x in global.left - box.left until global.right - box.left) mask[y * box.width() + x] = 1
            }
        }
        val ok = try { NativeImageOps.reconstruct(rgba, mask, bitmap.width, bitmap.height, bitmap.width * 4, 32) == 1L } catch (_: LinkageError) { false }
        if (ok) bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(rgba))
        else telemetry.update { copy(reconstruction = "Native reconstruction unavailable", lastError = "Could not reconstruct text background; source text left visible") }
        if (!ok) { bitmap.recycle(); return null }
        return bitmap to box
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
        } catch (error: LinkageError) {
            kotlinMergedRegions(expanded)
        } catch (error: IllegalStateException) {
            kotlinMergedRegions(expanded)
        }
        if (merged.size > 12) return listOf(Rect(0, 0, width, height))
        return merged
    }

    /** Kotlin parity of the native merge: first rect absorbs every rect it touches. */
    private fun kotlinMergedRegions(expanded: List<Rect>): List<Rect> {
        val pending = expanded.map { Rect(it) }.toMutableList()
        val merged = mutableListOf<Rect>()
        while (pending.isNotEmpty()) {
            val current = pending.removeAt(0)
            var changed: Boolean
            do {
                changed = false
                val iterator = pending.iterator()
                while (iterator.hasNext()) {
                    val next = iterator.next()
                    val touching = Rect(current).apply { inset(-24, -24) }
                    if (Rect.intersects(touching, next)) { current.union(next); iterator.remove(); changed = true }
                }
            } while (changed)
            merged += current
        }
        return merged
    }

    private fun safeMessage(error: Throwable): String = (error.message ?: error.javaClass.simpleName).take(180)
    private fun elapsedMs(start: Long) = ((System.nanoTime() - start) / 1_000_000).coerceAtLeast(0)

    override fun close() {
        latin.close(); chinese.close()
        visible.clear(); previousFrame = null; translationCache.clear()
    }
}
