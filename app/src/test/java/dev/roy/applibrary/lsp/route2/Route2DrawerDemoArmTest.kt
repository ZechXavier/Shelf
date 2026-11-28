package dev.roy.applibrary.lsp.route2

import org.junit.Assert.*
import org.junit.Test

class Route2DrawerDemoArmTest {
    @Test fun persistedEnabledPreferenceDoesNotArmANewProcess() {
        val gate = Route2DrawerDemoArm(Route2DrawerDemoArm.Snapshot(true, 8))
        assertNull(gate.take())
        gate.update(Route2DrawerDemoArm.Snapshot(true, 8))
        assertNull(gate.take())
    }

    @Test fun explicitFreshInvitationCanBeTakenOnlyOnce() {
        val gate = Route2DrawerDemoArm(Route2DrawerDemoArm.Snapshot(false, 8))
        val armed = Route2DrawerDemoArm.Snapshot(true, 9)
        gate.update(armed)
        val ticket = requireNotNull(gate.take())
        assertTrue(gate.permits(ticket, armed))
        assertNull(gate.take())
        gate.update(armed)
        assertNull(gate.take())
    }

    @Test fun remoteCloseRevokesBeforeTheUiListenerHasRun() {
        val gate = Route2DrawerDemoArm(Route2DrawerDemoArm.Snapshot(false, 4))
        gate.update(Route2DrawerDemoArm.Snapshot(true, 5))
        val ticket = requireNotNull(gate.take())
        // The authorization closure re-reads prefs during an in-flight original dispatch.
        assertFalse(gate.permits(ticket, Route2DrawerDemoArm.Snapshot(false, 5)))
        gate.update(Route2DrawerDemoArm.Snapshot(false, 5))
        assertFalse(gate.permits(ticket, Route2DrawerDemoArm.Snapshot(true, 5)))
    }

    @Test fun windowRetirementAndReplacementInvitationRejectOldTicket() {
        val gate = Route2DrawerDemoArm(Route2DrawerDemoArm.Snapshot(false, 2))
        val first = Route2DrawerDemoArm.Snapshot(true, 3)
        gate.update(first)
        val old = requireNotNull(gate.take())
        gate.retire()
        assertFalse(gate.permits(old, first))
        assertNull(gate.take())
        val next = Route2DrawerDemoArm.Snapshot(true, 4)
        gate.update(next)
        val replacement = requireNotNull(gate.take())
        assertFalse(gate.permits(old, next))
        assertTrue(gate.permits(replacement, next))
    }
}
