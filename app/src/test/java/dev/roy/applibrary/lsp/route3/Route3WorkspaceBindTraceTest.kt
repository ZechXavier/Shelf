package dev.roy.applibrary.lsp.route3

import dev.roy.applibrary.lsp.route3.catalog.Route3NativeIconSample.Scope
import org.junit.Assert.*
import org.junit.Test

class Route3WorkspaceBindTraceTest {
    private class Fixture {
        val scope = Scope(1, 2, 3, 4, 0, 400)
        val view = Any()
        val item = Any()
        val cell = Any()
        val drawable = Any()
        var time = 100L
        var current: Scope? = scope
        var actualDrawable: Any? = drawable
        var actualCell: Any? = cell
        var laidOut = true
        var reads = 0
        var captures = 0
        val trace = Route3WorkspaceBindTrace<Any>(scope, { time })
        fun observe(original: () -> Int = { 123 }): Int =
            trace.observe(view, item, cell, { current }, { reads++; actualDrawable }, original)
        fun take(): Long? = trace.take({ current }, { observed, originalItem, parent, originalDrawable ->
            observed === view && originalItem === item && parent === actualCell && originalDrawable === actualDrawable
        }, { laidOut }) { _, _, call -> captures++; call }
    }

    @Test fun recordsOnlyAfterOriginalReturnsAndConsumesOnceAfterLayout() {
        val f = Fixture(); f.laidOut = false
        assertEquals(123, f.observe { assertEquals(0, f.reads); assertNull(f.take()); 123 })
        assertEquals(1, f.reads)
        assertNull(f.take())
        f.laidOut = true
        assertEquals(1L, f.take())
        assertNull(f.take())
        assertEquals(1, f.captures)
    }

    @Test fun originalFailureIsUnchangedAndInvalidatesPreviouslyBoundReceiver() {
        val f = Fixture(); f.observe()
        val fault = IllegalStateException("native failure")
        assertSame(fault, runCatching { f.observe { throw fault } }.exceptionOrNull())
        assertNull(f.take())
        assertEquals(1, f.reads)
    }

    @Test fun queuedRecordRejectsDrawableCellAndAppearanceChanges() {
        val changes = listOf<(Fixture) -> Unit>({ it.actualDrawable = Any() }, { it.actualCell = Any() },
            { it.current = it.scope.copy(appearance = 5) }, { it.current = it.scope.copy(window = 8) })
        for (change in changes) {
            val f = Fixture(); f.observe(); change(f)
            assertNull(f.take())
            assertEquals(0, f.captures)
        }
    }

    @Test fun unrelatedBindsDoNotDisplaceTheOneMatchingReceiver() {
        val f = Fixture(); f.observe()
        f.trace.observe(Any(), Any(), Any(), { f.scope }, { error("already have candidate") }) { Unit }
        assertEquals(1L, f.take())
    }

    @Test fun nullItemOnSameViewInvalidatesOldRecordWithoutReadingDrawable() {
        val f = Fixture(); f.observe()
        assertEquals(7, f.trace.observe(f.view, null, f.cell, { f.scope }, { error("missing item") }) { 7 })
        assertNull(f.take())
        assertEquals(1, f.reads)
    }

    @Test fun nestedOriginalNeverPublishesAmbiguousRecord() {
        val f = Fixture()
        assertEquals(321, f.observe { assertEquals(123, f.observe()); 321 })
        assertEquals(0, f.reads)
        assertNull(f.take())
    }

    @Test fun layoutTimeoutOrClockRollbackNeverReportsAnOldRecord() {
        for (time in listOf(99L, 850L)) {
            val f = Fixture(); f.observe(); f.time = time
            assertNull(f.take())
            f.time = 100L
            assertNull(f.take())
        }
    }

    @Test fun mismatchingSecondScopeReadDoesNotTransfer() {
        val f = Fixture(); f.observe()
        var reads = 0
        assertNull(f.trace.take({ if (++reads == 1) f.scope else null }, { _, _, _, _ -> true }, { true }) { _, _, _ ->
            error("scope changed before transfer")
        })
        assertNull(f.take())
    }
}
