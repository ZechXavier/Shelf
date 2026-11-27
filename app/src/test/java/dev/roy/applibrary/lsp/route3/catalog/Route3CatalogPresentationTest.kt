package dev.roy.applibrary.lsp.route3.catalog

import android.content.pm.ApplicationInfo
import dev.roy.applibrary.lsp.route3.ui.Route3UiApp
import dev.roy.applibrary.lsp.route3.ui.Route3UiRow
import org.junit.Assert.*
import org.junit.Test

class Route3CatalogPresentationTest {
    private data class Key(val component: String, val profile: String)
    private data class Entry(val key: Key, val label: String, val group: CatalogCategory)
    private val personal = Entry(Key("notes/Main", "personal"), "Notes", CatalogCategory.Productivity)
    private val work = personal.copy(key = personal.key.copy(profile = "work"))
    private val files = Entry(Key("files/Main", "personal"), "Files", CatalogCategory.Productivity)
    private val media = Entry(Key("music/Main", "personal"), "Music", CatalogCategory.Media)
    private val other = Entry(Key("unknown/Main", "personal"), "Unknown", CatalogCategory.Other)

    private fun project(entries: List<Entry>, label: (CatalogCategory) -> String = { it.name }) = Route3CatalogPresentation.ready(
        entries, label, { Route3UiApp(it.key, it.label) }, Entry::group, { it.key.profile == "personal" },
    )

    @Test fun identicalComponentsInDifferentProfilesRemainSeparateAndSearchable() {
        val result = project(listOf(personal, work, files))
        assertEquals(listOf(CatalogCategory.Productivity, CatalogCategory.OtherProfiles), result.categories.map { it.key })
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

    @Test fun metadataCategoriesAreCoarseAndUnknownValuesGoToOther() {
        assertEquals(CatalogCategory.Social, CatalogCategory.fromPlatform(ApplicationInfo.CATEGORY_SOCIAL))
        assertEquals(CatalogCategory.Games, CatalogCategory.fromPlatform(ApplicationInfo.CATEGORY_GAME))
        assertEquals(CatalogCategory.Navigation, CatalogCategory.fromPlatform(ApplicationInfo.CATEGORY_MAPS))
        assertEquals(CatalogCategory.Productivity, CatalogCategory.fromPlatform(ApplicationInfo.CATEGORY_PRODUCTIVITY))
        assertEquals(CatalogCategory.News, CatalogCategory.fromPlatform(ApplicationInfo.CATEGORY_NEWS))
        assertEquals(CatalogCategory.Accessibility, CatalogCategory.fromPlatform(ApplicationInfo.CATEGORY_ACCESSIBILITY))
        for (i in listOf(ApplicationInfo.CATEGORY_AUDIO, ApplicationInfo.CATEGORY_VIDEO, ApplicationInfo.CATEGORY_IMAGE)) {
            assertEquals(CatalogCategory.Media, CatalogCategory.fromPlatform(i))
        }
        for (i in listOf(ApplicationInfo.CATEGORY_UNDEFINED, Int.MAX_VALUE)) {
            assertEquals(CatalogCategory.Other, CatalogCategory.fromPlatform(i))
        }
    }

    @Test fun multipleCardsKeepStableKeysAndPreserveRepositoryOrderWithinEachCard() {
        val result = project(listOf(personal, work, other, files, media)) { "localized:${it.name}" }
        assertEquals(listOf(CatalogCategory.Media, CatalogCategory.Productivity, CatalogCategory.Other, CatalogCategory.OtherProfiles), result.categories.map { it.key })
        assertEquals(listOf(personal.key, files.key), result.category(CatalogCategory.Productivity)?.appKeys)
        assertEquals(result.apps.map { it.key }.toSet(), result.categories.flatMap { it.appKeys }.toSet())
        assertEquals(result.apps.size, result.categories.sumOf { it.appKeys.size })
        assertEquals(result.categories.size, result.rows(null, false, "")!!.size)
        assertEquals("localized:OtherProfiles", result.categories.last().label)
    }

    @Test fun categoryChangeReplacesMembershipWithoutDuplicatingTheApp() {
        val before = project(listOf(personal, files, media))
        val after = project(listOf(personal.copy(group = CatalogCategory.Media), files, media))
        assertEquals(listOf(personal.key, files.key), before.category(CatalogCategory.Productivity)?.appKeys)
        assertEquals(listOf(files.key), after.category(CatalogCategory.Productivity)?.appKeys)
        assertEquals(listOf(personal.key, media.key), after.category(CatalogCategory.Media)?.appKeys)
        assertEquals(listOf(personal.key, files.key, media.key), after.apps.map { it.key })
    }
}
