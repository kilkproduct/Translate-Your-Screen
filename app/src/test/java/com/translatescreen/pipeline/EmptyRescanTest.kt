package com.translatescreen.pipeline

import org.junit.Assert.*
import org.junit.Test

class EmptyRescanTest {
    @Test fun retriesEmptyStaticScreenAtBoundedIntervals() {
        val retry = EmptyRescan(2500)
        assertFalse(retry.shouldRescan(100, changed = true, pending = false, visible = false))
        assertFalse(retry.shouldRescan(2599, changed = false, pending = false, visible = false))
        assertTrue(retry.shouldRescan(2600, changed = false, pending = false, visible = false))
        assertFalse(retry.shouldRescan(2601, changed = false, pending = false, visible = false))
        assertFalse(retry.shouldRescan(5100, changed = false, pending = true, visible = false))
        assertFalse(retry.shouldRescan(5100, changed = false, pending = false, visible = true))
        assertTrue(retry.shouldRescan(5100, changed = false, pending = false, visible = false))
        retry.reset()
        assertTrue(retry.shouldRescan(5101, changed = false, pending = false, visible = false))
    }
}
