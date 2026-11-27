package dev.roy.applibrary.lsp.route2

/** Diagnostic evidence only. A visible view tree is not evidence of SurfaceFlinger presentation. */
internal object Route2CategoryEvidence {
    enum class Binding(val code: Long) {
        Unavailable(0), OwnerChanged(1), WorkTabs(2), NotBound(3), Bound(4), LaidOut(5),
    }
    enum class Data(val code: Long) {
        NotInspected(0), NoRealItems(1), StaleOrRestricted(2), Unknown(3), Candidate(4),
    }
    enum class Page(val code: Int) {
        NotConfirmed(0), SelectedButNotVisible(1), VisibleGeometry(2),
    }

    data class Input(
        val sameOwner: Boolean,
        val workTabs: Boolean,
        val expectedCategory: Boolean,
        val bound: Boolean,
        val laidOut: Boolean,
        val stableExpandedDrawer: Boolean,
        val selectedCategory: Boolean,
        val categoryHasVisibleGeometry: Boolean,
        val candidate: Data,
    )
    data class Report(val binding: Binding, val data: Data, val page: Page)

    fun settledPage(current: Int, next: Int, moving: Boolean, scroll: Int, anchor: Int,
                    activeMatchesCategory: Boolean): Boolean =
        current == 1 && next == 1 && !moving && scroll == anchor && activeMatchesCategory

    fun summarize(input: Input?): Report {
        fun noView(binding: Binding) = Report(binding, Data.NotInspected, Page.NotConfirmed)
        input ?: return noView(Binding.Unavailable)
        if (!input.sameOwner) return noView(Binding.OwnerChanged)
        if (input.workTabs) return noView(Binding.WorkTabs)
        if (!input.expectedCategory || !input.bound) return noView(Binding.NotBound)
        val binding = if (input.laidOut) Binding.LaidOut else Binding.Bound
        if (!input.stableExpandedDrawer) return noView(binding)
        val page = when {
            !input.selectedCategory -> Page.NotConfirmed
            input.laidOut && input.categoryHasVisibleGeometry -> Page.VisibleGeometry
            else -> Page.SelectedButNotVisible
        }
        return Report(binding, input.candidate, page)
    }
}
