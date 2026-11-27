package dev.roy.applibrary.lsp.route2

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import dev.roy.applibrary.lsp.screenVisibleRect
import java.lang.reflect.Method
import java.lang.reflect.Field

/** Read-only, deliberately NOT installed. Run at stable boundaries only, never from draw/MOVE.
 * OEM RecyclerView classes can come from a different classloader, so avoid casting them.
 * Query results describe this window only; they do not authorize a transition. */
internal class Route2ContentProbe private constructor(
    private val activity: Activity,
    val original: NativeSurface,
    private val appsView: Method, private val controller: Method, private val store: Method,
    private val category: Method, private val work: Method, private val expectsCategory: Method,
    private val searching: Method, private val color: Method, private val page: Method,
    private val holders: Field, private val holderRecycler: Field, private val holderAdapter: Field,
    private val holderModel: Method, private val categoryModel: Method,
) {
    data class Snapshot(
        val sameOwner: Boolean, val workTabs: Boolean, val categoryAllowed: Boolean,
        val currentPage: Int, val categoryBound: Boolean, val categoryLaidOut: Boolean,
        val searching: Boolean, val colorMode: Boolean,
        val categoryRecycler: View? = null, val categoryAdapter: Any? = null,
        val categoryHolder: Any? = null, val categoryModel: Any? = null,
    )

    fun read(): Snapshot? {
        if (Looper.myLooper() !== Looper.getMainLooper() || activity.isDestroyed) return null
        return runCatching {
            val c = appsView.invoke(activity) as ViewGroup
            val same = c === original.container && controller.invoke(activity) === original.controller &&
                store.invoke(c) === original.store
            if (!same) return@runCatching Snapshot(false, false, false, -1, false, false, false, false)
            val rv = category.invoke(c) as? View
            val adapter = rv?.let { zeroArg(it.javaClass, "getAdapter").invoke(it) }
            val holder = (holders.get(c) as? List<*>)?.getOrNull(2)
            val model = holder?.let { holderModel.invoke(it) }
            val bound = rv != null && holder != null && ancestorOf(c, rv) && adapter != null &&
                holderRecycler.get(holder) === rv && holderAdapter.get(holder) === adapter &&
                model != null && categoryModel.invoke(c) === model
            val snapshot = Snapshot(true, work.invoke(c) == true, expectsCategory.invoke(c) == true, page.invoke(c) as Int,
                bound, bound && rv!!.isAttachedToWindow && rv.isLaidOut && !rv.isLayoutRequested,
                searching.invoke(c) == true, color.invoke(c) == true, rv, adapter, holder, model)
            if (appsView.invoke(activity) !== c || controller.invoke(activity) !== original.controller ||
                store.invoke(c) !== original.store) return@runCatching null
            snapshot
        }.getOrNull()
    }

    /** Called only at bounded recording checkpoints. No tab change, layout, or store update. */
    fun categoryEvidence(before: Snapshot, stableExpanded: () -> Boolean): Route2CategoryEvidence.Report {
        fun describe(s: Snapshot, stable: Boolean = false, selected: Boolean = false, geometry: Boolean = false,
                     data: Route2CategoryEvidence.Data = Route2CategoryEvidence.Data.NotInspected) =
            Route2CategoryEvidence.summarize(Route2CategoryEvidence.Input(s.sameOwner, s.workTabs, s.categoryAllowed,
                s.categoryBound, s.categoryLaidOut, stable, selected, geometry, data))

        if (!before.sameOwner || before.workTabs || !before.categoryAllowed || !before.categoryBound) return describe(before)
        return try {
            if (!stableExpanded() || before.searching || before.colorMode) return describe(before)
            val model = requireNotNull(before.categoryModel)
            val items = zeroArg(model.javaClass, "getCategoryAdapterItems")
            val rows = items.invoke(model) as List<*>
            val reader = Route2StoredCandidate.Reader(requireNotNull(model.javaClass.classLoader), original.store)
            val scan = reader.scan(rows, original.store)
            val verified = scan.evidence?.let { reader.valid(it, rows, original.store) } == true
            val after = read() ?: return Route2CategoryEvidence.summarize(null)
            if (!sameBinding(before, after) || items.invoke(model) !== rows) {
                return describe(after.copy(sameOwner = false))
            }
            if (!stableExpanded() || after.searching || after.colorMode) return describe(after)
            val selected = settledCategory(after)
            val geometry = selected && visibleCategoryGeometry(after)
            val final = read() ?: return Route2CategoryEvidence.summarize(null)
            if (!sameBinding(after, final) || final.searching || final.colorMode || !stableExpanded()) {
                return Route2CategoryEvidence.summarize(null)
            }
            val data = when (scan.result) {
                Route2StoredCandidate.Result.Present -> if (verified &&
                    reader.valid(requireNotNull(scan.evidence), rows, original.store)) Route2CategoryEvidence.Data.Candidate else Route2CategoryEvidence.Data.Unknown
                Route2StoredCandidate.Result.NoRealItems -> Route2CategoryEvidence.Data.Unknown
                Route2StoredCandidate.Result.StaleOrRestricted -> Route2CategoryEvidence.Data.StaleOrRestricted
                Route2StoredCandidate.Result.Unknown -> Route2CategoryEvidence.Data.Unknown
            }
            val stillSelected = selected && settledCategory(final)
            describe(final, stable = true, selected = stillSelected,
                geometry = stillSelected && geometry && final.categoryLaidOut, data = data)
        } catch (_: Exception) {
            Route2CategoryEvidence.summarize(null)
        } catch (_: LinkageError) {
            Route2CategoryEvidence.summarize(null)
        }
    }

    private fun sameBinding(a: Snapshot, b: Snapshot) = b.sameOwner && b.categoryAllowed && b.categoryBound && !b.workTabs &&
        a.currentPage == b.currentPage && a.categoryHolder === b.categoryHolder && a.categoryAdapter === b.categoryAdapter &&
        a.categoryModel === b.categoryModel && a.categoryRecycler === b.categoryRecycler

    private fun settledCategory(s: Snapshot): Boolean {
        if (s.currentPage != 1) return false
        val container = original.container as ViewGroup
        val activeMatches = zeroArg(container.javaClass, "getActiveRecyclerView").invoke(container) === s.categoryRecycler
        val pager = zeroArg(container.javaClass, "getContentView").invoke(container) as? View ?: return false
        val next = zeroArg(pager.javaClass, "getNextPage").invoke(pager) as? Int ?: return false
        val moving = zeroArg(pager.javaClass, "isPageInTransition").invoke(pager) as? Boolean ?: return false
        val anchor = pager.javaClass.getMethod("getScrollForPage", Int::class.javaPrimitiveType).invoke(pager, 1) as? Int ?: return false
        return Route2CategoryEvidence.settledPage(s.currentPage, next, moving, pager.scrollX, anchor, activeMatches)
    }

    private fun visibleCategoryGeometry(s: Snapshot): Boolean {
        if (!s.categoryLaidOut || s.currentPage != 1) return false
        val rv = s.categoryRecycler as? ViewGroup ?: return false
        if (!rv.isShown || rv.childCount == 0 || rv.screenVisibleRect()?.isEmpty != false) return false
        val decor = activity.window.decorView
        val token = decor.windowToken ?: return false
        if (rv.windowToken !== token) return false
        var child: View? = rv
        while (child != null) {
            if (child.visibility != View.VISIBLE || !child.alpha.isFinite() || child.alpha <= 0f || child.windowToken !== token) return false
            if (child === decor) return true
            child = child.parent as? View
        }
        return false
    }

    companion object {
        fun bind(activity: Activity): Route2ContentProbe? {
            if (Looper.myLooper() !== Looper.getMainLooper() || activity.isDestroyed) return null
            return runCatching {
                val av = zeroArg(activity.javaClass, "getAppsView")
                val ct = zeroArg(activity.javaClass, "getAllAppsController")
                val c = av.invoke(activity) as ViewGroup
                check(c.javaClass.name == "com.android.launcher3.allapps.OplusLauncherAllAppsContainerView")
                val st = zeroArg(c.javaClass, "getAppsStore")
                val surface = NativeSurface(c, requireNotNull(ct.invoke(activity)), requireNotNull(st.invoke(c)))
                val holders = generateSequence<Class<*>>(c.javaClass) { it.superclass }
                    .firstNotNullOf { cls -> cls.declaredFields.firstOrNull { it.name == "mAH" } }
                    .apply { isAccessible = true }
                val holder = requireNotNull((holders.get(c) as? List<*>)?.getOrNull(2))
                Route2ContentProbe(activity, surface, av, ct, st, zeroArg(c.javaClass, "getCategoryRecyclerView"),
                    zeroArg(c.javaClass, "showTabs"), zeroArg(c.javaClass, "needShowCategoryTab"),
                    zeroArg(c.javaClass, "hasEnterSearchMode"), zeroArg(c.javaClass, "hasEnterColorMode"),
                    zeroArg(c.javaClass, "getCurrentPage"), holders, holder.javaClass.getField("mRecyclerView"),
                    holder.javaClass.getField("adapter"), zeroArg(holder.javaClass, "getAppsListInHolder"),
                    zeroArg(c.javaClass, "getAppsForCategory"))
            }.getOrNull()
        }

        private fun zeroArg(type: Class<*>, name: String): Method = type.getMethod(name)
        private fun ancestorOf(root: ViewGroup, child: View): Boolean {
            var cursor: View? = child
            while (cursor != null) {
                if (cursor === root) return true
                cursor = cursor.parent as? View
            }
            return false
        }
    }
}
