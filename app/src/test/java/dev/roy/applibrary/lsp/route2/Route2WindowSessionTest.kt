package dev.roy.applibrary.lsp.route2

import dev.roy.applibrary.lsp.LauncherCategoryPageRules.Direction.Enter
import dev.roy.applibrary.lsp.LauncherCategoryPageRules.Direction.Exit
import dev.roy.applibrary.lsp.route2.Route2WindowSession.Result
import org.junit.Assert.*
import org.junit.Test

class Route2WindowSessionTest {
    private val s = Route2WindowSession()
    private fun opened(id: Long = 1): Route2WindowSession.Attempt {
        val attempt = requireNotNull(s.begin(Enter, id))
        assertNull(s.begin(Enter, id))
        assertNull(s.entry)
        assertNull(requireNotNull(s.finish(attempt, Result.Committed, true)).cleanup)
        assertSame(attempt, s.entry)
        return attempt
    }

    @Test fun enterRequiresBothOemCompletionAndCurrentCategory() {
        val a = requireNotNull(s.begin(Enter, 1))
        val c = requireNotNull(s.finish(a, Result.Committed, false)?.cleanup)
        assertFalse(c.restoreIfOwned)
        assertNull(s.entry)
        assertFalse(s.eligible) // No new owner until the old content lease has been released.
        assertNull(s.begin(Enter, 2))
        s.released(c, success = true)
        opened(2)
    }

    @Test fun exitCancelRetainsMatchingEntryAndNativeCloseDiscardsIt() {
        val entry = opened()
        val leave = requireNotNull(s.begin(Exit, 2))
        assertNull(s.entry)
        assertNull(s.externalExit(entry))
        assertNull(requireNotNull(s.finish(leave, Result.Cancelled, true)).cleanup)
        assertSame(entry, s.entry)
        val c = requireNotNull(s.externalExit(entry))
        assertFalse(c.restoreIfOwned)
        s.released(c, true)
        assertNull(s.begin(Exit, 3))
        opened(4)
        assertNull(s.externalExit(entry))
    }

    @Test fun refusedOrCancelledEntryOnlyRestoresSourceWithLeaseGuard() {
        for (result in listOf(Result.Refused, Result.Cancelled)) {
            val a = requireNotNull(s.begin(Enter, 1))
            val c = requireNotNull(s.finish(a, result, false)?.cleanup)
            assertTrue(c.restoreIfOwned)
            assertNull(s.finish(a, Result.Committed, true))
            s.released(c, true)
        }
    }

    @Test fun committedExitReleasesAndReopensWithAnotherEpisode() {
        val entry = opened()
        val leave = requireNotNull(s.begin(Exit, 2))
        val c = requireNotNull(s.finish(leave, Result.Committed, false)?.cleanup)
        assertTrue(c.restoreIfOwned)
        s.released(c, true)
        val next = opened(1) // Repeated diagnostics are not authority.
        assertNull(s.finish(leave, Result.Uncertain, false))
        assertNull(s.externalExit(entry))
        assertSame(next, s.entry)
    }

    @Test fun cancelledExitWithLostCategoryDoesNotRestoreOemPage() {
        opened()
        val leave = requireNotNull(s.begin(Exit, 2))
        val c = requireNotNull(s.finish(leave, Result.Cancelled, false)?.cleanup)
        assertFalse(c.restoreIfOwned)
        s.released(c, true)
        assertNull(s.entry)
    }

    @Test fun uncertainOrFailedCleanupQuarantinesRatherThanRetrying() {
        for (result in listOf(Result.Cancelled, Result.Uncertain)) {
            val fresh = Route2WindowSession()
            val a = requireNotNull(fresh.begin(Enter, 1))
            val c = requireNotNull(fresh.finish(a, result, false)?.cleanup)
            assertEquals(result == Result.Cancelled, c.restoreIfOwned)
            fresh.released(c, success = result == Result.Uncertain)
            assertNull(fresh.begin(Enter, 2))
        }
    }

    @Test fun disposalDuringReleaseCannotResurrectWindow() {
        val a = requireNotNull(s.begin(Enter, 1))
        val c = requireNotNull(s.finish(a, Result.Cancelled, false)?.cleanup)
        assertTrue(s.dispose())
        s.released(c, true)
        assertTrue(s.ended)
        assertFalse(s.eligible)
        assertFalse(s.dispose())
        assertNull(s.finish(a, Result.Committed, true))
    }

    @Test fun foreignAttemptWithSameIdCannotFinishLiveWindow() {
        val a = requireNotNull(s.begin(Enter, 25))
        val external = requireNotNull(Route2WindowSession().begin(Enter, 25))
        assertNull(s.finish(external, Result.Uncertain, false))
        assertSame(a, s.active)
    }
}
