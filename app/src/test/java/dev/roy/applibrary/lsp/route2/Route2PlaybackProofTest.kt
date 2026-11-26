package dev.roy.applibrary.lsp.route2

import org.junit.Assert.*
import org.junit.Test

class Route2PlaybackProofTest {
    @Test fun unknownOrIdenticalNativeEndpointsCannotArm() {
        assertNull(Route2PlaybackProof.of(Float.NaN, 1f))
        assertNull(Route2PlaybackProof.of(0f, Float.POSITIVE_INFINITY))
        assertNull(Route2PlaybackProof.of(0f, 0f))
        assertNull(Route2PlaybackProof.of(0.9999f, 1f))
    }

    @Test fun eitherControllerDirectionUsesTravelOneForCommit() {
        for ((a, b) in listOf(1f to 0f, 0f to 1f, 0.75f to 0.25f)) {
            val p = Route2PlaybackProof.of(a, b)!!
            assertTrue(p.committed(true, true, false, true, 1f, b, true))
            assertFalse(p.committed(true, true, false, true, 0f, b, true))
            assertFalse(p.committed(true, true, false, true, 1f, a, true))
        }
    }

    @Test fun successRequiresAllNativeAndVisualEvidence() {
        val p = Route2PlaybackProof.of(1f, 0f)!!
        assertFalse(p.committed(false, true, false, true, 1f, 0f, true))
        assertFalse(p.committed(true, false, false, true, 1f, 0f, true))
        assertFalse(p.committed(true, true, true, true, 1f, 0f, true))
        assertFalse(p.committed(true, true, false, false, 1f, 0f, true))
        assertFalse(p.committed(true, true, false, true, 1f, 0f, false))
    }

    @Test fun hostOwnsCancellationOnceNativeStateStartIsDispatched() {
        val p = Route2PlaybackProof.of(1f, 0f)!!
        assertTrue(p.mayResetOnInterruption(false, false))
        assertFalse(p.mayResetOnInterruption(true, false))
        assertFalse(p.mayResetOnInterruption(true, true))
        assertFalse(p.mayResetOnInterruption(false, true))
    }

    @Test fun visualRewindIsNotStateRollback() {
        val p = Route2PlaybackProof.of(1f, 0f)!!
        assertTrue(p.cancelled(true, true, true, true, 0f, 1f, true))
        assertFalse(p.cancelled(false, true, true, true, 0f, 1f, true)) // published target state
        assertFalse(p.cancelled(true, true, false, true, 0f, 1f, true)) // native success/end, not cancel
        assertFalse(p.cancelled(true, true, true, false, 0f, 1f, true))
        assertFalse(p.cancelled(true, true, true, true, 0f, 1f, false)) // visible surface still displaced
        assertFalse(p.cancelled(true, true, true, true, 1f, 0f, true))
    }
}
