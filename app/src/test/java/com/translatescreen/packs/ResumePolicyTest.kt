package com.translatescreen.packs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Decision-table tests for resumable downloads. Each case names the break it
 * catches: an off-by-one Range header, a Content-Range parse that accepts
 * garbage, or (the dangerous one) appending a response whose start offset
 * does not match the bytes already on disk, which would silently corrupt the
 * archive the SHA-256 check later trusts.
 */
class ResumePolicyTest {

    @Test
    fun rangeHeaderIsAbsentForFreshDownloadsAndExactForResumes() {
        // Break caught: an off-by-one offset ("bytes=122-" for 123 bytes on
        // disk) would splice the stream and corrupt every resumed archive.
        assertNull(ResumePolicy.rangeHeader(0))
        assertEquals("bytes=1-", ResumePolicy.rangeHeader(1))
        assertEquals("bytes=155721839-", ResumePolicy.rangeHeader(155721839L))
    }

    @Test
    fun contentRangeStartAcceptsValidFormsAndRejectsGarbage() {
        assertEquals(400L, ResumePolicy.contentRangeStart("bytes 400-799/155721839"))
        assertEquals(400L, ResumePolicy.contentRangeStart("bytes 400-799/*"))
        assertEquals(0L, ResumePolicy.contentRangeStart("bytes 0-99/100"))
        assertNull(ResumePolicy.contentRangeStart(null))
        assertNull(ResumePolicy.contentRangeStart(""))
        assertNull(ResumePolicy.contentRangeStart("bytes x-y/z"))
        assertNull(ResumePolicy.contentRangeStart("items 400-799/1000"))
        assertNull(ResumePolicy.contentRangeStart("bytes 400-799"))
        // end before start is malformed, not a valid zero-length range
        assertNull(ResumePolicy.contentRangeStart("bytes 799-400/1000"))
    }

    @Test
    fun matchingRangeAppendsAndMismatchedRangeRestarts() {
        assertEquals(ResumePolicy.Plan.Append(400), ResumePolicy.plan(206, 400, 400))
        // Break caught: a 206 whose Content-Range does not start at our
        // offset is a slice of the body, not a full replacement — writing it
        // from zero would trip the "size differs" guard, and appending it
        // would corrupt the file. The only safe response is to fail the
        // attempt (the caller retries, eventually restarting clean).
        val mismatchedAtZero = ResumePolicy.plan(206, 400, 0)
        assertTrue("expected failure, got $mismatchedAtZero", mismatchedAtZero is ResumePolicy.Plan.Fail)
        val mismatchedMidFile = ResumePolicy.plan(206, 400, 512)
        assertTrue("expected failure, got $mismatchedMidFile", mismatchedMidFile is ResumePolicy.Plan.Fail)
    }

    @Test
    fun ignoredRangeHeaderRestartsFromZero() {
        // Break caught: a server that ignores Range answers 200 with the full
        // body; appending that body to the partial would double the prefix.
        assertEquals(ResumePolicy.Plan.WriteFromStart(0), ResumePolicy.plan(200, 400, null))
        assertEquals(ResumePolicy.Plan.WriteFromStart(0), ResumePolicy.plan(200, 400, 400))
    }

    @Test
    fun unsatisfiableRangeRestartsAndOddResponsesFail() {
        // A partial larger than the resource (stale cache) answers 416.
        assertEquals(ResumePolicy.Plan.WriteFromStart(0), ResumePolicy.plan(416, 400, null))
        // A fresh file must never consume a non-zero unsolicited range.
        val unsolicited = ResumePolicy.plan(206, 0, 500)
        assertTrue("expected failure, got $unsolicited", unsolicited is ResumePolicy.Plan.Fail)
        assertEquals(ResumePolicy.Plan.WriteFromStart(0), ResumePolicy.plan(206, 0, 0))
        for (status in listOf(404, 403, 302, 100)) {
            val plan = ResumePolicy.plan(status, 0, null)
            assertTrue("HTTP $status must fail, got $plan", plan is ResumePolicy.Plan.Fail)
        }
    }
}
