package dev.roy.applibrary.lsp.route2

import org.junit.Assert.*
import org.junit.Test
import dev.roy.applibrary.lsp.route2.Route2DrawerCommit.*

class Route2DrawerCommitTest {
    private class Fake : Host {
        val window = Any()
        val surface = NativeSurface(Any(), Any(), Any())
        val mode = Any()
        var now = Evidence(window, surface, mode, Mode.Drawer, NativeState.Normal, true, true, true, false)
        var reads = 0
        var requests = 0
        var subscriptions = 0
        var closes = 0
        lateinit var listener: Listener
        lateinit var request: Request
        val attempt = Any()
        var duringRead: (() -> Unit)? = null
        var duringObserve: (() -> Unit)? = null
        var duringRequest: (() -> Unit)? = null
        var closeThrows = false
        override fun evidence(): Evidence { reads++; duringRead?.invoke(); return now }
        override fun observe(request: Request, listener: Listener): Registration {
            subscriptions++
            this.request = request
            this.listener = listener
            duringObserve?.invoke()
            return Registration { closes++; if (closeThrows) error("close failed") }
        }
        override fun requestEnter(request: Request) { requests++; assertSame(this.request, request); now = now.copy(sequence = now.sequence + 1); duringRequest?.invoke() }
        fun start(id: Any = attempt) {
            now = now.copy(state = NativeState.AllApps, stable = false)
            listener.started(Event(request, id, now))
        }
        fun end(completion: Completion = Completion.VerifiedSuccess, id: Any = attempt) {
            now = now.copy(state = NativeState.AllApps, stable = true, actualViewVisible = true)
            listener.completed(Event(request, id, now), completion)
        }
        fun run(commit: Route2DrawerCommit): Request {
            val request = commit.prepare()!!
            assertTrue(commit.commit(request, Terminal.EnterAfterOriginalReturned))
            return request
        }
    }

    @Test fun prepareOnlyReadsFreshEvidenceAndDoesNotRequest() {
        val h = Fake(); val c = Route2DrawerCommit(h)
        assertNotNull(c.prepare()); assertEquals(Phase.Prepared,c.phase)
        assertEquals(0,h.subscriptions); assertEquals(0,h.requests)
    }

    @Test fun standardChangingUnknownAndUnstableSourceCannotPrepare() {
        for (mode in listOf(Mode.Standard,Mode.Changing,Mode.Unknown)) {
            val h = Fake(); h.now = h.now.copy(mode=mode)
            assertNull(Route2DrawerCommit(h).prepare()); assertEquals(0,h.requests)
        }
        for (snapshot in listOf(Fake().now.copy(stable=false), Fake().now.copy(idle=false), Fake().now.copy(activeWindow=false), Fake().now.copy(state=NativeState.AllApps))) {
            val h = Fake(); h.now=snapshot
            assertNull(Route2DrawerCommit(h).prepare())
        }
    }

    @Test fun terminalMustProveEntryAfterOriginalReturned() {
        for (terminal in listOf(Terminal.Cancelled,Terminal.ExitAfterOriginalReturned)) {
            val h=Fake(); val c=Route2DrawerCommit(h); val token=c.prepare()!!
            assertFalse(c.commit(token,terminal)); assertEquals(Phase.Failed,c.phase)
            assertEquals(0,h.requests); assertEquals(0,h.subscriptions)
        }
    }

    @Test fun voidReturnAndAlreadyVisibleStateDoNotProveSuccess() {
        val h=Fake(); val c=Route2DrawerCommit(h)
        h.duringRequest={ h.now=h.now.copy(state=NativeState.AllApps,stable=true,actualViewVisible=true) }
        val token=h.run(c)
        assertEquals(Phase.Awaiting,c.phase); assertEquals(0,h.closes)
        c.timeout(token); assertEquals(Failure.Timeout,c.failure); assertEquals(1,h.closes)
        assertFalse(c.commit(token,Terminal.EnterAfterOriginalReturned)); assertEquals(1,h.requests)
    }

    @Test fun asynchronousExactStartAndCompleteProveExpandedActiveWindow() {
        val h=Fake(); val c=Route2DrawerCommit(h); h.run(c)
        h.start(); assertEquals(Phase.Started,c.phase); h.end()
        assertEquals(Phase.Succeeded,c.phase); assertEquals(1,h.closes); assertEquals(1,h.requests)
        h.end(); assertEquals(1,h.closes)
    }

    @Test fun synchronousCallbacksWorkWithoutTrustingReturnValue() {
        val h=Fake(); val c=Route2DrawerCommit(h)
        h.duringRequest={ h.start(); h.end(); assertEquals(Phase.Confirming,c.phase); assertEquals(0,h.closes) }
        h.run(c); assertEquals(Phase.Succeeded,c.phase); assertEquals(1,h.closes)
    }

    @Test fun exceptionAfterInlineCompleteOverridesSuccess() {
        val h=Fake(); val c=Route2DrawerCommit(h)
        h.duringRequest={ h.start(); h.end(); error("native later failed") }
        h.run(c); assertEquals(Phase.Failed,c.phase); assertEquals(Failure.HostCall,c.failure)
        assertEquals(1,h.requests); assertEquals(1,h.closes)
    }

    @Test fun cancelledAndAmbiguousCompletionAreNeverProof() {
        for (completion in listOf(Completion.Cancelled,Completion.Ambiguous)) {
            val h=Fake(); val c=Route2DrawerCommit(h); h.run(c);h.start();h.end(completion)
            assertEquals(Phase.Failed,c.phase);assertEquals(1,h.closes)
        }
    }

