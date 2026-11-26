package dev.roy.applibrary.lsp.route2

/** Identity of the native holder binding. Equality deliberately uses object identity. */
internal class CategoryBinding(val holder: Any, val recycler: Any, val adapter: Any, val model: Any, val rows: Any) {
    fun matches(other: CategoryBinding): Boolean = holder === other.holder && recycler === other.recycler && adapter === other.adapter &&
        model === other.model && rows === other.rows
}

/** Owns one page selection only while the exact native binding and expected page remain current. */
internal class CategoryPageLease(val binding: CategoryBinding, val originalPage: Int) {
    private var expectedPage = originalPage
    private var changedPage = false
    private var valid = true

    fun canWrite(current: CategoryBinding, page: Int): Boolean {
        if (!valid) return false
        if (!binding.matches(current) || page != expectedPage) valid = false
        return valid
    }

    /** Call before the native write because its callback may synchronously invalidate ownership. */
    fun willSelectCategory() {
        expectedPage = 1
        if (originalPage != 1) changedPage = true
    }

    fun ownsSelection(current: CategoryBinding, page: Int): Boolean =
        canWrite(current, page) && expectedPage == 1

    fun restoreTarget(current: CategoryBinding, page: Int): Int? =
        if (changedPage && ownsSelection(current, page)) originalPage else null

    fun invalidate() { valid = false }
}
