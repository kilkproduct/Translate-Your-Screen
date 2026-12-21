package com.translatescreen.pipeline

/** Compare pixels in the text itself rather than invalidating on nearby animation. */
internal object RegionChange {
    fun hasChanged(current: ByteArray, previous: ByteArray, width: Int, height: Int, left: Int, top: Int, right: Int, bottom: Int): Boolean {
        if (width <= 0 || height <= 0 || current.size != previous.size || width.toLong() * height * 4 > current.size) return true
        val x0 = left.coerceIn(0, width); val x1 = right.coerceIn(0, width)
        val y0 = top.coerceIn(0, height); val y1 = bottom.coerceIn(0, height)
        if (x0 >= x1 || y0 >= y1) return true
        val sx = ((x1 - x0) / 16).coerceAtLeast(1); val sy = ((y1 - y0) / 8).coerceAtLeast(1)
        var count = 0; var different = 0
        for (y in y0 until y1 step sy) for (x in x0 until x1 step sx) {
            val i = (y * width + x) * 4
            val delta = (0..2).sumOf { kotlin.math.abs((current[i + it].toInt() and 255) - (previous[i + it].toInt() and 255)) }
            if (delta > 105) different++
            count++
        }
        return different * 100 >= count * 20
    }
}
