package dev.roy.applibrary.lsp.route3.catalog

import android.content.Context
import android.content.res.Resources
import android.os.Looper
import android.os.UserHandle
import android.view.View
import dev.roy.applibrary.R
import dev.roy.applibrary.lsp.route3.Route3AppLaunch
import dev.roy.applibrary.lsp.route3.Route3PageHost
import dev.roy.applibrary.lsp.route3.Route3Session
import dev.roy.applibrary.lsp.route3.ui.Route3AppPress
import dev.roy.applibrary.lsp.route3.ui.Route3ContentBack
import dev.roy.applibrary.lsp.route3.ui.Route3ContentCallbacks
import dev.roy.applibrary.lsp.route3.ui.Route3ContentData
import dev.roy.applibrary.lsp.route3.ui.Route3ContentPage
import dev.roy.applibrary.lsp.route3.ui.Route3ContentStrings
import dev.roy.applibrary.lsp.route3.ui.Route3IconProvider
import dev.roy.applibrary.lsp.route3.ui.Route3InsetPolicy
import dev.roy.applibrary.lsp.route3.ui.Route3NativeColors
import dev.roy.applibrary.lsp.route3.ui.Route3NativeSearchGlyph
import dev.roy.applibrary.lsp.route3.ui.Route3UiApp

/** One Shelf page's directory binding. Creating the inert page does not register a listener or
 * query applications. Only a committed page can schedule activation on its own UI handler. */
