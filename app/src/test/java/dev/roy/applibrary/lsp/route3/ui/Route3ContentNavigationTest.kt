package dev.roy.applibrary.lsp.route3.ui

import org.junit.Assert.*
import org.junit.Test

class Route3ContentNavigationTest {
    private val key = "tools"
    private val oldApp = Route3UiApp("old", "Old notes")
    private val newApp = Route3UiApp("new", "New notes")
    private val old = category("Tools", oldApp)
    private val refresh = Route3ContentData.Refreshing("Loading")

    private fun category(label: String, app: Route3UiApp) = Route3UiCategory(key, label, listOf(app.key))
    private fun ready(group: Route3UiCategory, app: Route3UiApp) = Route3ContentData.Ready(Route3UiSnapshot(listOf(app), listOf(group)))

    @Test fun pendingRefreshPreservesOnlyNavigationAndUpdatesToNewGroupTitle() {
        val navigation = Route3ContentNavigation()
        navigation.expand(old)
        navigation.onDataChanged(refresh)
        assertEquals(Route3ContentBack.CategoryClosed, navigation.top)
        assertEquals(key, navigation.category?.key)
        val next = ready(category("Tools updated", newApp), newApp)
        navigation.onDataChanged(next)
        assertEquals(Route3ContentNavigation.Category(key, "Tools updated"), navigation.category)
        assertEquals(listOf(Route3UiRow.App(newApp)), next.snapshot.rows(navigation.category?.key, false, ""))
        assertFalse(next.snapshot.byKey.containsKey(oldApp.key))
    }

    @Test fun searchStaysAboveTheSameCategoryAcrossMultipleRefreshes() {
        val navigation = Route3ContentNavigation()
        navigation.expand(old)
        navigation.enterSearch()
        repeat(3) { navigation.onDataChanged(refresh) }
        val next = ready(category("Tools", newApp), newApp)
        navigation.onDataChanged(next)
        assertEquals(Route3ContentBack.SearchClosed, navigation.top)
        assertEquals(listOf(Route3UiRow.App(newApp)), next.snapshot.rows(null, navigation.searching, "notes"))
        navigation.exitSearch()
        assertEquals(Route3ContentBack.CategoryClosed, navigation.top)
    }

    @Test fun returnToOverviewWhileRefreshingDoesNotReopenTheCategory() {
        val navigation = Route3ContentNavigation()
        navigation.expand(old); navigation.enterSearch(); navigation.onDataChanged(refresh)
        navigation.exitSearch()
        assertEquals(Route3ContentBack.CategoryClosed, navigation.top)
        navigation.collapse()
        navigation.onDataChanged(ready(category("Tools", newApp), newApp))
        assertEquals(Route3ContentBack.None, navigation.top)
    }

    @Test fun terminalFailureEmptyOrRemovedCategoryCannotRestoreOldLayer() {
        val noGroup = Route3ContentData.Ready(Route3UiSnapshot(listOf(newApp), emptyList()))
        for (terminal in listOf(noGroup, Route3ContentData.Empty("No apps"), Route3ContentData.Unavailable("Read failed"))) {
            val navigation = Route3ContentNavigation()
            navigation.expand(old); navigation.enterSearch(); navigation.onDataChanged(refresh)
            navigation.onDataChanged(terminal)
            assertNull(navigation.category)
            assertTrue(navigation.searching)
            navigation.exitSearch()
            navigation.onDataChanged(ready(category("Tools", newApp), newApp))
            assertEquals(Route3ContentBack.None, navigation.top)
        }
    }

    @Test fun disposalClearsBothLocalLayersAndDoesNotAcceptLabelOnlyMatch() {
        val navigation = Route3ContentNavigation()
        navigation.expand(old)
        navigation.onDataChanged(ready(Route3UiCategory("other", old.label, listOf(newApp.key)), newApp))
        assertNull(navigation.category)
        navigation.expand(old); navigation.enterSearch(); navigation.reset()
        assertEquals(Route3ContentBack.None, navigation.top)
    }
}
