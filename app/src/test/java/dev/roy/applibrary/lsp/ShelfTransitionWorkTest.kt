package dev.roy.applibrary.lsp

import org.junit.Assert.*
import org.junit.Test

class ShelfTransitionWorkTest {
    @Test fun modelNotificationsAreDeferredAndCoalesceWithoutLosingNewRevision() {
        val models = ShelfModelRevisions()
        assertNull(models.next(safeToBind = false))
        models.invalidate()
        models.invalidate()
        val binding = models.next(safeToBind = true)!!
        assertEquals(3L, binding)
        models.invalidate() // Another OEM publication while this binding is already in flight.
        models.applied(binding)
        assertNull(models.next(safeToBind = false))
        assertEquals(4L, models.next(safeToBind = true))
        models.applied(4L)
        assertNull(models.next(safeToBind = true))
    }

    @Test fun nativeCommitWritesOnlyOnceAndRejectsSynchronousReentry() {
        val desktop = Any()
        val shelf = Any()
        var state = desktop
        var calls = 0
        val commit = ShelfHostCommit<Any>()
        assertTrue(commit.to(shelf, { state }) {
            calls++
            assertFalse(commit.to(desktop, { state }) { fail("nested commit") })
            state = it
        })
        assertTrue(commit.to(shelf, { state }) { fail("already visible") })
        assertEquals(1, calls)
        assertTrue(commit.to(desktop, { state }) { state = it })
    }

    @Test fun nativeFailureClearsTheCommitGuardWithoutPublishingFakeSuccess() {
        val owner = ShelfHostCommit<Any>()
        val desktop = Any()
        val shelf = Any()
        var state = desktop
        assertFalse(owner.to(shelf, { state }) {})
        try {
            owner.to(shelf, { state }) { error("OEM failed") }
            fail("expected OEM failure")
        } catch (_: IllegalStateException) { }
        assertTrue(owner.to(shelf, { state }) { state = it })
    }

    @Test fun returnCanAttemptRecoveryOnlyOncePerLaunch() {
        val returns = ShelfReturnSession<String>()
        val first = returns.begin("one", 100L, false)!!
        returns.pause()
        assertSame(first, returns.returning())
        assertTrue(first.takeRecovery())
        assertFalse(first.takeRecovery())
        returns.clear(first)
        assertTrue(returns.begin("two", 200L, false)!!.takeRecovery())
    }
}
