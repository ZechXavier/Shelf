package dev.roy.applibrary.lsp.route3

import org.junit.Assert.*
import org.junit.Test

class Route3SessionTest {
    private class Host : Route3Session.Host {
        val calls = mutableListOf<String>()
        var prepareAction: (Route3Session.Token) -> Unit = {}
        var commitAction: (Route3Session.Token) -> Unit = {}
        var previewAction: (Route3Session.Token) -> Unit = {}
        var cancelAction: (Route3Session.Token) -> Unit = {}
        var releaseAction: (Route3Session.Token) -> Unit = {}
        var backAction: (Route3Session.Token) -> Route3Session.Navigation = { Route3Session.Navigation.Native }
        override fun prepare(token: Route3Session.Token) { calls += "prepare"; prepareAction(token) }
        override fun preview(token: Route3Session.Token, progress: Float) { calls += "preview:$progress"; previewAction(token) }
        override fun commit(token: Route3Session.Token) { calls += "commit"; commitAction(token) }
        override fun cancel(token: Route3Session.Token) { calls += "cancel"; cancelAction(token) }
        override fun release(token: Route3Session.Token, reason: Route3Session.ReleaseReason) { calls += "release:$reason"; releaseAction(token) }
        override fun handleBack(token: Route3Session.Token): Route3Session.Navigation { calls += "back"; return backAction(token) }
    }
    private val window = Any()
    private val host = Host()
    private val session = Route3Session(window, host)

    private fun ready() { session.setEnabled(true); assertTrue(session.onFirstHomePresented(window)) }
    private fun begin(): Route3Session.Token {
        val ticket = requireNotNull(session.authorizeEntry(window))
        return requireNotNull(session.begin(window, ticket, true))
    }
    private fun visible(): Route3Session.Token {
        ready(); val t = begin(); assertTrue(session.onPrepared(t, true)); assertTrue(session.commit(t)); assertTrue(session.onCommitted(t, true)); return t
    }

    @Test fun explicitEvidenceAndAuthorizationAreBothRequired() {
        session.setEnabled(true)
        assertNull(session.authorizeEntry(window))
        assertFalse(session.onFirstHomePresented(Any()))
        assertTrue(session.onFirstHomePresented(window))
        val other = Route3Session(window, Host())
        other.setEnabled(true); other.onFirstHomePresented(window)
        val foreign = requireNotNull(other.authorizeEntry(window))
        assertNull(session.begin(window, foreign, true))
        val ticket = requireNotNull(session.authorizeEntry(window))
        assertNull(session.begin(window, ticket, false))
        assertNull(session.begin(Any(), ticket, true))
        val t = requireNotNull(session.begin(window, ticket, true))
        assertNull(session.begin(window, ticket, true))
        assertEquals(Route3Session.Phase.Preparing, session.phase)
        assertFalse(session.preview(t, .4f))
    }

    @Test fun lifecycleNeverOpensAndFirstHomeEvidenceIsWindowScoped() {
        ready(); assertEquals(emptyList<String>(), host.calls)
        session.onPause()
        assertEquals(Route3Session.Phase.Disposed, session.phase)
        session.setEnabled(true)
        assertFalse(session.onFirstHomePresented(window))
        assertNull(session.authorizeEntry(window))
        assertEquals(emptyList<String>(), host.calls)
    }

    @Test fun failedPreparationRollsBackOnceAndIgnoresLateCompletion() {
        ready(); val t = begin(); assertTrue(session.onPrepared(t, false))
        assertEquals(listOf("prepare", "cancel", "release:PrepareFailed"), host.calls)
        assertFalse(session.onPrepared(t, true)); assertFalse(session.onCommitted(t, true))
        assertEquals(Route3Session.Phase.Idle, session.phase)
    }

    @Test fun callbackReentryDuringPrepareInvalidatesBeforeCleanupAndCleansAfterReturn() {
        ready(); val events = host.calls
        host.prepareAction = { t ->
            assertTrue(session.onPrepared(t, true)); session.onConfigurationChanged()
            assertFalse(session.onCommitted(t, true)); events += "prepare-return"
        }
        val ticket = requireNotNull(session.authorizeEntry(window))
        assertNull(session.begin(window, ticket, true))
        assertEquals(listOf("prepare", "prepare-return", "cancel", "release:Configuration"), events)
        assertEquals(Route3Session.Phase.Disposed, session.phase)
    }

    @Test fun prepareThrowAfterPartialAcquisitionCleansAndRejectsRetryUntilNewTicket() {
        ready(); host.prepareAction = { error("partial") }
        val ticket = requireNotNull(session.authorizeEntry(window)); assertNull(session.begin(window, ticket, true))
        assertEquals(listOf("prepare", "cancel", "release:HostFailed"), host.calls)
        assertNull(session.begin(window, ticket, true))
        assertNotNull(session.lastFailure)
    }

    @Test fun commitSynchronousCompletionThenExceptionCannotLeaveVisible() {
        ready(); val t = begin(); session.onPrepared(t, true)
        host.commitAction = { assertTrue(session.onCommitted(it, true)); error("late throw") }
        assertFalse(session.commit(t))
        assertEquals(Route3Session.Phase.Idle, session.phase)
        assertEquals(listOf("prepare", "commit", "release:HostFailed"), host.calls)
    }

    @Test fun cancellationAndClampAreScopedToCurrentToken() {
        ready(); val t = begin(); assertTrue(session.onPrepared(t, true))
        assertFalse(session.preview(t, Float.NaN)); assertTrue(session.preview(t, 2f))
        assertTrue(session.cancel(t)); assertFalse(session.cancel(t)); assertFalse(session.onCommitted(t, true))
        assertEquals(listOf("prepare", "preview:1.0", "cancel", "release:Cancelled"), host.calls)
    }

