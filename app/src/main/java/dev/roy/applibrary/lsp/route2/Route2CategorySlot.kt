package dev.roy.applibrary.lsp.route2

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import java.lang.reflect.Method

/** Small content slot lease, never a second drawer. Hidden attach/layout is distinct from data binding. */
internal class Route2CategorySlot private constructor(
    val probe: Route2ContentProbe, private val root: ViewGroup,
    private val rvGetter: Method, private val listGetter: Method, private val caseItems: Method,
    private val reader: Route2StoredCandidate.Reader,
    private val currentPage: Method, private val switchPage: Method, private val showPage: Method,
) {
    enum class Readiness { Ready, OwnerChanged, WorkProfile, NoCategory, EmptyData, NeedsTraversal, Overlay, Disconnected, UnverifiedItems }
    private var originalPage: Int? = null
    fun readiness(): Readiness = runCatching {
        val s = probe.read() ?: return Readiness.Disconnected
        if (!s.sameOwner) return Readiness.OwnerChanged
        if (s.workTabs) return Readiness.WorkProfile
        if (!s.categoryAllowed || !s.categoryBound) return Readiness.NoCategory
        if (s.searching || s.colorMode) return Readiness.Overlay
        val rv = rvGetter.invoke(root) as View
        if (!rv.isAttachedToWindow || !root.isAttachedToWindow) return Readiness.Disconnected
        if (!s.categoryLaidOut || rv.width <= 0 || rv.height <= 0) return Readiness.NeedsTraversal
        val rows = caseItems.invoke(listGetter.invoke(root)) as? List<*> ?: return Readiness.UnverifiedItems
        when (reader.read(rows, probe.original.store)) {
            Route2StoredCandidate.Result.Present -> Unit
            Route2StoredCandidate.Result.NoRealItems -> return Readiness.EmptyData
            else -> return Readiness.UnverifiedItems
        }
        Readiness.Ready
    }.getOrDefault(Readiness.Disconnected)

    fun capturePage(): Boolean {
        if (originalPage != null || readiness() != Readiness.Ready) return false
        val page = currentPage.invoke(root) as Int
        if (page !in 0..1) return false
        originalPage = page
        return true
    }
    fun previewCategory(): Boolean {
        if (originalPage == null || readiness() != Readiness.Ready) return false
        if (currentPage.invoke(root) != 1) switchPage.invoke(root, 1)
        return currentPage.invoke(root) == 1
    }
    fun selectCategory(): Boolean {
        if (originalPage == null || readiness() != Readiness.Ready) return false
        showPage.invoke(root, true, false)
        switchPage.invoke(root, 1)
        return currentPage.invoke(root) == 1
    }
    fun releasePage(restore: Boolean) {
        val saved = originalPage ?: return
        originalPage = null
        if (!restore) return
        val s = probe.read() ?: return
        if (s.sameOwner && !s.workTabs && s.categoryAllowed && !s.searching && !s.colorMode && s.currentPage == 1 && saved != 1) switchPage.invoke(root, saved)
    }
    fun shown(): Boolean {
        val s = probe.read() ?: return false
        val v = rvGetter.invoke(root) as? ViewGroup ?: return false
        return s.sameOwner && s.currentPage == 1 && !s.workTabs && !s.searching && !s.colorMode && v.isShown && v.alpha > 0f && v.childCount > 0 && root.alpha > 0f
    }
    fun grid() = rvGetter.invoke(root) as? View
    companion object {
        fun bind(a: Activity): Route2CategorySlot? = runCatching {
            val probe = Route2ContentProbe.bind(a) ?: return null
            val root = probe.original.container as ViewGroup
            val c = root.javaClass
            val list = c.getMethod("getAppsForCategory")
            Route2CategorySlot(probe, root, c.getMethod("getCategoryRecyclerView"),list, list.invoke(root).javaClass.getMethod("getCategoryAdapterItems"),
                Route2StoredCandidate.Reader(requireNotNull(c.classLoader),probe.original.store),
                c.getMethod("getCurrentPage"),c.getMethod("switchToTab",Int::class.javaPrimitiveType),
                c.getMethod("updateCategoryTabVisibility",Boolean::class.javaPrimitiveType,Boolean::class.javaPrimitiveType))
        }.getOrNull()
    }
}
