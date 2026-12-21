package com.translatescreen.pipeline

import org.junit.Assert.*
import org.junit.Test

class RegionChangeTest {
    @Test fun ignoresAnimationOutsideTextButDetectsTextChanges() {
        val before = ByteArray(16 * 16 * 4)
        val after = before.copyOf()
        for (y in 0 until 4) for (x in 0 until 4) after[(y * 16 + x) * 4] = 127
        assertFalse(RegionChange.hasChanged(after, before, 16, 16, 8, 8, 16, 16))
        assertTrue(RegionChange.hasChanged(after, before, 16, 16, 0, 0, 4, 4))
    }
    @Test fun badGeometryIsConservativelyChanged() {
        assertTrue(RegionChange.hasChanged(ByteArray(4), ByteArray(4), 16, 16, 0, 0, 1, 1))
        assertTrue(RegionChange.hasChanged(ByteArray(4), ByteArray(4), 1, 1, 1, 1, 1, 1))
    }
}
