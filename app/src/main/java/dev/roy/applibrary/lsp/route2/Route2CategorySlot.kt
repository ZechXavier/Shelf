package dev.roy.applibrary.lsp.route2

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import java.lang.reflect.Method

/** One transaction over the original container and its current native category binding. */
internal class Route2CategorySlot private constructor(
    val probe: Route2ContentProbe, private val root: ViewGroup,
    private val listGetter: Method, private val caseItems: Method,
    private val reader: Route2StoredCandidate.Reader,
    private val switchPage: Method, private val showPage: Method,
) {
    enum class Readiness { Ready, OwnerChanged, WorkProfile, NoCategory, EmptyData, NeedsTraversal, Overlay, Disconnected, UnverifiedItems }

    private data class Bound(val snapshot: Route2ContentProbe.Snapshot, val binding: CategoryBinding, val rows: List<*>)
    private data class Prepared(val page: CategoryPageLease, val candidate: Route2StoredCandidate.Reader.Evidence)
    private var prepared: Prepared? = null
    private var captureInProgress = false
    private var generation = 0L

    /** Take all identities from one observation, then reject reentrant replacement. */
    private fun bound(requireLayout: Boolean): Pair<Readiness, Bound?> {
        val s = probe.read() ?: return Readiness.Disconnected to null
        if (!s.sameOwner) return Readiness.OwnerChanged to null
        if (s.workTabs) return Readiness.WorkProfile to null
        if (!s.categoryAllowed || !s.categoryBound) return Readiness.NoCategory to null
        if (s.searching || s.colorMode) return Readiness.Overlay to null
        val rv = s.categoryRecycler ?: return Readiness.Disconnected to null
        val adapter = s.categoryAdapter ?: return Readiness.NoCategory to null
        val holder = s.categoryHolder ?: return Readiness.NoCategory to null
        if (!root.isAttachedToWindow || !rv.isAttachedToWindow) return Readiness.Disconnected to null
        if (requireLayout && (!s.categoryLaidOut || rv.width <= 0 || rv.height <= 0)) return Readiness.NeedsTraversal to null
        val model = listGetter.invoke(root) ?: return Readiness.UnverifiedItems to null
        if (model !== s.categoryModel) return Readiness.OwnerChanged to null
        val rows = caseItems.invoke(model) as? List<*> ?: return Readiness.UnverifiedItems to null
        val check = probe.read() ?: return Readiness.Disconnected to null
        if (!check.sameOwner || check.workTabs || !check.categoryAllowed || !check.categoryBound ||
            check.searching || check.colorMode || check.currentPage != s.currentPage ||
            check.categoryHolder !== holder || check.categoryModel !== model ||
            check.categoryRecycler !== rv || check.categoryAdapter !== adapter || listGetter.invoke(root) !== model ||
            caseItems.invoke(model) !== rows) return Readiness.OwnerChanged to null
        return Readiness.Ready to Bound(check, CategoryBinding(holder, rv, adapter, model, rows), rows)
    }

    /** Diagnostic query; capturePage performs its own fresh scan and does not cache this result. */
    fun readiness(): Readiness = try {
        val (status, b) = bound(true)
        if (b == null) status else {
            val scan = reader.scan(b.rows, probe.original.store)
            val (_, after) = bound(true)
            if (after == null || !b.binding.matches(after.binding) || b.snapshot.currentPage != after.snapshot.currentPage) {
                Readiness.OwnerChanged
            } else when (scan.result) {
                Route2StoredCandidate.Result.Present -> if (scan.evidence != null && reader.valid(scan.evidence, after.rows, probe.original.store)) Readiness.Ready else Readiness.UnverifiedItems
                Route2StoredCandidate.Result.NoRealItems -> Readiness.EmptyData
                else -> Readiness.UnverifiedItems
            }
        }
    } catch (_: Exception) { Readiness.Disconnected } catch (_: LinkageError) { Readiness.Disconnected }

    fun capturePage(): Boolean {
        if (prepared != null || captureInProgress) return false
        captureInProgress = true
        val epoch = generation
        return try {
            val (_, b) = bound(true)
            if (b == null || b.snapshot.currentPage !in 0..1) return false
            val evidence = reader.scan(b.rows, probe.original.store).evidence ?: return false
            val (_, after) = bound(true)
            if (generation != epoch || prepared != null || after == null || !b.binding.matches(after.binding) ||
                b.snapshot.currentPage != after.snapshot.currentPage || !reader.valid(evidence, after.rows, probe.original.store) || generation != epoch) return false
            prepared = Prepared(CategoryPageLease(after.binding, after.snapshot.currentPage), evidence)
            true
        } catch (_: Exception) { false } catch (_: LinkageError) { false }
        finally { captureInProgress = false }
    }

    /** Revalidate the single captured item and binding. Never rescan all rows during a lease. */
    private fun valid(p: Prepared): Bound? {
        try {
            val (_, b) = bound(true)
            if (prepared !== p || b == null || !p.page.canWrite(b.binding, b.snapshot.currentPage) ||
                !reader.valid(p.candidate, b.rows, probe.original.store)) {
                p.page.invalidate()
                return null
            }
            val (_, after) = bound(true)
            if (prepared !== p || after == null || !p.page.canWrite(after.binding, after.snapshot.currentPage)) {
                p.page.invalidate()
                return null
            }
            return after
        } catch (_: Exception) { p.page.invalidate(); return null }
        catch (_: LinkageError) { p.page.invalidate(); return null }
    }

    private fun select(p: Prepared): Boolean {
        val b = valid(p) ?: return false
        if (b.snapshot.currentPage == 1) return true
        p.page.willSelectCategory()
        switchPage.invoke(root, 1)
        return valid(p)?.let { p.page.ownsSelection(it.binding, it.snapshot.currentPage) } == true
    }

    fun previewCategory(): Boolean {
        return try {
            val p = prepared ?: return false
            select(p)
        } catch (_: Exception) { false } catch (_: LinkageError) { false }
    }

    fun selectCategory(): Boolean {
        return try {
            val p = prepared ?: return false
            if (!select(p) || valid(p) == null) return false
            showPage.invoke(root, true, false)
            valid(p)?.let { p.page.ownsSelection(it.binding, it.snapshot.currentPage) } == true
        } catch (_: Exception) { false } catch (_: LinkageError) { false }
    }

    fun releasePage(restore: Boolean) {
        generation++
        val p = prepared ?: return
        prepared = null
        captureInProgress = true
        val epoch = generation
        try {
            if (!restore) return
            val (_, b) = bound(false)
            val target = b?.let { p.page.restoreTarget(it.binding, it.snapshot.currentPage) } ?: return
            if (generation != epoch) return
            switchPage.invoke(root, target)
        } catch (_: Exception) { /* A changed owner wins. */ } catch (_: LinkageError) { }
        finally { p.page.invalidate(); captureInProgress = false }
    }

    fun ownsCategory(): Boolean {
        return try {
            val p = prepared ?: return false
            valid(p)?.let { p.page.ownsSelection(it.binding, it.snapshot.currentPage) } == true
        } catch (_: Exception) { false } catch (_: LinkageError) { false }
    }

    fun shown(): Boolean {
        return try {
            val p = prepared ?: return false
            val b = valid(p) ?: return false
            val v = b.snapshot.categoryRecycler as? ViewGroup ?: return false
            p.page.ownsSelection(b.binding, b.snapshot.currentPage) && v.isShown && v.alpha > 0f &&
                v.childCount > 0 && root.isShown && root.alpha > 0f
        } catch (_: Exception) { false } catch (_: LinkageError) { false }
    }

    fun grid(): View? {
        return try {
            val p = prepared ?: return null
            valid(p)?.snapshot?.categoryRecycler
        } catch (_: Exception) { null } catch (_: LinkageError) { null }
    }

    companion object {
        fun bind(a: Activity): Route2CategorySlot? = runCatching {
            val probe = Route2ContentProbe.bind(a) ?: return null
            val root = probe.original.container as ViewGroup
            val c = root.javaClass
            val list = c.getMethod("getAppsForCategory")
            Route2CategorySlot(probe, root, list, list.invoke(root).javaClass.getMethod("getCategoryAdapterItems"),
                Route2StoredCandidate.Reader(requireNotNull(c.classLoader), probe.original.store),
                c.getMethod("switchToTab", Int::class.javaPrimitiveType),
                c.getMethod("updateCategoryTabVisibility", Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType))
        }.getOrNull()
    }
}
