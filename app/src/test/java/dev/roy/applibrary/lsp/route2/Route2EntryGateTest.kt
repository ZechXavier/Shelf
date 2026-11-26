package dev.roy.applibrary.lsp.route2

import org.junit.Assert.*
import org.junit.Test

class Route2EntryGateTest {
    private class Host : Route2Host {
        override val currentSurface = NativeSurface(Any(), Any(), Any())
        var prepared = 0
        override fun prepare(token: TransitionToken, origin: EntryOrigin) { prepared++ }
        override fun preview(token: TransitionToken, progress: Float) = error("unexpected preview")
        override fun commit(token: TransitionToken) = error("unexpected commit")
        override fun cancel(token: TransitionToken) = Unit
        override fun release(token: TransitionToken, reason: ReleaseReason) = Unit
    }
    private val host = Host()
    private val coordinator = Route2Coordinator(host, host.currentSurface)
    private val gate = Route2EntryGate(coordinator)
    private val capable = Route2Capabilities(true, NativeContentSlot(false,true,2,true,true), true,true,true)

    @Test fun ordinaryDrawerNeverProbesOrAcquiresShelf() {
        assertSame(Route2EntryGate.Result.NativePassThrough, gate.tryPrepare(EntryOrigin.NativeDrawer) { error("probed") })
        assertEquals(0, host.prepared)
    }
    @Test fun missingLifecycleDoesNotWriteTheHost() {
        val result = gate.tryPrepare(EntryOrigin.Library) { capable.copy(allAppsLifecycleSupported = false) }
        assertEquals(Route2EntryGate.Result.MissingCapabilities(setOf(Route2Capabilities.Missing.AllAppsLifecycle)), result)
        assertEquals(0, host.prepared)
    }
    @Test fun probeFailureLeavesNativeInputUntouched() {
        assertSame(Route2EntryGate.Result.Unavailable, gate.tryPrepare(EntryOrigin.Library) { error("probe failed") })
        assertEquals(0, host.prepared)
    }
    @Test fun verifiedLibraryOnlyPreparesAndWaitsForCallback() {
        val result = gate.tryPrepare(EntryOrigin.Library) { capable } as Route2EntryGate.Result.Preparing
        assertSame(result.token, coordinator.currentToken)
        assertEquals(Route2Coordinator.Phase.Preparing, coordinator.phase)
        assertEquals(1, host.prepared)
    }
}
