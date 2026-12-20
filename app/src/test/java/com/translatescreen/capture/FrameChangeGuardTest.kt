package com.translatescreen.capture

import org.junit.Assert.*
import org.junit.Test

class FrameChangeGuardTest {
    @Test fun onlySustainedLargeChangesInvalidate() {
        val guard = FrameChangeGuard()
        guard.reset(IntArray(100))
        assertFalse(guard.hasChanged(IntArray(100) { if (it < 10) 0xffffff else 0 }))
        assertFalse(guard.hasChanged(IntArray(100) { 0xffffff }))
        assertTrue(guard.hasChanged(IntArray(100) { 0xffffff }))
    }

    @Test fun resetAndTransientChange() {
        val guard = FrameChangeGuard()
        guard.reset(IntArray(4))
        assertFalse(guard.hasChanged(IntArray(4) { 0xffffff }))
        assertFalse(guard.hasChanged(IntArray(4)))
        assertFalse(guard.hasChanged(IntArray(4) { 0xffffff }))
        guard.reset(null)
        assertFalse(guard.hasChanged(IntArray(4) { 0xffffff }))
    }
}
