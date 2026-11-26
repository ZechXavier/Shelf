package dev.roy.applibrary.lsp.route2

import org.junit.Assert.*
import org.junit.Test

class CategoryPageLeaseTest {
    private val holder = Any()
    private val recycler = Any()
    private val adapter = Any()
    private val model = Any()
    private val rows = Any()
    private fun binding() = CategoryBinding(holder, recycler, adapter, model, rows)

    @Test fun onlyShelfChangedPageMayBeRestored() {
        val lease = CategoryPageLease(binding(), 0)
        assertNull(lease.restoreTarget(binding(), 0))
        lease.willSelectCategory()
        assertTrue(lease.ownsSelection(binding(), 1))
        assertEquals(0, lease.restoreTarget(binding(), 1))
        assertNull(CategoryPageLease(binding(), 1).restoreTarget(binding(), 1))
    }

    @Test fun holderOrRecyclerAdapterAndModelOrRowsReplacementRevokesLease() {
        val replaced = listOf(
            CategoryBinding(Any(), recycler, adapter, model, rows),
            CategoryBinding(holder, Any(), adapter, model, rows),
            CategoryBinding(holder, recycler, Any(), model, rows),
            CategoryBinding(holder, recycler, adapter, Any(), rows),
            CategoryBinding(holder, recycler, adapter, model, Any()),
        )
        for (newBinding in replaced) {
            val lease = CategoryPageLease(binding(), 0)
            lease.willSelectCategory()
            assertFalse(lease.ownsSelection(newBinding, 1))
            assertNull(lease.restoreTarget(newBinding, 1))
        }
    }

    @Test fun externalPageChangeDoesNotGetOverwritten() {
        val lease = CategoryPageLease(binding(), 0)
        lease.willSelectCategory()
        assertFalse(lease.canWrite(binding(), 0))
        assertNull(lease.restoreTarget(binding(), 0))
        assertFalse(lease.ownsSelection(binding(), 1)) // observed replacement cannot regain ownership
        lease.invalidate()
        assertNull(lease.restoreTarget(binding(), 1))
    }

    @Test fun reentrantInvalidationRevokesSelectionImmediately() {
        val lease = CategoryPageLease(binding(), 0)
        lease.willSelectCategory()
        lease.invalidate()
        assertFalse(lease.ownsSelection(binding(), 1))
        assertFalse(lease.canWrite(binding(), 1))
    }
}
