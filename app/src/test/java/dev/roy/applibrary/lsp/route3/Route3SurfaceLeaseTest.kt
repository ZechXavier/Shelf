package dev.roy.applibrary.lsp.route3

import dev.roy.applibrary.lsp.route3.Route3SurfaceLease.Parent
import org.junit.Assert.*
import org.junit.Test

class Route3SurfaceLeaseTest {
    private class Child(var parent: Parent = Parent.Detached)
    private class Fake : Route3SurfaceLease.Slot<Child> {
        var available = true
        var authorized = true
        var authorize: () -> Boolean = { authorized }
        var attach: (Child) -> Unit = { it.parent = Parent.Slot }
        var detach: (Child) -> Unit = { it.parent = Parent.Detached }
        var additions = 0
        val removals = mutableListOf<Child>()
        val hidden = mutableListOf<Child>()
        val lease = Route3SurfaceLease(this) { authorize() }

        override fun usable() = available
        override fun parentOf(view: Child) = view.parent
        override fun attach(view: Child) { additions++; attach.invoke(view) }
        override fun detach(view: Child) { removals += view; detach.invoke(view) }
        override fun hide(view: Child) { hidden += view }
    }

    @Test fun detachedOrUnapprovedHostDoesNotCreateAView() {
        val fake = Fake()
        fake.available = false
        assertNull(fake.lease.mount { error("unexpected factory") })
        fake.available = true
        fake.authorized = false
        assertNull(fake.lease.mount { error("unexpected factory") })
        assertEquals(0, fake.additions)
    }

    @Test fun disposeInsideAddCanBeFollowedByLateAttachmentButCannotLeakIt() {
        val fake = Fake()
        val view = Child()
        fake.attach = {
            assertNull(fake.lease.mount { error("nested mount") })
            fake.lease.dispose()
            it.parent = Parent.Slot
        }
        assertNull(fake.lease.mount { view })
        assertEquals(Parent.Detached, view.parent)
        assertEquals(listOf(view), fake.removals)
        assertNull(fake.lease.mount { error("disposed slot reopened") })
    }

    @Test fun attachThatThrowsAfterAddingOnlyRollsBackTheAttemptedChild() {
        val fake = Fake()
        val view = Child()
        val existing = Child(Parent.Slot)
        val failure = IllegalStateException("after add")
        fake.attach = { it.parent = Parent.Slot; throw failure }
        assertNull(fake.lease.mount { view })
        assertSame(failure, fake.lease.lastFailure)
        assertEquals(listOf(view), fake.removals)
        assertEquals(Parent.Slot, existing.parent)
        assertEquals(Parent.Detached, view.parent)
    }

    @Test fun lostFocusAfterAddingDoesNotPublishALease() {
        val fake = Fake()
        val view = Child()
        fake.attach = { it.parent = Parent.Slot; fake.available = false }
        assertNull(fake.lease.mount { view })
        assertEquals(listOf(view), fake.removals)
    }

    @Test fun reentrantAuthorizationCannotUnpublishThenReturnAnOldView() {
        val fake = Fake()
        val view = Child()
        val ticket = requireNotNull(fake.lease.mount { view })
        fake.authorize = {
            assertNull(fake.lease.current(ticket))
            assertTrue(fake.lease.unmount(ticket))
            true
        }
        assertNull(fake.lease.current(ticket))
        assertEquals(listOf(view), fake.removals)
    }

    @Test fun removalFailureMasksShelfAndRetainsCleanupWithoutAllowingAnotherMount() {
        val fake = Fake()
        val view = Child()
        val ticket = requireNotNull(fake.lease.mount { view })
        val failure = IllegalStateException("OEM remove failed")
        fake.detach = {
            assertNull(fake.lease.current(ticket))
            assertNull(fake.lease.mount { error("reentered from remove") })
            throw failure
        }
        assertFalse(fake.lease.unmount(ticket))
        assertEquals(listOf(view), fake.hidden)
        assertSame(failure, fake.lease.lastFailure)
        assertFalse(fake.lease.unmount(ticket))
        assertNull(fake.lease.mount { error("quarantined slot reopened") })
        fake.detach = { it.parent = Parent.Detached }
        fake.lease.dispose(); fake.lease.dispose()
        assertEquals(listOf(view, view), fake.removals)
        assertEquals(Parent.Detached, view.parent)
    }

    @Test fun alreadyParentedAndReparentedChildrenAreNotTakenOrHidden() {
        val fake = Fake()
        assertNull(fake.lease.mount { Child(Parent.Other) })
        assertEquals(0, fake.additions)
        val view = Child()
        val ticket = requireNotNull(fake.lease.mount { view })
        view.parent = Parent.Other
        assertNull(fake.lease.current(ticket))
        assertTrue(fake.lease.unmount(ticket))
        assertTrue(fake.removals.isEmpty())
        assertTrue(fake.hidden.isEmpty())
    }

    @Test fun ticketCannotNameAnotherSurfaceOrAReplacementChild() {
        val a = Fake(); val b = Fake()
        val old = requireNotNull(a.lease.mount { Child() })
        val other = requireNotNull(b.lease.mount { Child() })
        assertNull(a.lease.current(other))
        assertFalse(a.lease.unmount(other))
        assertTrue(a.lease.unmount(old))
        val replacement = Child()
        val next = requireNotNull(a.lease.mount { replacement })
        assertFalse(a.lease.unmount(old))
        assertSame(replacement, a.lease.current(next))
    }

    @Test fun sessionPauseDuringAttachReleasesOnlyShelfWithoutLateCommit() {
        val fake = Fake()
        val child = Child()
        val window = Any()
        var mounted: Route3SurfaceLease.Ticket? = null
        lateinit var session: Route3Session
        session = Route3Session(window, object : Route3Session.Host {
            override fun prepare(token: Route3Session.Token) {
                mounted = fake.lease.mount { child }
                session.onPrepared(token, mounted != null)
            }
            override fun preview(token: Route3Session.Token, progress: Float) = Unit
            override fun commit(token: Route3Session.Token) = error("late commit")
            override fun cancel(token: Route3Session.Token) = Unit
            override fun release(token: Route3Session.Token, reason: Route3Session.ReleaseReason) { fake.lease.dispose() }
            override fun closeLayer(token: Route3Session.Token, layer: Route3Session.Layer) = Unit
        })
        fake.attach = { session.onPause(); it.parent = Parent.Slot }
        session.setEnabled(true)
        assertNull(session.authorizeEntry(window))
        assertEquals(0, fake.additions)
        assertTrue(session.onFirstHomePresented(window))
        val ticket = requireNotNull(session.authorizeEntry(window))
        assertNull(session.begin(window, ticket, hostIdle = true))
        assertEquals(Route3Session.Phase.Disposed, session.phase)
        assertNull(session.token)
        assertEquals(listOf(child), fake.removals)
        assertEquals(Parent.Detached, child.parent)
    }
}
