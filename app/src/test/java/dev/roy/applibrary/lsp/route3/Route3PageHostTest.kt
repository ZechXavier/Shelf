package dev.roy.applibrary.lsp.route3

import org.junit.Assert.*
import org.junit.Test

class Route3PageHostTest {
    private class Fixture {
        val window = Any()
        val events = mutableListOf<String>()
        val view = Any()
        val ticket = Any()
        var mount: () -> Any? = { ticket }
        var create: () -> Unit = {}
        var layout = true
        var commits = true
        var beforeCommitResult: () -> Unit = {}
        val activations = ArrayList<() -> Boolean>()
        var removed = true
        var back = Route3Session.Navigation.Native
        var afterInteractive: () -> Unit = {}
        var afterReady: () -> Unit = {}
        private val port = object : Route3PageHost.Port<Any, Any> {
            override fun mount(view: Any): Any? { assertSame(this@Fixture.view, view); events += "mount"; return this@Fixture.mount() }
            override fun ready(ticket: Any): Boolean { assertSame(this@Fixture.ticket, ticket); afterReady(); return layout }
            override fun interactive(ticket: Any): Boolean { assertSame(this@Fixture.ticket, ticket); afterInteractive(); return layout }
            override fun preview(ticket: Any, fraction: Float): Boolean { assertSame(this@Fixture.ticket, ticket); events += "preview:$fraction"; return true }
            override fun commitAfterHandoff(ticket: Any): Boolean {
                assertSame(this@Fixture.ticket, ticket); events += "commit"; beforeCommitResult(); return commits
            }
            override fun unmount(ticket: Any): Boolean { assertSame(this@Fixture.ticket, ticket); events += "unmount"; return removed }
            override fun dispose() { events += "dispose-slot" }
        }
        val host = Route3PageHost(window, port) {
            events += "create"; create()
            object : Route3PageHost.Page<Any> {
                override val view = this@Fixture.view
                override fun handleBack(): Route3Session.Navigation { events += "back:$back"; return back }
                override fun onCommitted(isCurrent: () -> Boolean) { activations += isCurrent }
                override fun dispose() { events += "dispose-page" }
            }
        }
        val session = host.session.also { it.setEnabled(true) }
        fun begin(): Route3Session.Token? {
            assertTrue(session.onFirstHomePresented(window))
            return session.begin(window, requireNotNull(session.authorizeEntry(window)), hostIdle = true)
        }
    }

    @Test fun noPageCreatedUntilAuthorizedRequestThenReleaseIsExact() {
        val f = Fixture()
        assertNull(f.session.authorizeEntry(f.window)); assertTrue(f.events.isEmpty())
        val token = requireNotNull(f.begin())
        assertTrue(f.host.ready(token)); assertEquals(Route3Session.Phase.Preview, f.session.phase)
        assertTrue(f.session.preview(token, 1f)); assertTrue(f.session.commit(token))
        assertEquals(Route3Session.Phase.Visible, f.session.phase)
        f.back = Route3Session.Navigation.CloseSearch
        assertEquals(Route3Session.Navigation.CloseSearch, f.session.back(token))
        assertEquals(Route3Session.Navigation.Native, f.session.onSystemDestination(Route3Session.SystemDestination.Home))
        assertFalse(f.host.ready(token)); assertFalse(f.session.revokeEntry(token))
        assertEquals(listOf("create", "mount", "preview:1.0", "commit", "back:CloseSearch", "unmount", "dispose-page"), f.events)
    }

    @Test fun pauseDuringFactoryDoesNotMountAndDisposesNewPage() {
        val f = Fixture(); f.create = { f.session.onPause() }
        assertNull(f.begin())
        assertEquals(Route3Session.Phase.Disposed, f.session.phase)
        assertEquals(listOf("create", "dispose-page"), f.events)
    }

    @Test fun pauseDuringMountStillReleasesTicketReturnedAfterPause() {
        val f = Fixture(); f.mount = { f.session.onPause(); f.ticket }
        assertNull(f.begin())
        assertEquals(Route3Session.Phase.Disposed, f.session.phase)
        assertEquals(listOf("create", "mount", "unmount", "dispose-page"), f.events)
    }

    @Test fun rejectedMountAndCommitReleaseWithoutLeavingVisiblePage() {
        val rejected = Fixture(); rejected.mount = { null }
        assertNull(rejected.begin())
        assertEquals(listOf("create", "mount", "dispose-page"), rejected.events)
        val commit = Fixture(); commit.commits = false
        val token = requireNotNull(commit.begin())
        assertFalse(commit.session.commit(token))
        assertEquals(Route3Session.Phase.Idle, commit.session.phase)
        assertEquals(listOf("unmount", "dispose-page"), commit.events.takeLast(2))
    }

    @Test fun contentActivationOnlyFollowsSuccessfulCommitAndCannotOutliveIt() {
        val f = Fixture(); val token = requireNotNull(f.begin())
        assertTrue(f.host.ready(token)); assertTrue(f.session.preview(token, 1f))
        assertTrue(f.activations.isEmpty())
        assertTrue(f.session.commit(token))
        val queued = f.activations.single()
        assertTrue(queued())
        assertFalse(f.session.commit(token))
        assertEquals(1, f.activations.size)
        f.session.revokeEntry(token)
        assertFalse(queued())
        val fresh = requireNotNull(f.begin())
        assertTrue(f.session.commit(fresh))
        assertFalse(queued())
        assertEquals(2, f.activations.size)
        assertTrue(f.activations[1].invoke())
    }

    @Test fun refusedCommitOrSynchronousPauseNeverStartsContentAcquisition() {
        for (pause in listOf(false, true)) {
            val f = Fixture(); val token = requireNotNull(f.begin())
            f.commits = pause
            if (pause) f.beforeCommitResult = { f.session.onPause() }
            assertFalse(f.session.commit(token))
            assertTrue(f.activations.isEmpty())
            assertTrue(f.events.contains("dispose-page"))
        }
    }

    @Test fun layoutReadCannotResurrectWithdrawnTicket() {
        val f = Fixture(); val token = requireNotNull(f.begin())
        f.layout = false
        assertFalse(f.host.ready(token))
        f.layout = true
        f.afterReady = { f.session.revokeEntry(token) }
        assertFalse(f.host.ready(token))
        assertNull(f.session.token)
    }

    @Test fun layoutAndTicketDoNotAllowBackBeforeCommitOrAfterCapabilityLoss() {
        val f = Fixture()
        val token = requireNotNull(f.begin())
        f.back = Route3Session.Navigation.CloseFolder
        assertEquals(Route3Session.Navigation.Native, f.session.back(token))
        assertTrue(f.session.commit(token))
        f.layout = false
        assertEquals(Route3Session.Navigation.Native, f.session.back(token))
        f.layout = true
        f.afterInteractive = { f.session.onPause() }
        assertEquals(Route3Session.Navigation.Native, f.session.back(token))
        assertFalse(f.events.any { it.startsWith("back:") })
        assertEquals(Route3Session.Phase.Disposed, f.session.phase)
    }

    @Test fun unprovedRemovalRetriesOnlyShelfSlotAndStillDisposesPage() {
        val f = Fixture(); f.removed = false
        val token = requireNotNull(f.begin())
        f.session.revokeEntry(token)
        assertEquals(Route3Session.Phase.Unavailable, f.session.phase)
        assertEquals(listOf("unmount", "dispose-slot", "dispose-page"), f.events.takeLast(3))
        assertFalse(f.session.revokeEntry(token))
    }
}