internal class Route3CatalogPageBinding(
    context: Context,
    private val currentProfile: UserHandle,
    strings: Route3ContentStrings,
    private val labels: Labels,
    icons: Route3IconProvider? = null,
    insetPolicy: Route3InsetPolicy = Route3InsetPolicy.ParentManaged,
    nativeColors: Route3NativeColors? = null,
    nativeSearch: Route3NativeSearchGlyph? = null,
    labIcon: Route3LabIconSource? = null,
    private var onPress: ((Route3AppLaunch.Tap<CatalogAppKey>, Route3AppPress) -> Unit)?,
) : Route3PageHost.Page<View>, AutoCloseable {
    class Labels(val empty: String, val reading: String, val unavailable: String, private val categoryLabel: (CatalogCategory) -> String) {
        constructor(empty: String, reading: String, unavailable: String, moduleResources: Resources) :
            this(empty, reading, unavailable, { category -> moduleResources.getString(labelId(category)) })

        fun group(category: CatalogCategory) = categoryLabel(category)

        companion object {
        // The page can borrow the Launcher theme, but its string IDs belong to Shelf.
        private fun labelId(category: CatalogCategory): Int = when (category) {
            CatalogCategory.Social -> R.string.route3_group_social
            CatalogCategory.Media -> R.string.route3_group_media
            CatalogCategory.Productivity -> R.string.route3_group_productivity
            CatalogCategory.Navigation -> R.string.route3_group_navigation
            CatalogCategory.News -> R.string.route3_group_news
            CatalogCategory.Games -> R.string.route3_group_games
            CatalogCategory.Accessibility -> R.string.route3_group_accessibility
            CatalogCategory.Other -> R.string.route3_group_other
            CatalogCategory.OtherProfiles -> R.string.route3_group_other_profiles
        }
        }
    }

    private var repository: CatalogRepository? = null
    private var accepted: CatalogSnapshot? = null
    private val runtime = Route3CatalogRuntime(context)
    private var activationScheduled = false
    private var closed = false
    private var committedPage: (() -> Boolean)? = null
    private class IconScope(val snapshot: CatalogSnapshot, val keys: Set<CatalogAppKey>)
    private var iconScope: IconScope? = null
    private val diagnosticIcons = labIcon?.provider(::mayShowLabIcon)
    private val platformIcons = if (icons == null && diagnosticIcons == null) Route3PlatformIcons(context) { key ->
        val scope = iconScope
        val source = repository
        if (closed || scope == null || source == null || key !in scope.keys) null
        else {
            val expected = scope.snapshot
            val check = { source.isCurrent(expected) }
            check
        }
    } else null

    val page = Route3ContentPage(context, strings, object : Route3ContentCallbacks {
        override fun onAppPressed(press: Route3AppPress) {
            val key = press.key as? CatalogAppKey ?: return
            val snapshot = accepted ?: return
            val source = repository ?: return
            if (closed || snapshot.status != CatalogStatus.Ready || !source.isCurrent(snapshot)) return
            if (iconScope?.takeIf { it.snapshot === snapshot }?.keys?.contains(key) != true) return
            val tap = Route3AppLaunch.Tap(key) {
                !closed && accepted === snapshot && repository === source && source.isCurrent(snapshot)
            }
            // The receiver may handle only this click, not save it as a deferred launch request.
            try { onPress?.invoke(tap, press) } finally { tap.takeAuthority() }
        }
    }, diagnosticIcons ?: icons ?: platformIcons, insetPolicy, nativeColors, nativeSearch)

    private fun mayShowLabIcon(key: CatalogAppKey, generation: Long, window: Any): Boolean {
        val source = repository ?: return false
        val scope = iconScope ?: return false
        // The page binds adapter rows during submit; iconScope is installed just before submit.
        // Recheck after asking the session, since native callbacks can retire this page.
        return !closed && page.isAttachedToWindow && page.hasWindowFocus() && page.windowToken === window &&
            scope.snapshot.generation == generation && key in scope.keys && source.isCurrent(scope.snapshot) &&
            committedPage?.invoke() == true && !closed && repository === source && iconScope === scope &&
            page.isAttachedToWindow && page.hasWindowFocus() && page.windowToken === window && source.isCurrent(scope.snapshot)
    }

    override fun onCommitted(isCurrent: () -> Boolean) {
        checkMain()
        if (closed || activationScheduled || !isCurrent()) return
        activationScheduled = true
        committedPage = isCurrent
        page.submit(Route3ContentData.Refreshing(labels.reading))
        if (closed || !isCurrent()) return
        if (!runtime.post { connect(isCurrent) } && !closed && isCurrent()) {
            page.submit(Route3ContentData.Unavailable(labels.unavailable))
        }
    }

    private fun connect(isCurrent: () -> Boolean) {
        checkMain()
        fun canOpen() = !closed && page.isAttachedToWindow && page.hasWindowFocus() && isCurrent()
        if (!canOpen() || repository != null) return
        try {
            val acquired = runtime.open(CatalogSnapshotListener(::applySnapshot))
            if (!canOpen()) {
                acquired.close()
                return
            }
            repository = acquired
            applySnapshot(acquired.snapshot)
        } catch (_: Exception) {
            catalogUnavailable(isCurrent)
        } catch (_: LinkageError) {
            catalogUnavailable(isCurrent)
        }
    }

    private fun catalogUnavailable(isCurrent: () -> Boolean) {
        val old = repository
        repository = null
        accepted = null
        iconScope = null
        try { old?.close() } finally { runtime.close() }
        if (!closed && isCurrent()) page.submit(Route3ContentData.Unavailable(labels.unavailable))
    }

    private fun applySnapshot(snapshot: CatalogSnapshot) {
        checkMain()
        if (closed || repository?.isCurrent(snapshot) != true || accepted === snapshot) return
        val source = requireNotNull(repository)
        accepted = null
        iconScope = null
        val update = try {
            when (snapshot.status) {
                CatalogStatus.Ready -> Route3ContentData.Ready(Route3CatalogPresentation.ready(
                    snapshot.entries, labels::group, app = { Route3UiApp(it.key, it.label) },
                    categoryOf = CatalogEntry::category, inCurrentProfile = { it.key.user == currentProfile },
                ))
                CatalogStatus.Empty -> Route3ContentData.Empty(labels.empty)
                CatalogStatus.Unknown -> if (snapshot.failure == null) Route3ContentData.Refreshing(labels.reading)
                    else Route3ContentData.Unavailable(labels.unavailable)
            }
        } catch (_: Exception) { Route3ContentData.Unavailable(labels.unavailable) }
        if (closed || repository !== source || !source.isCurrent(snapshot)) return
        if (update is Route3ContentData.Ready) iconScope = IconScope(snapshot, snapshot.entries.mapTo(HashSet()) { it.key })
        page.submit(update)
        if (!closed && repository === source && source.isCurrent(snapshot)) accepted = snapshot
    }

    override val view: View get() = page

    override fun handleBack(): Route3Session.Navigation = when (page.closeTopLayer()) {
        Route3ContentBack.None -> Route3Session.Navigation.Native
        Route3ContentBack.SearchClosed -> Route3Session.Navigation.CloseSearch
        Route3ContentBack.CategoryClosed -> Route3Session.Navigation.CloseFolder
    }

    override fun dispose() = close()

    override fun close() {
        checkMain()
        if (closed) return
        closed = true
        committedPage = null
        val old = repository
        repository = null
        accepted = null
        iconScope = null
        onPress = null
        try { old?.close() } finally {
            try { runtime.close() } finally {
                try { page.dispose() } finally { platformIcons?.close() }
            }
        }
    }

    private fun checkMain() = check(Looper.myLooper() === Looper.getMainLooper())
}
