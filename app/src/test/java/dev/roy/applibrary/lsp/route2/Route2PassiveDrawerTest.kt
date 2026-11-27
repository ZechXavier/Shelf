package dev.roy.applibrary.lsp.route2

import dev.roy.applibrary.lsp.common.TerminalGesture

import dev.roy.applibrary.lsp.common.TerminalGesture.Action
import org.junit.Assert.*
import org.junit.Test

class Route2PassiveDrawerTest {
    private class Host : Route2DrawerCommit.Host {
        private val originalWindow = Any()
        var window: Any = originalWindow
        var state = Route2DrawerCommit.NativeState.Normal
        var sequence = 0L
        private val mode = Any()
        private val surface = NativeSurface(Any(), Any(), Any())
        private var listener: Route2DrawerCommit.Listener? = null
        var request: Route2DrawerCommit.Request? = null
        val calls = mutableListOf<String>()
        var beforeEvidence: () -> Unit = {}

        fun stamp() = TerminalGesture.Eligibility(originalWindow, this, 5L,
            TerminalGesture.Bounds(2f, 4f, 402f, 404f), false, sequence, mode)
        override fun evidence(): Route2DrawerCommit.Evidence {
            beforeEvidence()
            return Route2DrawerCommit.Evidence(window, surface, mode, Route2DrawerCommit.Mode.Drawer,
                state, stable = true, idle = true, activeWindow = true,
                actualViewVisible = state == Route2DrawerCommit.NativeState.AllApps, sequence = sequence)
        }
        override fun observe(request: Route2DrawerCommit.Request, listener: Route2DrawerCommit.Listener): Route2DrawerCommit.Registration {
            calls += "observe"
            this.listener = listener
            return Route2DrawerCommit.Registration { calls += "close"; this.listener = null }
        }
        override fun requestEnter(request: Route2DrawerCommit.Request) { calls += "request"; this.request = request; sequence++ }
        fun complete() {
            val active = request ?: return
            state = Route2DrawerCommit.NativeState.AllApps
            val event = Route2DrawerCommit.Event(active, Any(), evidence())
            listener?.started(event)
            listener?.completed(event, Route2DrawerCommit.Completion.VerifiedSuccess)
        }
    }

    private class Fixture {
        val host = Host()
        val errors = mutableListOf<Throwable>()
        val experiment = Route2PassiveDrawer(TerminalGesture(10f, 800f), host, host, errors::add)
        fun event(action: Action, base: Long = 100, native: () -> Boolean = { false }): Boolean {
            val offset = when (action) { Action.Down -> 0; Action.Move -> 30; else -> 50 }
            val x = when (action) { Action.Down -> 340f; Action.Move -> 200f; else -> 85f }
            return experiment.dispatch(TerminalGesture.Sample(action, base, base + offset, 3, 4098, 0, 1, x, 220f),
                eligibility = host::stamp, original = { host.calls += "native:$action"; native() })
        }
        fun swipe(base: Long = 100) { event(Action.Down, base); event(Action.Move, base); assertFalse(event(Action.Up, base)) }
    }

    @Test fun everyOriginalTouchRunsOnceBeforeTheOnlyNativeRequest() {
        val f = Fixture()
        f.swipe()
        assertEquals(listOf("native:Down", "native:Move", "native:Up", "observe", "request"), f.host.calls)
        assertEquals(Route2DrawerCommit.Phase.Awaiting, f.experiment.phase)
        f.host.complete()
        assertEquals(Route2DrawerCommit.Phase.Succeeded, f.experiment.phase)
        f.swipe(200)
        assertEquals(1, f.host.calls.count { it == "request" })
        assertEquals(1, f.host.calls.count { it == "close" })
    }

    @Test fun alreadyOpenedByNativeUpDoesNotDispatchAnotherRequest() {
        val f = Fixture()
        f.event(Action.Down); f.event(Action.Move)
        assertTrue(f.event(Action.Up) { f.host.state = Route2DrawerCommit.NativeState.AllApps; true })
        assertFalse("request" in f.host.calls)
        assertEquals(Route2DrawerCommit.Failure.Precondition, f.experiment.failure)
    }

    @Test fun replacedWindowDoesNotInheritAnOldTouchEvenWhenGestureProviderWasStale() {
        val f = Fixture()
        f.event(Action.Down); f.event(Action.Move)
        f.event(Action.Up) { f.host.window = Any(); false }
        assertFalse("request" in f.host.calls)
        assertEquals(Route2DrawerCommit.Failure.Precondition, f.experiment.failure)
    }

    @Test fun nativeNavigationAwayAndBackDuringUpNeverIssuesAnotherRequest() {
        val f = Fixture(); f.event(Action.Down); f.event(Action.Move)
        f.event(Action.Up) { f.host.sequence += 2; false }
        assertFalse("request" in f.host.calls)
    }

    @Test fun nativeExceptionIsPreservedAndNoSubsequentRequestIsPossible() {
        val f = Fixture()
        f.event(Action.Down); f.event(Action.Move)
        val expected = IllegalStateException("OEM failure")
        val caught = runCatching { f.event(Action.Up) { throw expected } }.exceptionOrNull()
        assertSame(expected, caught)
        f.swipe(200)
        assertFalse("request" in f.host.calls)
        assertTrue(f.errors.isEmpty())
    }

    @Test fun reentrantNativeDeliveryInvalidatesTheAmbiguousGestureWithoutSwallowingEitherEvent() {
        val f = Fixture()
        f.event(Action.Down); f.event(Action.Move)
        assertTrue(f.event(Action.Up) { assertFalse(f.event(Action.Down, base = 400)); true })
        assertEquals(listOf("native:Down", "native:Move", "native:Up", "native:Down"), f.host.calls)
        assertNull(f.experiment.phase)
    }

    @Test fun reentryDuringPreparationCannotIssueRequest() {
        val f = Fixture()
        f.host.beforeEvidence = { f.event(Action.Down, base = 450) }
        f.swipe()
        assertFalse("request" in f.host.calls)
        assertEquals(Route2DrawerCommit.Phase.Failed, f.experiment.phase)
    }

    @Test fun timeoutAndDisarmCloseOnlyExperimentAndNeverRetryOemRequest() {
        val f = Fixture(); f.swipe()
        f.experiment.expire(); f.experiment.disarm(); f.experiment.expire()
        f.host.complete(); f.swipe(200)
        assertEquals(Route2DrawerCommit.Failure.Timeout, f.experiment.failure)
        assertEquals(1, f.host.calls.count { it == "request" })
        assertEquals(1, f.host.calls.count { it == "close" })
    }
}
