package dev.roy.applibrary.lsp.route3

import dev.roy.applibrary.lsp.route3.Route3AppLaunch.Result
import dev.roy.applibrary.lsp.route3.Route3AppLaunch.Tap
import org.junit.Assert.*
import org.junit.Test

class Route3AppLaunchTest {
    private data class App(val component: String, val user: String)
    private val work = App("notes/Main", "work")

    private class Fixture {
        val window = Any()
        val released = mutableListOf<Route3Session.Token>()
        val session: Route3Session = Route3Session(window, object : Route3Session.Host {
            override fun prepare(token: Route3Session.Token) { session.onPrepared(token, true) }
            override fun preview(token: Route3Session.Token, progress: Float) = Unit
            override fun commit(token: Route3Session.Token) { session.onCommitted(token, true) }
            override fun cancel(token: Route3Session.Token) = Unit
            override fun release(token: Route3Session.Token, reason: Route3Session.ReleaseReason) { released += token }
            override fun closeLayer(token: Route3Session.Token, layer: Route3Session.Layer) = error("unexpected")
        })
        val token: Route3Session.Token
        var visible = true
        var catalogCurrent = true
        val platformCalls = mutableListOf<App>()
        var platform: (App, () -> Boolean) -> Result = { app, confirm ->
            if (!confirm()) Result.NotRequested else {
                platformCalls += app
                Result.RequestReturned
            }
        }
        val launch = Route3AppLaunch(session, { t -> t === tokenForVisible && visible }, Route3AppLaunch.Port<App> { k, confirm -> platform(k, confirm) })
        private var tokenForVisible: Route3Session.Token? = null
        init {
            session.setEnabled(true)
            session.onFirstHomePresented(window)
            token = requireNotNull(session.begin(window, requireNotNull(session.authorizeEntry(window)), true))
            tokenForVisible = token
            check(session.commit(token))
        }
        fun tap(app: App) = Tap(app) { catalogCurrent }
    }

    @Test fun preciseComponentAndUserAreSentOnceAndReturnDoesNotProveForeground() {
        val f = Fixture()
        val tap = f.tap(work)
        assertEquals(Result.RequestReturned, f.launch.request(f.token, tap))
        assertEquals(listOf(work), f.platformCalls)
        assertEquals(Route3Session.Phase.AwaitingForeground, f.session.phase)
        assertEquals(Result.NotRequested, f.launch.request(f.token, tap))
        assertEquals(Result.NotRequested, f.launch.request(f.token, f.tap(work.copy(user = "personal"))))
        assertEquals(listOf(work), f.platformCalls)
    }

    @Test fun invalidSnapshotOrLostPageBeforeDirectCallNeverDispatches() {
        for (invalidate in listOf<(Fixture) -> Unit>({ it.catalogCurrent = false }, { it.visible = false }, { it.session.onPause() })) {
            val f = Fixture()
            f.platform = { _, confirm -> invalidate(f); assertFalse(confirm()); Result.NotRequested }
            assertEquals(Result.NotRequested, f.launch.request(f.token, f.tap(work)))
            assertTrue(f.platformCalls.isEmpty())
        }
    }

    @Test fun denialDoesNotReplayTheSameTapButAllowsFreshTap() {
        val f = Fixture()
        f.platform = { _, confirm -> assertTrue(confirm()); assertFalse(confirm()); Result.Refused }
        val tap = f.tap(work)
        assertEquals(Result.Refused, f.launch.request(f.token, tap))
        assertEquals(Route3Session.Phase.Visible, f.session.phase)
        assertEquals(Result.NotRequested, f.launch.request(f.token, tap))
        assertEquals(Result.Refused, f.launch.request(f.token, f.tap(work)))
    }

    @Test fun exceptionAfterFinalConfirmationReleasesShelfWithoutRetry() {
        val f = Fixture()
        f.platform = { app, confirm -> assertTrue(confirm()); f.platformCalls += app; error("Binder result unknown") }
        assertEquals(Result.Unknown, f.launch.request(f.token, f.tap(work)))
        assertEquals(listOf(f.token), f.released)
        assertNull(f.session.token)
        assertEquals(Result.NotRequested, f.launch.request(f.token, f.tap(work)))
        assertEquals(listOf(work), f.platformCalls)
    }

    @Test fun pauseInsidePlatformCallCannotResurrectWindow() {
        val f = Fixture()
        f.platform = { _, confirm -> assertTrue(confirm()); f.session.onPause(); Result.RequestReturned }
        assertEquals(Result.RequestReturned, f.launch.request(f.token, f.tap(work)))
        assertEquals(Route3Session.Phase.Disposed, f.session.phase)
        assertEquals(listOf(f.token), f.released)
    }

    @Test fun staleConfirmCallbackCannotAuthorizeTheNextRequest() {
        val f = Fixture()
        lateinit var stale: () -> Boolean
        f.platform = { _, confirm -> stale = confirm; Result.NotRequested }
        assertEquals(Result.NotRequested, f.launch.request(f.token, f.tap(work)))
        f.platform = { _, confirm -> assertFalse(stale()); assertTrue(confirm()); Result.Refused }
        assertEquals(Result.Refused, f.launch.request(f.token, f.tap(work)))
    }

    @Test fun reentrantClickDuringLaunchMayNotDispatchAnotherActivity() {
        val f = Fixture()
        f.platform = { app, confirm ->
            assertEquals(Result.NotRequested, f.launch.request(f.token, f.tap(app.copy(user = "personal"))))
            assertTrue(confirm())
            f.platformCalls += app
            Result.RequestReturned
        }
        assertEquals(Result.RequestReturned, f.launch.request(f.token, f.tap(work)))
        assertEquals(listOf(work), f.platformCalls)
    }
}
