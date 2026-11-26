package dev.roy.applibrary.lsp

import org.junit.Assert.*
import org.junit.Test

class ShelfReturnSessionTest {
    @Test fun unrelatedPauseDoesNotCreateReturn() {
        val state = ShelfReturnSession<String>()
        state.pause()
        assertFalse(state.retainsPanel)
        assertNull(state.returning())
    }

    @Test fun duplicateLaunchDoesNotReplaceSourceAndFailedLaunchDoesNotHoldPanel() {
        val state = ShelfReturnSession<String>()
        val launch = state.begin("original", 10L, true)!!
        assertNull(state.begin("duplicate", 11L, false))
        assertSame(launch, state.current)
        assertFalse(state.retainsPanel)
        assertTrue(state.clear(launch))
        state.confirm(launch)
        state.pause()
        assertFalse(state.retainsPanel)
    }

    @Test fun thresholdIsSampledOnceAndEqualityKeepsExpanded() {
        val state = ShelfReturnSession<String>()
        val launch = state.begin("app", 10L, true)!!
        state.confirm(launch)
        assertTrue(state.retainsPanel)
        assertNull(state.returning())
        state.pause()
        assertSame(launch, state.returning())
        assertEquals(ShelfReturnSession.FolderTarget.Expanded, launch.freezeTarget(5_010L, 5_000L, true))
        assertEquals(ShelfReturnSession.FolderTarget.Expanded, launch.freezeTarget(5_011L, 1L, false))
        assertTrue(state.clear(launch))
        assertNull(state.returning())
    }

    @Test fun zeroExpiredDetachedOrNoFolderUsesGrid() {
        fun check(now: Long, threshold: Long, attached: Boolean, folder: Boolean = true) {
            val state = ShelfReturnSession<String>()
            val launch = state.begin("app", 10L, folder)!!
            state.pause() // Native void callback is confirmed by leaving Launcher.
            assertSame(launch, state.returning())
            assertEquals(ShelfReturnSession.FolderTarget.Grid, launch.freezeTarget(now, threshold, attached))
        }
        check(10L, 0L, true)
        check(5_011L, 5_000L, true)
        check(20L, 5_000L, false)
        check(20L, 5_000L, true, folder = false)
    }

    @Test fun staleCompletionCannotEndNewLaunch() {
        val state = ShelfReturnSession<String>()
        val first = state.begin("first", 0L, false)!!
        assertTrue(state.clear(first))
        val next = state.begin("next", 5L, false)!!
        assertFalse(state.clear(first))
        assertSame(next, state.current)
    }
}
