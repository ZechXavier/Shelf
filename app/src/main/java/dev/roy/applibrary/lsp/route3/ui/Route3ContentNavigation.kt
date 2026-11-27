package dev.roy.applibrary.lsp.route3.ui

/** Navigation belongs to this page instance, not to a catalog generation. Holds no app rows,
 * icon handles, View, or query strings. Only a transient refresh can preserve a category. */
internal class Route3ContentNavigation {
    data class Category(val key: Any, val label: String)

    var category: Category? = null
        private set
    var searching: Boolean = false
        private set

    val top: Route3ContentBack get() = when {
        searching -> Route3ContentBack.SearchClosed
        category != null -> Route3ContentBack.CategoryClosed
        else -> Route3ContentBack.None
    }

    fun enterSearch() { searching = true }
    fun exitSearch() { searching = false }
    fun expand(group: Route3UiCategory) { category = Category(group.key, group.label) }
    fun collapse() { category = null }

    fun onDataChanged(data: Route3ContentData) {
        when (data) {
            is Route3ContentData.Ready -> category = category?.let { data.snapshot.category(it.key) }
                ?.let { Category(it.key, it.label) }
            is Route3ContentData.Refreshing -> Unit
            is Route3ContentData.Empty, is Route3ContentData.Unavailable -> collapse()
        }
    }

    fun reset() { collapse(); exitSearch() }
}

/** No rows are carried by a refresh or a failed read, so they cannot confer affordance authority. */
internal sealed interface Route3ContentData {
    data class Ready(val snapshot: Route3UiSnapshot) : Route3ContentData
    data class Refreshing(val message: String) : Route3ContentData
    data class Empty(val message: String) : Route3ContentData
    data class Unavailable(val message: String) : Route3ContentData
}
