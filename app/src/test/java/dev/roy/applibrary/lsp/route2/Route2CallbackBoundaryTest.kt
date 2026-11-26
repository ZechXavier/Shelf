package dev.roy.applibrary.lsp.route2

import org.junit.Assert.*
import org.junit.Test

class Route2CallbackBoundaryTest {
    @Test fun adapterFailureBeforeClaimPassesOriginalExactlyOnce() {
        val calls = mutableListOf<Boolean>()
        val failures = mutableListOf<Boolean>()
        val handled = Route2CallbackBoundary.dispatch(false, { calls += it; false },
            { error("OEM metadata changed") }, { _, claimed -> failures += claimed })
        assertFalse(handled)
        assertEquals(listOf(false), calls)
        assertEquals(listOf(false), failures)
    }

    @Test fun failureAfterSyntheticCancelNeverReplaysRealMove() {
        val calls = mutableListOf<Boolean>()
        val failures = mutableListOf<Boolean>()
        val handled = Route2CallbackBoundary.dispatch(false, { calls += it; false },
            { cancel -> cancel(); error("window disposed") }, { _, claimed -> failures += claimed })
        assertTrue(handled)
        assertEquals(listOf(true), calls)
        assertEquals(listOf(true), failures)
    }

    @Test fun originalCancelFailureIsNotSwallowedOrClassifiedAsShelfFailure() {
        val original = IllegalStateException("native dispatch")
        val calls = mutableListOf<Boolean>()
        try {
            Route2CallbackBoundary.dispatch(false, { calls += it; throw original },
                { cancel -> runCatching { cancel() }; true }, { _, _ -> fail("wrong owner") })
            fail("expected OEM exception")
        } catch (failure: IllegalStateException) {
            assertSame(original, failure)
        }
        assertEquals(listOf(true), calls)
    }

    @Test fun doubleCancelNeverExecutesNativeTwice() {
        val calls = mutableListOf<Boolean>()
        var quarantined = 0
        assertTrue(Route2CallbackBoundary.dispatch(false, { calls += it; false },
            { cancel -> cancel(); cancel(); false }, { _, _ -> quarantined++ }))
        assertEquals(listOf(true), calls)
        assertEquals(1, quarantined)
    }

    @Test fun lateAdapterFailureCannotForwardPreviouslyClaimedUp() {
        assertTrue(Route2CallbackBoundary.dispatch(true, { fail("claim belongs to Shelf"); false },
            { error("lost content on up") }, { _, claimed -> assertTrue(claimed) }))
    }

    @Test fun lifecycleRecoveryAndLoggerFailureNeverThrowIntoNative() {
        val trace = mutableListOf<String>()
        Route2CallbackBoundary.sideEffect({ trace += "logged"; error("logger unavailable") }) {
            trace += "release"
            throw NoSuchMethodError("OEM changed")
        }
        trace += "native pause"
        assertEquals(listOf("release", "logged", "native pause"), trace)
    }

    @Test fun onlyExactOldStreamCanDrainAndFreshDownAlwaysWins() {
        val old = Route2CallbackBoundary.Stream(101, 3, 7)
        assertTrue(Route2CallbackBoundary.drains(old, old.copy(), false))
        assertFalse(Route2CallbackBoundary.drains(old, old, true))
        assertFalse(Route2CallbackBoundary.drains(old, old.copy(downTime = 102), false))
        assertFalse(Route2CallbackBoundary.drains(old, old.copy(deviceId = 4), false))
        assertFalse(Route2CallbackBoundary.drains(old, old.copy(source = 8), false))
        assertFalse(Route2CallbackBoundary.drains(null, old, false))
        assertTrue(Route2CallbackBoundary.supersedes(old, old.copy(downTime = 102), true))
        assertFalse(Route2CallbackBoundary.supersedes(old, old.copy(deviceId = 4), true))
        assertFalse(Route2CallbackBoundary.supersedes(old, old.copy(source = 8), true))
    }
}
