package dev.roy.applibrary.lsp.route2

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import java.lang.reflect.Method

/** Small content slot lease, never a second drawer. Hidden attach/layout is distinct from data binding. */
internal class Route2CategorySlot private constructor(
    val probe: Route2ContentProbe, private val root: ViewGroup,
    private val rvGetter: Method, private val listGetter: Method, private val caseItems: Method,
    private val currentPage: Method, private val switchPage: Method, private val showPage: Method,
) {
    enum class Readiness { Ready, OwnerChanged, WorkProfile, NoCategory, EmptyData, NeedsTraversal, Overlay, Disconnected }
    private var originalPage: Int? = null
    private var observation: View? = null
    private var width = 0
    private var height = 0
    private var warm: Warm? = null
    private var warmAttemptedAt = -10_000L
    private inner class Warm(val rv: View, val changes: List<View>) : ViewTreeObserver.OnGlobalLayoutListener, Runnable {
        override fun onGlobalLayout() {
            if (warm !== this) return
            if (rv.width > 0 && rv.height > 0 && !rv.isLayoutRequested) { remember(rv); finishWarm() }
        }
        override fun run() { if (warm === this) finishWarm() }
    }
    private fun remember(rv: View) { observation = rv; width = root.rootView.width; height = root.rootView.height }

    fun readiness(): Readiness = runCatching {
        val s = probe.read() ?: return Readiness.Disconnected
        if (!s.sameOwner) return Readiness.OwnerChanged
        if (s.workTabs) return Readiness.WorkProfile
        if (!s.categoryAllowed || !s.categoryBound) return Readiness.NoCategory
        if (s.searching || s.colorMode) return Readiness.Overlay
        if ((caseItems.invoke(listGetter.invoke(root)) as? List<*>)?.isNotEmpty() != true) return Readiness.EmptyData
        val rv = rvGetter.invoke(root) as View
        if (!rv.isAttachedToWindow || !root.isAttachedToWindow) return Readiness.Disconnected
        // A GONE row can be flagged layoutRequested again when its normal hidden policy is restored.
        // Accept only a completed real traversal of this exact row and current window size.
        if (s.categoryLaidOut && rv.width > 0 && rv.height > 0) remember(rv)
        if (observation !== rv || width <= 0 || height <= 0 || root.rootView.width != width || root.rootView.height != height || rv.width <= 0 || rv.height <= 0) return Readiness.NeedsTraversal
        Readiness.Ready
    }.getOrDefault(Readiness.Disconnected)

    /** Only while the Activity is stable in NORMAL. Never expose hidden content or bind a new model. */
    fun warmHidden() {
        if (warm != null || readiness() != Readiness.NeedsTraversal) return
        val now = android.os.SystemClock.uptimeMillis()
        if (now - warmAttemptedAt < 600) return
        warmAttemptedAt = now
        val rv = rvGetter.invoke(root) as? View ?: return
        if (root.isShown && root.alpha > 0f) return
        val gone = mutableListOf<View>()
        var node: View? = rv
        while (node != null) {
            if (node.visibility == View.GONE) gone.add(node)
            if (node === root) break
            node = node.parent as? View
        }
        if (node !== root) return
        val job = Warm(rv, gone)
        warm = job
        try {
            root.viewTreeObserver.addOnGlobalLayoutListener(job)
            gone.forEach { it.visibility = View.INVISIBLE }
            rv.requestLayout()
            root.postDelayed(job, 240)
        } catch (e: Exception) { finishWarm(); throw e }
    }
    fun finishWarm() {
        val job = warm ?: return
        warm = null
        if (root.viewTreeObserver.isAlive) root.viewTreeObserver.removeOnGlobalLayoutListener(job)
        root.removeCallbacks(job)
        job.changes.forEach { if (it.visibility == View.INVISIBLE) it.visibility = View.GONE }
    }
    fun capturePage(): Boolean {
        finishWarm()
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
                c.getMethod("getCurrentPage"),c.getMethod("switchToTab",Int::class.javaPrimitiveType),
                c.getMethod("updateCategoryTabVisibility",Boolean::class.javaPrimitiveType,Boolean::class.javaPrimitiveType))
        }.getOrNull()
    }
}
