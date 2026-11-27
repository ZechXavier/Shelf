package dev.roy.applibrary.lsp.route3.ui

import dev.roy.applibrary.lsp.route3.ui.Route3FolderTileLayout.Cell
import org.junit.Assert.assertEquals
import org.junit.Test

class Route3FolderTileLayoutTest {
    @Test fun narrowWidthAndLargeTextUseOneColumn() {
        assertEquals(1, Route3FolderTileLayout.columns(275.9f, 1f))
        assertEquals(2, Route3FolderTileLayout.columns(276f, 1f))
        assertEquals(1, Route3FolderTileLayout.columns(360f, 1.5f))
        assertEquals(1, Route3FolderTileLayout.columns(Float.NaN, 1f))
    }

    @Test fun oddNumberOfGroupsPreservesOrderWithoutAFakeCategory() {
        val groups = List(5) { Route3UiCategory(it, "Group $it", emptyList()) }
        assertEquals(listOf(groups.take(2), groups.subList(2, 4), listOf(groups[4])), Route3FolderTileLayout.rows(groups, 2))
        assertEquals(groups.map { listOf(it) }, Route3FolderTileLayout.rows(groups, 1))
    }

    @Test fun upToFourIconsAreDirectAndEmptyCellsStayEmpty() {
        for (count in 0..4) {
            val category = Route3UiCategory("group", "Group", (0 until count).toList())
            val expected = List(4) { i -> if (i < count) Cell.AppShortcut(i) else Cell.Empty }
            assertEquals(expected, Route3FolderTileLayout.cells(category))
        }
    }

    @Test fun overflowUsesOneCategoryEntryInsteadOfSeparateSmallAppTargets() {
        for (count in 5..12) {
            val category = Route3UiCategory("group", "Group", (0 until count).toList())
            assertEquals(listOf(Cell.AppShortcut(0), Cell.AppShortcut(1), Cell.AppShortcut(2),
                Cell.OpenCategory("group", (3 until minOf(7, count)).toList())), Route3FolderTileLayout.cells(category))
        }
    }

    @Test fun previewLimitDoesNotTruncateTheExpandedCategory() {
        val apps = List(12) { i -> Route3UiApp(i, "App $i") }
        val category = Route3UiCategory("group", "Group", apps.map { it.key })
        val snapshot = Route3UiSnapshot(apps, listOf(category))
        assertEquals(4, Route3FolderTileLayout.cells(category).size)
        assertEquals(apps.map(Route3UiRow::App), snapshot.rows("group", false, ""))
    }
}
