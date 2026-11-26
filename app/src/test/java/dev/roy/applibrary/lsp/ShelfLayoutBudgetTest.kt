package dev.roy.applibrary.lsp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelfLayoutBudgetTest {
    @Test fun alternatingNativeGeometryCannotKeepSchedulingLayout() {
        val budget = ShelfLayoutBudget<String>(quietMs = 200)
        repeat(4) { assertTrue(budget.take(if (it % 2 == 0) "A" else "B", false, it * 16L)) }
        for (frame in 4..100) {
            assertFalse(budget.take(if (frame % 2 == 0) "A" else "B", false, frame * 16L))
        }
        assertTrue(budget.take("A", false, 2_000L))
    }
    @Test fun unchangedGlobalLayoutsDoNotTriggerAnotherApply() {
        val budget = ShelfLayoutBudget<String>()
        assertTrue(budget.take("geometry", correction = false))
        repeat(500) { assertFalse(budget.take("geometry", correction = false)) }
        assertTrue(budget.take("ime-insets-changed", correction = false))
    }

    @Test fun nativePaddingFeedbackStopsAndGeometryOrNewEntryRearms() {
        val budget = ShelfLayoutBudget<Int>()
        assertTrue(budget.take(1, correction = true))
        assertTrue(budget.take(1, correction = true))
        repeat(500) { assertFalse(budget.take(1, correction = true)) }
        assertTrue(budget.take(2, correction = true))
        assertTrue(budget.take(2, correction = true))
        budget.reset()
        assertTrue(budget.take(2, correction = true))
    }
}
