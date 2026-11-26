package dev.roy.applibrary.lsp.route2

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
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
            Snapshot(true, work.invoke(c) == true, expectsCategory.invoke(c) == true, page.invoke(c) as Int,
                bound, bound && rv!!.isAttachedToWindow && rv.isLaidOut && !rv.isLayoutRequested,
                searching.invoke(c) == true, color.invoke(c) == true, rv, adapter, holder, model)
        }.getOrNull()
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
