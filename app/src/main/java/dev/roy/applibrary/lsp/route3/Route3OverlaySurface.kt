package dev.roy.applibrary.lsp.route3

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

/** Candidate adapter for a verified host slot; no listener, hook or navigation is installed here.
 * The caller still needs to prove the exact OEM parent, insets, and input handoff before using
 * this port. Each operation must run on the activity's UI thread and touches only a Shelf child. */
internal class Route3OverlaySurface(
    private val activity: Activity,
    private val host: ViewGroup,
    authorize: () -> Boolean,
) {
    private val token = host.windowToken
    private val lease = Route3SurfaceLease(object : Route3SurfaceLease.Slot<View> {
        override fun usable(): Boolean = !activity.isDestroyed && !activity.isFinishing &&
            activity.hasWindowFocus() && token != null && host is FrameLayout && host.isAttachedToWindow &&
            host.windowToken === token && host.rootView === activity.window.decorView &&
            activity.window.decorView.windowToken === token && activity.window.decorView.windowVisibility == View.VISIBLE

        override fun parentOf(view: View) = when {
            view.parent === host -> Route3SurfaceLease.Parent.Slot
            view.parent == null -> Route3SurfaceLease.Parent.Detached
            else -> Route3SurfaceLease.Parent.Other
        }

        override fun attach(view: View) {
            check(view.parent == null)
            host.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }

        override fun detach(view: View) {
            if (view.parent === host) host.removeView(view)
        }

        override fun hide(view: View) {
            if (view.parent === host) view.visibility = View.GONE
        }
    }, authorize)

    val lastFailure: Throwable? get() = lease.lastFailure

    fun mount(factory: () -> View): Route3SurfaceLease.Ticket? {
        checkMain()
        return lease.mount(factory)
    }

    fun current(ticket: Route3SurfaceLease.Ticket): View? {
        checkMain()
        return lease.current(ticket)
    }

    /** Only the Shelf root is translated; native workspace transforms stay OEM-owned. */
    fun render(ticket: Route3SurfaceLease.Ticket, fraction: Float): Boolean {
        val view = current(ticket) ?: return false
        val offset = Route3Geometry.shelfOffset(host.width, fraction, host.layoutDirection == View.LAYOUT_DIRECTION_RTL) ?: return false
        view.translationX = offset
        return current(ticket) === view
    }

    fun unmount(ticket: Route3SurfaceLease.Ticket): Boolean {
        checkMain()
        return lease.unmount(ticket)
    }

    fun dispose() {
        checkMain()
        lease.dispose()
    }

    private fun checkMain() = check(Looper.myLooper() === Looper.getMainLooper())
}
