package dev.roy.applibrary.lsp.route3

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import java.lang.reflect.Method

/** Uninstalled adapter for one specific OEM Launcher window. Resolving a slot is not proof that
 * its input, insets or drawing-order contract works; the experiment must verify those separately. */
internal class Route3OverlaySurface private constructor(
    private val activity: Activity,
    private val host: FrameLayout,
    private val getDragLayer: Method,
    authorize: () -> Boolean,
) {
    private val decor = activity.window.decorView
    private val token = requireNotNull(decor.windowToken)
    private val lease = Route3SurfaceLease(object : Route3SurfaceLease.Slot<ShelfRoot> {
        override fun usable(): Boolean = !activity.isDestroyed && !activity.isFinishing &&
            activity.hasWindowFocus() && activity.window.decorView === decor && decor.windowToken === token &&
            decor.windowVisibility == View.VISIBLE && host.isAttachedToWindow && host.windowToken === token &&
            host.rootView === decor && getDragLayer.invoke(activity) === host

        override fun parentOf(view: ShelfRoot) = when {
            view.parent === host -> Route3SurfaceLease.Parent.Slot
            view.parent == null -> Route3SurfaceLease.Parent.Detached
            else -> Route3SurfaceLease.Parent.Other
        }

        override fun attach(view: ShelfRoot) {
            check(view.parent == null)
            host.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }

        override fun detach(view: ShelfRoot) {
            if (view.parent !== host) return
            view.retire()
            if (view.parent === host) host.removeView(view)
        }

        override fun hide(view: ShelfRoot) {
            if (view.parent === host) view.retire()
        }
    }, authorize)

    val lastFailure: Throwable? get() = lease.lastFailure

    /** Call only with fresh Shelf-owned content which was never parented to any OEM view. */
    fun mount(factory: () -> View): Route3SurfaceLease.Ticket? {
        checkMain()
        return lease.mount {
            val content = factory()
            check(content.parent == null)
            ShelfRoot(activity).apply {
                addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
        }
    }

    /** Only the Shelf root is translated; native workspace transforms stay OEM-owned. */
    fun render(ticket: Route3SurfaceLease.Ticket, fraction: Float): Boolean {
        checkMain()
        val root = lease.current(ticket) ?: return false
        val offset = Route3Geometry.shelfOffset(host.width, fraction, host.layoutDirection == View.LAYOUT_DIRECTION_RTL) ?: return false
        if (!root.preview(fraction, offset)) return false
        return lease.current(ticket) === root
    }

    fun ready(ticket: Route3SurfaceLease.Ticket): Boolean {
        checkMain()
        return lease.current(ticket)?.let { it.isAttachedToWindow && it.isLaidOut && !it.isLayoutRequested && it.width > 0 && it.height > 0 } == true
    }

    /** Does not request focus or synthesize any event. The caller must have verified that input
     * can now go to the Shelf page after the original gesture terminates. */
    fun commit(ticket: Route3SurfaceLease.Ticket, inputHandoffVerified: Boolean): Boolean {
        checkMain()
        if (!inputHandoffVerified) return false
        val root = lease.current(ticket) ?: return false
        if (!root.commit()) return false
        if (lease.current(ticket) === root) return true
        // Authorization, attachment, or focus could have changed during application of the gate.
        lease.unmount(ticket)
        return false
    }

    fun interactive(ticket: Route3SurfaceLease.Ticket): Boolean {
        checkMain()
        return lease.current(ticket)?.acceptsInput() == true
    }

    fun unmount(ticket: Route3SurfaceLease.Ticket): Boolean {
        checkMain()
        return lease.unmount(ticket)
    }

    fun dispose() {
        checkMain()
        lease.dispose()
    }

    private class ShelfRoot(context: Context) : FrameLayout(context) {
        private val exposure = Route3SurfaceExposure()
        init {
            visibility = INVISIBLE
            descendantFocusability = FOCUS_BLOCK_DESCENDANTS
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            isFocusable = false
            isClickable = false
        }

        fun preview(fraction: Float, offset: Float): Boolean {
            if (!exposure.preview(fraction)) return false
            translationX = offset
            visibility = if (exposure.visible) VISIBLE else INVISIBLE
            return true
        }

        fun commit(): Boolean {
            if (!exposure.commit(isAttachedToWindow && hasWindowFocus() && isLaidOut && !isLayoutRequested &&
                    width > 0 && height > 0 && isShown)) return false
            descendantFocusability = FOCUS_AFTER_DESCENDANTS
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            return true
        }

        fun retire() {
            exposure.retire()
            descendantFocusability = FOCUS_BLOCK_DESCENDANTS
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            visibility = GONE
        }

        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            if (!hasWindowFocus) retire()
            super.onWindowFocusChanged(hasWindowFocus)
        }

        fun acceptsInput() = exposure.interactive && isAttachedToWindow && hasWindowFocus() && isShown
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean = acceptsInput() && super.dispatchTouchEvent(ev)
        override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean = acceptsInput() && super.dispatchGenericMotionEvent(ev)
        override fun dispatchHoverEvent(event: MotionEvent): Boolean = acceptsInput() && super.dispatchHoverEvent(event)
        override fun dispatchKeyEvent(event: KeyEvent): Boolean = acceptsInput() && super.dispatchKeyEvent(event)
    }

    companion object {
        /** Only resolve an already active 17.3.12 Launcher. Do not infer the parent from a token
         * or search siblings, and never fall back to an arbitrary decor/UI container. */
        fun resolveForLab(activity: Activity, expectedHost: FrameLayout, authorize: () -> Boolean): Route3OverlaySurface? {
            checkMain()
            if (activity.packageName != "com.android.launcher" || !activity.hasWindowFocus() ||
                activity.isDestroyed || activity.isFinishing) return null
            return try {
                if (activity.packageManager.getPackageInfo(activity.packageName, 0).longVersionCode != 170030012L) return null
                val loader = activity.javaClass.classLoader ?: return null
                val launcher = loader.loadClass("com.android.launcher.Launcher")
                if (!launcher.isInstance(activity)) return null
                val method = launcher.getMethod("getDragLayer")
                val host = method.invoke(activity) as? FrameLayout ?: return null
                if (host !== expectedHost || host.javaClass.name != "com.android.launcher3.OplusDragLayer" || !host.isAttachedToWindow ||
                    host.rootView !== activity.window.decorView || host.windowToken == null ||
                    host.windowToken !== activity.window.decorView.windowToken) return null
                Route3OverlaySurface(activity, host, method, authorize)
            } catch (_: Exception) { null } catch (_: LinkageError) { null }
        }

        private fun checkMain() = check(Looper.myLooper() === Looper.getMainLooper())
    }
}
