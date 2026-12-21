package com.translatescreen.pipeline

import org.junit.Assert.*
import org.junit.Test

class SessionStateTest {
    @Test fun consentAndSessionLifecycle() {
        val path = listOf(SessionState.STOPPED, SessionState.REQUESTING_PERMISSION, SessionState.STARTING,
            SessionState.ACTIVE, SessionState.PAUSED, SessionState.ACTIVE, SessionState.STOPPING, SessionState.STOPPED)
        path.zipWithNext().forEach { (from, to) -> assertTrue("$from to $to", from.canTransitionTo(to)) }
    }
    @Test fun startupWithoutConsentCanReportError() {
        assertTrue(SessionState.STOPPED.canTransitionTo(SessionState.ERROR))
        assertTrue(SessionState.STARTING.canTransitionTo(SessionState.ERROR))
    }
    @Test fun preventsUnauthorizedDirectActivation() {
        assertFalse(SessionState.STOPPED.canTransitionTo(SessionState.ACTIVE))
        assertFalse(SessionState.REQUESTING_PERMISSION.canTransitionTo(SessionState.ACTIVE))
        assertTrue(SessionState.ERROR.canTransitionTo(SessionState.REQUESTING_PERMISSION))
    }
}
