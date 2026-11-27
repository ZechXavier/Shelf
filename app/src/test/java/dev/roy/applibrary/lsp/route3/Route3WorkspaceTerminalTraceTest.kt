package dev.roy.applibrary.lsp.route3

import dev.roy.applibrary.lsp.common.TerminalGesture.Action
import dev.roy.applibrary.lsp.common.TerminalGesture.Sample
import dev.roy.applibrary.lsp.route3.Route3TerminalHandoff.StreamEnd
import dev.roy.applibrary.lsp.route3.Route3WorkspaceTerminalTrace.Controllers
import org.junit.Assert.*
import org.junit.Test

class Route3WorkspaceTerminalTraceTest {
    private val workspace = Any()
    private val trace = Route3WorkspaceTerminalTrace(workspace)
    private val up = Sample(Action.Up, 100, 160, 1, 4098, 0, 1, 14f, 25f)
    private val terminal = StreamEnd.fromUp(up)
    private var native = Controllers(9, active = false, proxy = false, proxyConsumer = false)

    private fun dispatch(block: () -> Boolean): Boolean = trace.outer(up, { native }) {
        block().also { native = native.copy(dispatchFlags = 0) }
    }

    @Test fun singleOriginalWorkspaceDeliveryProducesOneLocalCandidate() {
        var workspaceCalls = 0
        assertFalse(dispatch {
            assertTrue(trace.workspace(workspace, up) { workspaceCalls++; true })
            assertFalse(trace.takeFor(terminal)) // The outer original has not returned.
            false // Outer handled Boolean is not used as owner evidence.
        })
        assertEquals(1, workspaceCalls)
        assertFalse(trace.takeFor(terminal.copy(upAt = 161)))
        assertTrue(trace.takeFor(terminal))
        assertFalse(trace.takeFor(terminal))
    }

    @Test fun dragLayerTrueDoesNotProveTouchReachedWorkspace() {
        assertTrue(dispatch { true })
        assertFalse(trace.takeFor(terminal))
    }

    @Test fun differentTerminalReceiverCancelOrFalseReturnInvalidatesCandidate() {
        for (variant in 0..3) {
            native = native.copy(dispatchFlags = 9)
            dispatch {
                val event = when (variant) { 0 -> up.copy(pointerId = 1); 1 -> up.copy(action = Action.Cancel); else -> up }
                trace.workspace(if (variant == 2) Any() else workspace, event) { variant != 3 }
            }
            assertFalse(trace.takeFor(terminal))
        }
    }

    @Test fun activeControllerProxyAndUnexpectedFlagsBlockEvenSuccessfulDelivery() {
        for (blocked in listOf(native.copy(active = true), native.copy(proxy = true), native.copy(proxyConsumer = true),
            native.copy(dispatchFlags = 13))) {
            native = blocked
            assertTrue(dispatch { trace.workspace(workspace, up) { true } })
            assertFalse(trace.takeFor(terminal))
        }
        native = Controllers(9, false, false, false)
        assertTrue(dispatch { trace.workspace(workspace, up) { true }; native = native.copy(proxy = true); true })
        assertFalse(trace.takeFor(terminal))
    }

    @Test fun duplicateAndReentrantDeliveryCannotBeCorrelated() {
        assertTrue(dispatch {
            trace.workspace(workspace, up) { true }
            trace.workspace(workspace, up) { true }
        })
        assertFalse(trace.takeFor(terminal))
        native = native.copy(dispatchFlags = 9)
        assertTrue(dispatch {
            trace.outer(up, { native }) { trace.workspace(workspace, up) { true } }
        })
        assertFalse(trace.takeFor(terminal))
    }

    @Test fun unreadableControllerSnapshotDoesNotBreakOriginalDispatch() {
        var originalCalls = 0
        assertEquals(12, trace.outer(up, { throw NoSuchFieldError() }) {
            originalCalls++
            trace.workspace(workspace, up) { true }
            12
        })
        assertEquals(1, originalCalls)
        assertFalse(trace.takeFor(terminal))
    }

    @Test fun nativeFailureIsUnchangedAndDoesNotLeaveACandidate() {
        val error = IllegalStateException("native")
        assertSame(error, runCatching { dispatch { trace.workspace(workspace, up) { throw error } } }.exceptionOrNull())
        assertFalse(trace.takeFor(terminal))
    }

    @Test fun laterUnrelatedEventOrRetirementDropsCandidate() {
        assertTrue(dispatch { trace.workspace(workspace, up) { true } })
        trace.outer(null, { error("not a terminal") }) { Unit }
        assertFalse(trace.takeFor(terminal))
        native = native.copy(dispatchFlags = 9)
        assertTrue(dispatch { trace.workspace(workspace, up) { trace.close(); true } })
        assertFalse(trace.takeFor(terminal))
    }
}
