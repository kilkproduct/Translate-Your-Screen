package com.translatescreen.pipeline

import org.junit.Assert.*
import org.junit.Test

class TextRegionTrackerTest {
    private fun at(x: Int, y: Int) = RegionBounds(x, y, x + 50, y + 20)
    @Test fun movedTextKeepsIdentity() {
        val tracker = TextRegionTracker()
        tracker.beginFrame(); val first = tracker.identify("你好", at(10, 100))
        tracker.beginFrame(); assertEquals(first, tracker.identify("你好", at(10, 60)))
    }
    @Test fun changedOrRepeatedTextHasDistinctIdentity() {
        val tracker = TextRegionTracker()
        tracker.beginFrame()
        val first = tracker.identify("你好", at(0, 0))
        assertNotEquals(first, tracker.identify("你好", at(10, 0)))
        tracker.beginFrame()
        assertNotEquals(first, tracker.identify("再见", at(0, 0)))
    }
    @Test fun retainedRegionCannotBeStolenByNewMatch() {
        val tracker = TextRegionTracker()
        tracker.beginFrame(); val first = tracker.identify("你好", at(0, 0))
        tracker.beginFrame()
        assertNotEquals(first, tracker.identify("你好", at(10, 0), setOf(first)))
    }
    @Test fun boundedTrackerEvictsOldestTrack() {
        val tracker = TextRegionTracker(capacity = 1)
        tracker.beginFrame(); val first = tracker.identify("你好", at(0, 0))
        tracker.beginFrame(); tracker.identify("再见", at(0, 0))
        tracker.beginFrame(); assertNotEquals(first, tracker.identify("你好", at(0, 0)))
    }
    @Test fun resetForNewScene() {
        val tracker = TextRegionTracker()
        tracker.beginFrame(); val first = tracker.identify("你好", at(0, 0))
        tracker.clear(); tracker.beginFrame()
        assertNotEquals(first, tracker.identify("你好", at(0, 0)))
    }
}
