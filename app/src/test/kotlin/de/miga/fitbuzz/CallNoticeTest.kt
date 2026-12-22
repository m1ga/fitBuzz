package de.miga.fitbuzz

import org.junit.Assert.assertEquals
import org.junit.Test

class CallNoticeTest {
    private fun notice(
        isCall: Boolean = true, callType: Int = 0, fullScreen: Boolean = false,
        running: Boolean = true, timer: Boolean = false, actions: Int = 0,
    ) = CallNotice.of(isCall, callType, fullScreen, running, timer, actions)

    @Test fun callStyleDecides() {
        assertEquals(CallNotice.RINGING, notice(callType = 1))
        assertEquals(CallNotice.NOT_RINGING, notice(callType = 2, fullScreen = true, actions = 2))
    }

    @Test fun withoutCallStyle() {
        assertEquals(CallNotice.RINGING, notice(fullScreen = true))
        assertEquals(CallNotice.RINGING, notice(actions = 2))
        assertEquals(CallNotice.NOT_RINGING, notice(actions = 1))
        assertEquals(CallNotice.NOT_RINGING, notice(actions = 2, timer = true))
    }

    @Test fun messagesAndMissedCallsAreNoCall() {
        assertEquals(CallNotice.NONE, notice(isCall = false, running = false, actions = 2))
        assertEquals(CallNotice.NONE, notice(running = false, actions = 2))
    }
}
