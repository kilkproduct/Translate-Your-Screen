package com.translatescreen.capture

import org.junit.Assert.*
import org.junit.Test

class FrameChangeGuardTest {
    @Test fun onlySettledLargeChangesInvalidate() {
        val guard = FrameChangeGuard(1200)
        guard.reset(IntArray(100))
        assertFalse(guard.hasChanged(IntArray(100) { if (it < 10) 0xffffff else 0 }, 0))
        assertFalse(guard.hasChanged(IntArray(100) { 0xffffff }, 100))
        assertFalse(guard.hasChanged(IntArray(100) { 0xffffff }, 1299))
        assertTrue(guard.hasChanged(IntArray(100) { 0xffffff }, 1300))
    }
    @Test fun animatedOrTransientChangesDoNotContinuouslyCancelWork() {
        val guard = FrameChangeGuard(1200)
        guard.reset(IntArray(100))
        assertFalse(guard.hasChanged(IntArray(100) { 0xffffff }, 0))
        assertFalse(guard.hasChanged(IntArray(100) { 0xff0000 }, 600))
        assertFalse(guard.hasChanged(IntArray(100) { 0xffffff }, 1300))
        assertFalse(guard.hasChanged(IntArray(100), 2000))
        assertFalse(guard.hasChanged(IntArray(100) { 0xffffff }, 2100))
        guard.reset(null)
        assertFalse(guard.hasChanged(IntArray(100) { 0xffffff }, 5000))
    }
}
