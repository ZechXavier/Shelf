package dev.roy.applibrary.lsp.route3.catalog

import dev.roy.applibrary.lsp.route3.ui.Route3UiApp
import dev.roy.applibrary.lsp.route3.ui.Route3UiCategory
import dev.roy.applibrary.lsp.route3.ui.Route3UiSnapshot

/** Preserve repository order inside cards and across search; pin card ordering to category identity,
 * not current app counts or localized labels. Profiles other than the current one stay distinct. */
internal object Route3CatalogPresentation {
    fun <T> ready(entries: List<T>, label: (CatalogCategory) -> String,
                  app: (T) -> Route3UiApp, categoryOf: (T) -> CatalogCategory,
                  inCurrentProfile: (T) -> Boolean): Route3UiSnapshot {
        val groups = mutableMapOf<CatalogCategory, MutableList<Any>>()
        val apps = entries.map { entry ->
            val category = if (inCurrentProfile(entry)) {
                categoryOf(entry).takeUnless { it == CatalogCategory.OtherProfiles } ?: CatalogCategory.Other
            } else CatalogCategory.OtherProfiles
            app(entry).also { groups.getOrPut(category) { mutableListOf() }.add(it.key) }
        }
        return Route3UiSnapshot(apps, CatalogCategory.entries.mapNotNull { category ->
            groups[category]?.let { Route3UiCategory(category, label(category), it) }
        })
    }
}
