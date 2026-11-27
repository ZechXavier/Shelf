package dev.roy.applibrary.lsp.route3.ui

import org.junit.Assert.*
import org.junit.Test

class Route3UiModelsTest {
    private data class AppKey(val id: Int)
    private val first = Route3UiApp(AppKey(1), "Alpha Notes")
    private val second = Route3UiApp(AppKey(2), "Beta Tools")

    @Test fun snapshotsCopyInputsAndRetainOpaqueTypedKey() {
        val apps = mutableListOf(first, second)
        val keys = mutableListOf<Any>(first.key)
        val groups = mutableListOf(Route3UiCategory("group", "Tools", keys))
        val snapshot = Route3UiSnapshot(apps, groups)
        apps.clear(); keys.clear(); groups.clear()
        assertEquals(2, snapshot.apps.size)
        val row = snapshot.rows("group", false, "")!!.single() as Route3UiRow.App
        assertSame(first.key, row.app.key)
        assertEquals(1, snapshot.categories.single().appKeys.size)
    }

    @Test fun overviewAndExpansionUseOnlySuppliedGroups() {
        val snapshot = Route3UiSnapshot(listOf(first, second), listOf(
            Route3UiCategory("one", "One", listOf(first.key)),
            Route3UiCategory("two", "Two", listOf(second.key)),
        ))
        assertEquals(2, snapshot.rows(null, false, "")!!.size)
        assertEquals(listOf(Route3UiRow.App(second)), snapshot.rows("two", false, ""))
        assertTrue(snapshot.rows("unknown", false, "")!!.all { it is Route3UiRow.Category })
    }

    @Test fun searchMatchesAllWordsAcrossEntireSuppliedDataset() {
        val snapshot = Route3UiSnapshot(listOf(first, second), listOf(Route3UiCategory("one", "One", listOf(first.key))))
        assertEquals(listOf(Route3UiRow.App(first)), snapshot.rows(null, true, "  NOTES alpha "))
        assertEquals(listOf(Route3UiRow.App(second)), snapshot.rows(null, true, "Beta"))
        assertEquals(2, snapshot.rows(null, true, "   ")!!.size)
        assertTrue(snapshot.rows(null, true, "unmatched")!!.isEmpty())
    }

    @Test fun cancellationCannotPublishPartialResults() {
        val snapshot = Route3UiSnapshot(List(1_000) { Route3UiApp(AppKey(it), "App $it") }, emptyList())
        var visits = 0
        assertNull(snapshot.rows(null, true, "App") { ++visits > 4 })
        assertTrue(visits < 1_000)
    }

    @Test fun invalidGroupsOrDuplicateKeysAreRejectedWithoutSilentClipping() {
        assertTrue(runCatching { Route3UiSnapshot(listOf(first, first), emptyList()) }.isFailure)
        assertTrue(runCatching { Route3UiSnapshot(listOf(first), listOf(Route3UiCategory("one", "One", listOf("unknown")))) }.isFailure)
        assertTrue(runCatching { Route3UiSnapshot(listOf(first), List(2) { Route3UiCategory("same", "Group", listOf(first.key)) }) }.isFailure)
        assertTrue(runCatching { Route3UiSnapshot(listOf(first), listOf(Route3UiCategory("one", "One", listOf(first.key, first.key)))) }.isFailure)
    }

    @Test fun manyAppsDoNotChangeNumberOfOverviewRows() {
        val apps = List(20_000) { Route3UiApp(AppKey(it), "Item $it") }
        val snapshot = Route3UiSnapshot(apps, listOf(Route3UiCategory("all", "All", apps.map { it.key })))
        assertEquals(1, snapshot.rows(null, false, "")!!.size)
        assertEquals(20_000, snapshot.rows("all", false, "")!!.size)
    }
}
