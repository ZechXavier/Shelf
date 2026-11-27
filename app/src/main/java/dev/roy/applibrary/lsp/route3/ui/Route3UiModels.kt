package dev.roy.applibrary.lsp.route3.ui

import android.graphics.drawable.Drawable
import java.util.Collections
import java.util.Locale

/** Keys must have immutable equality/hashCode for the lifetime of a snapshot. No package names
 * or Android launch identities are interpreted by this UI layer. */
internal data class Route3UiApp(
    val key: Any,
    val label: String,
    val icon: Drawable? = null,
)

internal class Route3UiCategory(key: Any, label: String, appKeys: List<Any>) {
    val key: Any = key
    val label: String = label
    val appKeys: List<Any> = Collections.unmodifiableList(ArrayList(appKeys))
}

/** The owner supplies category order; ListView virtualizes the rows. Apps outside all groups
 * remain searchable. List structure is copied; callers retain ownership of Drawable data. */
internal class Route3UiSnapshot(apps: List<Route3UiApp>, categories: List<Route3UiCategory>) {
    val apps: List<Route3UiApp> = Collections.unmodifiableList(ArrayList(apps))
    val categories: List<Route3UiCategory> = Collections.unmodifiableList(ArrayList(categories))
    internal val byKey: Map<Any, Route3UiApp>
    private val searchLabels: List<String>

    init {
        require(this.apps.map { it.key }.toSet().size == this.apps.size) { "Duplicate app key" }
        require(this.categories.map { it.key }.toSet().size == this.categories.size) { "Duplicate category key" }
        byKey = this.apps.associateBy { it.key }
        this.categories.forEach { group ->
            require(group.appKeys.toSet().size == group.appKeys.size) { "Duplicate key within category" }
            require(group.appKeys.all(byKey::containsKey)) { "Unknown app key in category" }
        }
        searchLabels = this.apps.map { it.label.lowercase(Locale.ROOT) }
    }

    fun category(key: Any?): Route3UiCategory? = categories.firstOrNull { it.key == key }

    /** Runs off the UI thread for search. A cancelled query returns null, not a partial result. */
    internal fun rows(category: Any?, searching: Boolean, query: String,
                      cancelled: () -> Boolean = { Thread.currentThread().isInterrupted }): List<Route3UiRow>? {
        if (searching) {
            val terms = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
            val result = ArrayList<Route3UiRow>()
            for (index in apps.indices) {
                if (cancelled()) return null
                if (terms.all(searchLabels[index]::contains)) result.add(Route3UiRow.App(apps[index]))
            }
            return result
        }
        val expanded = this.category(category)
        return if (expanded == null) categories.map { Route3UiRow.Category(it) }
        else expanded.appKeys.mapNotNull { byKey[it]?.let { app -> Route3UiRow.App(app) } }
    }
}

internal sealed interface Route3UiRow {
    data class Category(val category: Route3UiCategory) : Route3UiRow
    data class App(val app: Route3UiApp) : Route3UiRow
}

internal enum class Route3InsetPolicy {
    /** Container already applies safe/IME margins or resize. Page adds only its visual spacing. */
    ParentManaged,
    /** Full-window container delegates safe bars/cutout and IME bottom padding to this page. */
    FullWindow,
}

internal enum class Route3ContentBack { None, SearchClosed, CategoryClosed }

/** One detached search glyph from the current themed host; it must not be shared with OEM views. */
internal class Route3NativeSearchGlyph(val drawable: Drawable, val ink: Int)

internal enum class Route3AppOrigin { CategoryPreview, ExpandedCategory, Search }
internal data class Route3AppPress(val key: Any, val origin: Route3AppOrigin, val categoryKey: Any?)

/** A provider may deliver from any thread, including synchronously, and may return no handle.
 * The page rejects stale callbacks and invokes cancel on recycled rows/detach/dispose. Providers
 * must avoid doing expensive work synchronously in request(). */
internal fun interface Route3IconProvider {
    fun request(key: Any, result: (Drawable?) -> Unit): Route3IconRequest?
}
internal fun interface Route3IconRequest { fun cancel() }

internal interface Route3ContentCallbacks {
    fun onAppPressed(press: Route3AppPress)
}

/** Text comes from the embedding app's resources so the page can be localized independently. */
internal data class Route3ContentStrings(
    val searchHint: String,
    val exitSearch: String,
    val backToCategories: String,
    val empty: String,
    val loading: String,
    val viewAll: String,
)