    @Test fun missingStartOrDifferentNativeAttemptClosesRegistry() {
        for (start in listOf(false,true)) {
            val h=Fake();val c=Route2DrawerCommit(h);h.run(c)
            if(start) h.start()
            h.end(id=Any());assertEquals(Failure.NativeSequence,c.failure);assertEquals(1,h.closes)
        }
    }

    @Test fun reentryBeforeRequestClosesPartiallyAcquiredObserver() {
        val h=Fake();val c=Route2DrawerCommit(h);val token=c.prepare()!!
        h.duringObserve={ assertNull(c.prepare()) }
        assertFalse(c.commit(token,Terminal.EnterAfterOriginalReturned))
        assertEquals(Failure.Reentry,c.failure);assertEquals(1,h.closes);assertEquals(0,h.requests)
    }

    @Test fun reentryDuringNativeCallCannotSucceedOrRetry() {
        val h=Fake();val c=Route2DrawerCommit(h)
        h.duringRequest={ assertNull(c.prepare());h.start();h.end() }
        h.run(c);assertEquals(Failure.Reentry,c.failure);assertEquals(1,h.requests);assertEquals(1,h.closes)
    }

    @Test fun windowSurfaceOrModeReplacementRejectsCommit() {
        for (change in listOf<(Evidence)->Evidence>(
            {it.copy(window=Any())}, {it.copy(surface=NativeSurface(Any(),it.surface.controller,it.surface.store))},
            {it.copy(modeIdentity=Any())}, {it.copy(mode=Mode.Changing)}, {it.copy(activeWindow=false)})) {
            val h=Fake();val c=Route2DrawerCommit(h);val token=c.prepare()!!;h.now=change(h.now)
            assertFalse(c.commit(token,Terminal.EnterAfterOriginalReturned));assertEquals(0,h.requests)
        }
    }

    @Test fun replacementOrHiddenActualViewCannotComplete() {
        for (change in listOf<(Evidence)->Evidence>({it.copy(window=Any())},{it.copy(actualViewVisible=false)},{it.copy(stable=false)},{it.copy(activeWindow=false)})) {
            val h=Fake();val c=Route2DrawerCommit(h);h.run(c);h.start()
            val complete=h.now.copy(stable=true,actualViewVisible=true);h.now=change(complete)
            h.listener.completed(Event(h.request,h.attempt,complete),Completion.VerifiedSuccess)
            assertEquals(Phase.Failed,c.phase);assertEquals(1,h.closes)
        }
    }

    @Test fun staleRequestCannotCompleteAnotherRegistry() {
        val oldHost=Fake();val old=Route2DrawerCommit(oldHost);val oldToken=oldHost.run(old)
        val h=Fake();val c=Route2DrawerCommit(h);h.run(c)
        h.listener.started(Event(oldToken,Any(),h.now.copy(state=NativeState.AllApps)))
        h.listener.completed(Event(oldToken,Any(),h.now.copy(state=NativeState.AllApps,actualViewVisible=true)),Completion.VerifiedSuccess)
        assertEquals(Phase.Awaiting,c.phase);assertEquals(0,h.closes)
        c.close();assertEquals(1,h.closes)
    }

    @Test fun closureFailurePreventsSuccessAndIsNotRetried() {
        val h=Fake();val c=Route2DrawerCommit(h);h.run(c);h.closeThrows=true;h.start();h.end()
        assertEquals(Failure.HostCall,c.failure);assertEquals(1,h.closes);c.close();assertEquals(1,h.closes)
    }

    @Test fun invalidatedPageAfterObserverRegistrationRefusesRequestAndCloses() {
        val h = Fake(); val c = Route2DrawerCommit(h); val token = requireNotNull(c.prepare())
        assertFalse(c.commit(token, Terminal.EnterAfterOriginalReturned) { false })
        assertEquals(0, h.requests)
        assertEquals(1, h.closes)
        assertEquals(Failure.Precondition, c.failure)
    }

    @Test fun newerNativeRequestInvalidatesCompletionEvenWithSameFinalSurface() {
        val h = Fake(); val c = Route2DrawerCommit(h); h.run(c); h.start()
        val old = h.now.copy(stable = true, actualViewVisible = true)
        h.now = old.copy(sequence = old.sequence + 2)
        h.listener.completed(Event(h.request, h.attempt, old), Completion.VerifiedSuccess)
        assertEquals(Phase.Failed, c.phase)
        assertEquals(Failure.Replaced, c.failure)
        assertEquals(1, h.closes)
    }

    @Test fun reentrantCompletionWhileReadingEvidenceTerminatesOnce() {
        val h = Fake(); val c = Route2DrawerCommit(h); h.run(c); h.start()
        var nested = 0
        h.duringRead = { nested++; h.duringRead = null; h.end() }
        h.end()
        assertEquals(1, nested)
        assertEquals(Phase.Failed, c.phase)
        assertEquals(Failure.NativeSequence, c.failure)
        assertEquals(1, h.closes)
        assertEquals(1, h.requests)
    }

    @Test fun failureReadingCurrentCompletionClosesWithoutThrowingIntoListener() {
        val h=Fake();val c=Route2DrawerCommit(h);h.run(c);h.start();h.duringRead={error("window query")};h.end()
        assertEquals(Failure.HostCall,c.failure);assertEquals(1,h.closes)
    }
}
