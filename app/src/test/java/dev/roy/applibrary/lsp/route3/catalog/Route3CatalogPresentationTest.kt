package dev.roy.applibrary.lsp.route3.catalog

import dev.roy.applibrary.lsp.route3.ui.Route3UiApp
import dev.roy.applibrary.lsp.route3.ui.Route3UiRow
import org.junit.Assert.*
import org.junit.Test

class Route3CatalogPresentationTest {
    private data class Key(val component: String, val profile: String)
    private data class Entry(val key: Key, val label: String)
    private val personal = Entry(Key("notes/Main", "personal"), "Notes")
    private val work = personal.copy(key = personal.key.copy(profile = "work"))
    private val files = Entry(Key("files/Main", "personal"), "Files")

    private fun project(entries: List<Entry>) = Route3CatalogPresentation.ready(
        entries, "Current profile", "Other visible profiles", { Route3UiApp(it.key, it.label) }, { it.key.profile == "personal" },
    )

    @Test fun identicalComponentsInDifferentProfilesRemainSeparateAndSearchable() {
        val result = project(listOf(personal, work, files))
        assertEquals(listOf("Current profile", "Other visible profiles"), result.categories.map { it.label })
        assertEquals(listOf(personal.key, files.key), result.categories[0].appKeys)
        assertEquals(listOf(work.key), result.categories[1].appKeys)
        val found = result.rows(null, true, "notes")!!.map { (it as Route3UiRow.App).app.key }
        assertEquals(listOf(personal.key, work.key), found)
    }

    @Test fun removedProfileLeavesNoRowsOrCategoryInTheNextSnapshot() {
        val previous = project(listOf(personal, work))
        val updated = project(listOf(personal))
        assertEquals(previous.categories.first().key, updated.categories.single().key)
        assertNull(updated.category(previous.categories.last().key))
        assertEquals(listOf(personal.key), updated.apps.map { it.key })
        assertTrue(project(emptyList()).categories.isEmpty())
    }
}
