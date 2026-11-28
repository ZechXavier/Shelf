package dev.roy.shelf.route3lab

import org.junit.Assert.*
import org.junit.Test

class LabRequestGateTest {
    private val nonce = "2071bda1-c509-44ac-a1e9-10d6c9dec024"
    private val other = "2071bda1-c509-44ac-a1e9-10d6c9dec025"

    @Test fun aMatchingFreshRequestIsAcceptedOncePerProcess() {
        val gate = LabRequestGate()
        assertTrue(gate.claim(1000, 1000, nonce, nonce))
        assertFalse(gate.claim(1001, 1000, nonce, nonce))
        assertFalse(gate.claim(1002, 999, other, other))
        assertTrue(gate.claim(1002, 1002, other, other))
    }

    @Test fun unmatchedIntentsDoNotConsumeTheRealRequest() {
        val gate = LabRequestGate()
        assertFalse(gate.claim(1001, 1000, nonce, null))
        assertFalse(gate.claim(1001, 1000, null, nonce))
        assertFalse(gate.claim(1001, 1000, nonce, other))
        assertFalse(gate.claim(1001, 1000, "short", "short"))
        assertTrue(gate.claim(1001, 1000, nonce, nonce))
    }

    @Test fun invalidClockAndExpiryFailClosedAtTheExactBoundary() {
        val gate = LabRequestGate()
        assertFalse(gate.claim(-1, 1, nonce, nonce))
        assertFalse(gate.claim(1, 0, nonce, nonce))
        assertFalse(gate.claim(999, 1000, nonce, nonce))
        assertFalse(gate.claim(7000, 1000, nonce, nonce))
        assertTrue(gate.claim(6999, 1000, nonce, nonce))
        assertFalse(LabRequest.fresh(Long.MAX_VALUE, 1))
    }
}
