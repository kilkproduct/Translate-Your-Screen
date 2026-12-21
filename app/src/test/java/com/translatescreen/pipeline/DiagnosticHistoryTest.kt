package com.translatescreen.pipeline

import org.junit.Assert.*
import org.junit.Test

class DiagnosticHistoryTest {
    @Test fun recordsRelativeTimesAndOngoingStage() {
        val history = DiagnosticHistory(4)
        history.reset(1000)
        history.begin(DiagnosticStep.OCR, 1200)
        assertEquals(DiagnosticStep.OCR, history.currentStep())
        assertEquals(300L, history.currentElapsedMs(1500)!!)
        history.finish(DiagnosticOutcome.COMPLETED, 1600)
        assertNull(history.currentStep())
        assertEquals(600L, history.snapshot().last().atMs)
        assertEquals(400L, history.snapshot().last().elapsedMs!!)
    }

    @Test fun boundedAndReset() {
        val history = DiagnosticHistory(2)
        history.reset(10)
        history.begin(DiagnosticStep.FRAME, 11)
        history.finish(DiagnosticOutcome.COMPLETED, 12)
        history.begin(DiagnosticStep.OCR, 13)
        assertEquals(2, history.snapshot().size)
        assertEquals(DiagnosticOutcome.COMPLETED, history.snapshot().first().outcome)
        history.reset(20)
        assertTrue(history.snapshot().isEmpty())
        assertNull(history.currentStep())
    }

    @Test fun recordsFailureCategoryWithoutExceptionText() {
        val history = DiagnosticHistory()
        history.reset(0)
        history.begin(DiagnosticStep.INFERENCE, 10)
        history.finish(DiagnosticOutcome.FAILED, 20, DiagnosticFailure.NATIVE_LINK)
        assertEquals(DiagnosticFailure.NATIVE_LINK, history.snapshot().last().failure)
        assertEquals(10L, history.snapshot().last().elapsedMs!!)
    }

    @Test fun failuresSurviveNormalEventEvictionAndReset() {
        val history = DiagnosticHistory(2)
        history.reset(0)
        history.begin(DiagnosticStep.OCR, 1)
        history.finish(DiagnosticOutcome.FAILED, 2, DiagnosticFailure.CANCELLED)
        history.begin(DiagnosticStep.FRAME, 3)
        history.finish(DiagnosticOutcome.COMPLETED, 4)
        assertEquals(1, history.failureSnapshot().size)
        assertEquals(DiagnosticFailure.CANCELLED, history.failureSnapshot().single().failure)
        assertEquals(1L, history.totalsSnapshot()[DiagnosticStep.OCR]!!.cancelled)
        assertEquals(1L, history.totalsSnapshot()[DiagnosticStep.FRAME]!!.completed)
        history.reset(10)
        assertTrue(history.failureSnapshot().isEmpty())
    }

    @Test fun nestedAndOverlappingStepsHaveIndependentDurations() {
        val history = DiagnosticHistory()
        history.reset(0)
        history.begin(DiagnosticStep.FRAME, 10)
        history.begin(DiagnosticStep.OCR, 20)
        history.begin(DiagnosticStep.FRAME_CONVERSION, 30)
        history.finish(DiagnosticStep.OCR, DiagnosticOutcome.COMPLETED, 60)
        history.finish(DiagnosticStep.FRAME_CONVERSION, DiagnosticOutcome.COMPLETED, 70)
        history.finish(DiagnosticStep.FRAME, DiagnosticOutcome.COMPLETED, 100)
        val completed = history.snapshot().filter { it.outcome == DiagnosticOutcome.COMPLETED }
        assertEquals(listOf(40L, 40L, 90L), completed.map { it.elapsedMs })
        assertNull(history.currentStep())
    }

    @Test fun ignoredFinishWithoutActiveStage() {
        val history = DiagnosticHistory()
        history.reset(0)
        history.finish(DiagnosticOutcome.FAILED, 50)
        assertTrue(history.snapshot().isEmpty())
    }
}
