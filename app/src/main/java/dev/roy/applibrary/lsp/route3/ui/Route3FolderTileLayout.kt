package dev.roy.applibrary.lsp.route3.ui

/** Overview geometry roles from the approved reference, independent of icon materials and View.
 * Cells are in logical start-to-end, row-major order; a renderer owns RTL and accessible hitboxes. */
internal object Route3FolderTileLayout {
    sealed interface Cell {
        data class AppShortcut(val appKey: Any) : Cell
        data class OpenCategory(val categoryKey: Any, val previewKeys: List<Any>) : Cell
        data object Empty : Cell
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
