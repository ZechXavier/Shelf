package dev.roy.applibrary.lsp.route3.ui

import org.junit.Assert.*
import org.junit.Test

class Route3DiagnosticIconValidityTest {
    @Test fun deadlineDoesNotDependOnQueueDeliveryAndCannotBeRearmed() {
        var time = 100L
        val validity = Route3DiagnosticIconValidity({ time }, { true })
        assertTrue(validity.isCurrent())
        time = 3_099L
        assertTrue(validity.isCurrent())
        time = 3_100L
        assertFalse(validity.isCurrent())
        time = 100L
        assertFalse(validity.isCurrent())
    }

    @Test fun appearanceFailureFaultAndClockRollbackRetireTheSample() {
        for (variant in 0..2) {
            var time = 100L
            var allowed = true
            val validity = Route3DiagnosticIconValidity({ time }) {
                if (variant == 1 && !allowed) throw NoSuchMethodError()
                allowed
            }
            assertTrue(validity.isCurrent())
            if (variant == 2) time = 99L else allowed = false
            assertFalse(validity.isCurrent())
            time = 100L; allowed = true
            assertFalse(validity.isCurrent())
        }
    }

    @Test fun validityReadCannotCrossDeadlineOrSynchronouslyReenter() {
        var time = 100L
        val slow = Route3DiagnosticIconValidity({ time }, { time += 3_000L; true })
        assertFalse(slow.isCurrent())
        lateinit var nested: Route3DiagnosticIconValidity
        nested = Route3DiagnosticIconValidity({ 1L }) { assertFalse(nested.isCurrent()); true }
        assertFalse(nested.isCurrent())
    }

    @Test fun validityCallbacksRunOnlyForDiagnosticMaterials() {
        var checks = 0
        var shown: Any? = null
        val slot = Route3IconSlot<Any> { shown = it }
        val plain = Any()
        slot.deliver(Route3OwnedIcon(plain) { _, _ -> })
        assertFalse(slot.revokeDiagnostic(force = true))
        assertSame(plain, shown)
        val diagnostic = Route3OwnedIcon(Any(), diagnostic = { checks++; true }) { _, _ -> }
        slot.deliver(diagnostic)
        assertTrue(slot.hasDiagnostic())
        val before = checks
        assertFalse(slot.revokeDiagnostic(force = true))
        assertEquals(before, checks)
        assertNull(shown)
    }

    @Test fun staleCheckCannotClearReentrantlyReboundIcon() {
        var shown: Any? = null
        val slot = Route3IconSlot<Any> { shown = it }
        val fresh = Any()
        var rebound = false
        val old = Route3OwnedIcon(Any(), diagnostic = {
            if (rebound) slot.deliver(Route3OwnedIcon(fresh) { _, _ -> })
            !rebound
        }) { _, _ -> }
        slot.deliver(old)
        rebound = true
        assertFalse(slot.revokeDiagnostic(force = false))
        assertSame(fresh, shown)
        assertTrue(slot.hasValue())
    }
}
