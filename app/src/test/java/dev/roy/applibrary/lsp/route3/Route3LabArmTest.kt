package dev.roy.applibrary.lsp.route3

import org.junit.Assert.*
import org.junit.Test

class Route3LabArmTest {
    private val action = Any()
    private val process = Any()
    private val home = Route3LabArm.Target(process, Any(), 0)
    private val previous = Route3LabArm.Target(Any(), Any(), 0)

    private fun observed(action: Any = this.action, before: Route3LabArm.Target = previous,
                         after: Route3LabArm.Target = home, resumed: Route3LabArm.Target = home,
                         presented: Route3LabArm.Target = home, first: Long = 90L, last: Long = 91L) =
        Route3LabArm.Observation(action, before, after, resumed, presented, first, last)

    @Test fun freshMatchingHomeArmsOnlyOnceAndOnlyForItsWindow() {
        val arm = Route3LabArm(home, action)
        val permit = requireNotNull(arm.verify(observed()))
        assertNull(arm.verify(observed()))
        assertFalse(permit.usable(home.window, 0))
        repeat(2) { assertTrue(permit.availableFor(home.window, 0)) }
        assertFalse(permit.availableFor(Any(), 0))
        assertFalse(permit.consume(Any(), 0))
        assertFalse(permit.consume(home.window, 1))
        assertTrue(permit.consume(home.window, 0))
        assertFalse(permit.availableFor(home.window, 0))
        assertFalse(permit.consume(home.window, 0))
        assertTrue(permit.usable(home.window, 0))
    }

    @Test fun noExternalFrameOrNoWindowHandoffCannotArm() {
        assertNull(Route3LabArm(home, action).verify(observed(last = 90L)))
        assertNull(Route3LabArm(home, action).verify(observed(first = -1L)))
        assertNull(Route3LabArm(home, action).verify(observed(before = home)))
        assertNull(Route3LabArm(home, action).verify(observed(before = Route3LabArm.Target(process, home.window, 1))))
    }

    @Test fun changedWindowPidGenerationDisplayOrActionIsNotTheObservedHome() {
        assertNull(Route3LabArm(home, action).verify(observed(presented = Route3LabArm.Target(process, Any(), 0))))
        assertNull(Route3LabArm(home, action).verify(observed(after = Route3LabArm.Target(Any(), home.window, 0))))
        assertNull(Route3LabArm(home, action).verify(observed(resumed = Route3LabArm.Target(process, home.window, 2))))
        assertNull(Route3LabArm(home, action).verify(observed(action = Any())))
    }

    @Test fun revokeBeforeOrAfterConsumptionInvalidatesThePermit() {
        for (consume in listOf(false, true)) {
            val arm = Route3LabArm(home, action)
            val permit = requireNotNull(arm.verify(observed()))
            if (consume) assertTrue(permit.consume(home.window, 0))
            permit.revoke()
            assertFalse(permit.usable(home.window, 0))
            assertFalse(permit.consume(home.window, 0))
            assertNull(arm.verify(observed()))
        }
    }

    @Test fun unissuedOrForeignPermitCannotActivateItsGate() {
        val a = Route3LabArm(home, action)
        val forged = Route3LabArm.Permit.issue(a)
        assertFalse(forged.consume(home.window, 0))
        val valid = requireNotNull(a.verify(observed()))
        assertFalse(forged.consume(home.window, 0))
        forged.revoke()
        assertTrue(valid.consume(home.window, 0))
        val window = Any()
        assertFalse(valid.usable(window, 0))
    }
}
