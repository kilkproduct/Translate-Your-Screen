package com.translatescreen.pipeline

/** State of the user-authorized projection session; process death resets to STOPPED. */
enum class SessionState {
    STOPPED, REQUESTING_PERMISSION, STARTING, ACTIVE, PAUSED, STOPPING, ERROR;

    fun canTransitionTo(next: SessionState): Boolean = next == this || when (this) {
        STOPPED -> next == REQUESTING_PERMISSION || next == STARTING || next == ERROR
        REQUESTING_PERMISSION -> next == STARTING || next == STOPPED || next == ERROR
        STARTING -> next == ACTIVE || next == STOPPING || next == ERROR
        ACTIVE -> next == PAUSED || next == STOPPING || next == ERROR
        PAUSED -> next == ACTIVE || next == STOPPING || next == ERROR
        STOPPING -> next == STOPPED || next == ERROR
        ERROR -> next == REQUESTING_PERMISSION || next == STARTING || next == STOPPED
    }
}
