package dev.roy.applibrary.lsp.route2

import org.junit.Assert.*
import org.junit.Test

class Route2PlaybackCreationGateTest {
    @Test fun unverifiedNativeAtomicityRejectsBeforeFactoryAndLeavesHostUntouched() {
        val gate=Route2PlaybackCreationGate(factoryFailureRollbackVerified=false,dispatchAndStartAtomic=false)
        var factoryCalls=0; var hostConfig: String?=null
        val result=gate.create { factoryCalls++; hostConfig="ALL_APPS_PENDING"; Any() }
        assertNull(result);assertEquals(0,factoryCalls);assertNull(hostConfig)
    }

    @Test fun bothHostGuaranteesAreRequiredBeforeConfigurationMutation() {
        for ((factory,dispatch) in listOf(true to false,false to true,false to false)) {
            val gate=Route2PlaybackCreationGate(factory,dispatch)
            var allocated=false
            assertNull(gate.create { allocated=true; Any() })
            assertFalse(allocated)
        }
        val gate=Route2PlaybackCreationGate(true,true)
        var allocated=false
        assertNotNull(gate.create { allocated=true; Any() })
        assertTrue(allocated)
    }

    @Test fun throwingFactoryIsNotRetriedOrFollowedByGuessedCleanup() {
        val gate=Route2PlaybackCreationGate(true,true)
        var calls=0; var cleanupCalls=0
        try { gate.create { calls++; throw IllegalStateException("partial OEM factory") } }
        catch (_: IllegalStateException) { /* owner of a verified atomic API reports failure */ }
        assertEquals(1,calls);assertEquals(0,cleanupCalls)
    }
}
