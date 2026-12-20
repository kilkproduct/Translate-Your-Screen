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

    @Test fun ignoredFinishWithoutActiveStage() {
        val history = DiagnosticHistory()
        history.reset(0)
        history.finish(DiagnosticOutcome.FAILED, 50)
        assertTrue(history.snapshot().isEmpty())
    }
}
