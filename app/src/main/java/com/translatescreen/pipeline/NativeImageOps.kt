package com.translatescreen.pipeline

import androidx.annotation.Keep

@Keep
internal object NativeImageOps {
    init { System.loadLibrary("tys_core") }
    @Keep external fun changedRegions(currentRgba: ByteArray, previousRgba: ByteArray, width: Int, height: Int, tileSize: Int, threshold: Int): IntArray
    /** Mutates RGBA in place. Returns 1 on success; 0 if inputs are rejected. */
    @Keep external fun reconstruct(rgba: ByteArray, mask: ByteArray, width: Int, height: Int, stride: Int, iterations: Int): Long
    /** Flat [l,t,r,b] rectangles merged when they intersect within `gap` pixels. Order is preserved. */
    @Keep external fun mergeRegions(rects: IntArray, gap: Int): IntArray
}