    @Test fun backUsesLivePageResultAndNeverAwaitsAStaleAcknowledgement() {
        val t = visible()
        val results = ArrayDeque(listOf(Route3Session.Navigation.CloseSearch, Route3Session.Navigation.CloseFolder))
        host.backAction = { token ->
            assertSame(t, token)
            assertEquals(Route3Session.Navigation.Native, session.back(token))
            results.removeFirstOrNull() ?: Route3Session.Navigation.Native
        }
        assertEquals(Route3Session.Navigation.Native, session.back(Route3Session.Token()))
        assertEquals(Route3Session.Navigation.CloseSearch, session.back(t))
        assertEquals(Route3Session.Navigation.CloseFolder, session.back(t))
        assertEquals(Route3Session.Navigation.Native, session.back(t))
        assertEquals(3, host.calls.count { it == "back" })
    }

    @Test fun hostNavigationDuringBackCannotClaimTheOriginalEvent() {
        val t = visible()
        host.backAction = {
            session.onSystemDestination(Route3Session.SystemDestination.Home)
            Route3Session.Navigation.CloseSearch
        }
        assertEquals(Route3Session.Navigation.Native, session.back(t))
        assertEquals("release:SystemNavigation", host.calls.last())
        assertNull(session.token)
    }

    @Test fun systemHomeAndOverviewRemainNativeAndRevokeEntry() {
        for (destination in Route3Session.SystemDestination.entries) {
            val h = Host(); val w = Any(); val s = Route3Session(w,h)
            s.setEnabled(true); s.onFirstHomePresented(w); val key=s.authorizeEntry(w)!!
            val t = s.begin(w,key,true)!!; s.onPrepared(t,true); s.commit(t); s.onCommitted(t,true)
            assertEquals(Route3Session.Navigation.Native,s.onSystemDestination(destination))
            assertFalse(s.onOemLaunchRequested(t)); assertEquals("release:SystemNavigation",h.calls.last())
            assertEquals(Route3Session.Phase.Idle,s.phase)
        }
    }

    @Test fun launchAcceptanceRequiresSeparateForegroundAndReturnObservation() {
        val t = visible(); assertTrue(session.onOemLaunchRequested(t)); assertTrue(session.onOemLaunchResult(t,true))
        assertEquals(Route3Session.Phase.AwaitingForeground,session.phase)
        assertFalse(session.onOemReturnStarted(t)); assertTrue(session.onOemForegroundObserved(t))
        assertTrue(session.onOemReturnStarted(t)); assertFalse(session.onOemReturnCompleted(t,Any(),true))
        assertTrue(session.onOemReturnCompleted(t,window,true)); assertEquals(Route3Session.Phase.Visible,session.phase)
    }

    @Test fun pauseDuringLaunchInvalidatesCallbacksAndDoesNotRestoreOemState() {
        val t=visible(); session.onOemLaunchRequested(t); session.onPause()
        assertFalse(session.onOemLaunchResult(t,true)); assertFalse(session.onOemReturnStarted(t))
        assertEquals(Route3Session.Phase.Disposed,session.phase)
        assertEquals(listOf("prepare","commit","cancel","release:Pause"),host.calls)
    }

    @Test fun newSessionAfterPauseNeedsIndependentHomeEvidenceAndNewAuthorization() {
        val old = visible()
        assertTrue(session.onOemLaunchRequested(old))
        session.onPause()
        assertFalse(session.onOemForegroundObserved(old))
        assertFalse(session.onOemReturnCompleted(old, window, true))
        val newSession = Route3Session(window, Host())
        newSession.setEnabled(true)
        assertNull(newSession.authorizeEntry(window))
        assertFalse(newSession.onCommitted(old, true))
        assertTrue(newSession.onFirstHomePresented(window))
        val freshAuthorization = requireNotNull(newSession.authorizeEntry(window))
        val fresh = requireNotNull(newSession.begin(window, freshAuthorization, true))
        assertNotSame(old, fresh)
        assertFalse(newSession.onOemReturnCompleted(old, window, true))
    }

    @Test fun cleanupFailureQuarantinesEvenIfLaterReleaseSucceeds() {
        ready(); val t=begin(); host.cancelAction={ error("cancel failed") }
        session.cancel(t)
        assertEquals(Route3Session.Phase.Unavailable,session.phase)
        assertEquals(listOf("prepare","cancel","release:Cancelled"),host.calls)
        assertNull(session.authorizeEntry(window))
    }

    @Test fun cleanupReentryCannotOpenAnotherTransactionOrReviveDisposedWindow() {
        ready(); val t=begin()
        host.cancelAction={ session.dispose(); assertNull(session.authorizeEntry(window)) }
        host.releaseAction={ assertFalse(session.onPrepared(t,true)) }
        assertTrue(session.cancel(t)); assertEquals(Route3Session.Phase.Disposed,session.phase)
        assertEquals(1,host.calls.count { it == "cancel" }); assertEquals(1,host.calls.count { it.startsWith("release:") })
    }

    @Test fun closeLayerFailureReleasesShelfAndDoesNotConsumeBack() {
        val t=visible(); host.backAction={ error("folder close failed") }
        assertEquals(Route3Session.Navigation.Native,session.back(t))
        assertEquals(Route3Session.Phase.Idle,session.phase)
        assertEquals("release:HostFailed",host.calls.last())
    }
}
