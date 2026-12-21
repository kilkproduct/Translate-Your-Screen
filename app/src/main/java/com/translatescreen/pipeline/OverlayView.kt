package com.translatescreen.pipeline

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import kotlin.math.max
import kotlin.math.min

internal class OverlayView(context: Context, private val telemetry: PipelineTelemetry) : View(context) {
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    @Volatile private var layers: List<TranslationLayer> = emptyList()

    fun update(next: List<TranslationLayer>) {
        val old = layers
        layers = next
        val retained = next.map { it.cleanBackground }.toSet()
        old.map { it.cleanBackground }.filterNot { it in retained }.filterNot { it.isRecycled }.forEach { it.recycle() }
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        val started = System.nanoTime()
        super.onDraw(canvas)
        // Capture coordinates are screen-relative; overlay origin may be inset.
        val origin = IntArray(2)
        getLocationOnScreen(origin)
        canvas.save()
        canvas.translate(-origin[0].toFloat(), -origin[1].toFloat())
        for (layer in layers) {
            if (layer.cleanBackground.isRecycled) continue
            val rect = RectF(layer.bounds)
            canvas.drawBitmap(layer.cleanBackground, null, rect, bitmapPaint)
            drawTranslation(canvas, layer.translatedText, layer.textBounds)
        }
        canvas.restore()
        telemetry.onOverlayDrawn()
        telemetry.stage("overlayDraw", (System.nanoTime() - started).coerceAtLeast(0) / 1_000_000)
        telemetry.update { copy(
            rendering = if (isHardwareAccelerated) "Hardware-accelerated Android Canvas overlay" else "Software Canvas overlay",
            overlayOriginX = origin[0], overlayOriginY = origin[1], overlayWidth = width, overlayHeight = height,
        ) }
    }

    private fun drawTranslation(canvas: Canvas, text: String, bounds: Rect) {
        if (bounds.width() < 4 || bounds.height() < 4) return
        val centerColor = runCatching {
            val source = layers.firstOrNull { it.textBounds == bounds }
            if (source == null) Color.WHITE else {
                val x = ((bounds.centerX() - source.bounds.left).coerceIn(0, source.cleanBackground.width - 1))
                val y = ((bounds.centerY() - source.bounds.top).coerceIn(0, source.cleanBackground.height - 1))
                source.cleanBackground.getPixel(x, y)
            }
        }.getOrDefault(Color.WHITE)
        val luminance = (.2126 * Color.red(centerColor) + .7152 * Color.green(centerColor) + .0722 * Color.blue(centerColor)) / 255.0
        textPaint.color = if (luminance > .48) Color.rgb(18, 18, 18) else Color.WHITE
        textPaint.textSize = min(32f * resources.displayMetrics.density, max(10f * resources.displayMetrics.density, bounds.height() * .78f))
        val horizontalPad = max(2, (bounds.width() * .04f).toInt())
        var layout = makeLayout(text, (bounds.width() - horizontalPad * 2).coerceAtLeast(1))
        val minimum = 9f * resources.displayMetrics.density
        while ((layout.height > bounds.height() * 1.25f || layout.lineCount > 3) && textPaint.textSize > minimum) {
            textPaint.textSize -= resources.displayMetrics.density
            layout = makeLayout(text, (bounds.width() - horizontalPad * 2).coerceAtLeast(1))
        }
        val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        // Dark text gets a light scrim; light text gets a dark scrim, so the
        // contrast target holds over any reconstructed background.
        scrimPaint.color = if (luminance > .48) Color.argb(217, 245, 247, 247) else Color.argb(230, 12, 14, 14)
        val scrimPadH = (10f * resources.displayMetrics.density)
        val scrimPadV = (5f * resources.displayMetrics.density)
        val scrim = RectF(
            bounds.left + bounds.width() / 2f - layout.width / 2f - scrimPadH,
            bounds.top + (bounds.height() - layout.height) / 2f - scrimPadV,
            bounds.left + bounds.width() / 2f + layout.width / 2f + scrimPadH,
            bounds.top + (bounds.height() - layout.height) / 2f + layout.height + scrimPadV,
        )
        val save = canvas.save()
        canvas.clipRect(bounds)
        canvas.drawRoundRect(scrim, 6f * resources.displayMetrics.density, 6f * resources.displayMetrics.density, scrimPaint)
        canvas.translate(bounds.left + (bounds.width() - layout.width) / 2f, bounds.top + (bounds.height() - layout.height) / 2f)
        layout.draw(canvas)
        canvas.restoreToCount(save)
    }

    private fun makeLayout(text: String, width: Int): StaticLayout = StaticLayout.Builder.obtain(text, 0, text.length, textPaint, width)
        .setAlignment(Layout.Alignment.ALIGN_CENTER)
        .setIncludePad(false)
        .setMaxLines(3)
        .build()
}
