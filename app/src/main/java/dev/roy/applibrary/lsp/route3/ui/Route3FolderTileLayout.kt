package dev.roy.applibrary.lsp.route3.ui

/** Overview geometry roles from the approved reference, independent of icon materials and View.
 * Cells are in logical start-to-end, row-major order; a renderer owns RTL and accessible hitboxes. */
internal object Route3FolderTileLayout {
    sealed interface Cell {
        data class AppShortcut(val appKey: Any) : Cell
        data class OpenCategory(val categoryKey: Any, val previewKeys: List<Any>) : Cell
        data object Empty : Cell
    }

    const val rowGapDp = 12
    const val maxBoardDp = 208
    const val minTargetDp = 48
    private const val minTileDp = 132

    fun columns(widthDp: Float, fontScale: Float): Int =
        if (widthDp.isFinite() && widthDp >= 2 * minTileDp + rowGapDp && fontScale in 0f..1.4f) 2 else 1

    fun rows(categories: List<Route3UiCategory>, columns: Int): List<List<Route3UiCategory>> {
        require(columns in 1..2)
        return categories.chunked(columns)
    }

    fun cells(category: Route3UiCategory): List<Cell> {
        val keys = category.appKeys
        if (keys.size <= 4) {
            return List(4) { index -> keys.getOrNull(index)?.let(Cell::AppShortcut) ?: Cell.Empty }
        }
        return listOf(
            Cell.AppShortcut(keys[0]), Cell.AppShortcut(keys[1]), Cell.AppShortcut(keys[2]),
            Cell.OpenCategory(category.key, keys.subList(3, minOf(7, keys.size)).toList()),
        )
    }
}
