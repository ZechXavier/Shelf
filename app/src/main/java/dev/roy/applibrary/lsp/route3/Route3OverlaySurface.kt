package dev.roy.applibrary.lsp.route3

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

/** Shelf-owned child of an already attached host slot. This class installs no listener or Hook.
 * A coordinator must supply explicit authorization for a particular live window before mount.
 * Only the Shelf child is manipulated; all OEM states, listeners, parents and siblings stay owned
 * by the host. All operations must run on the window's UI thread. */
internal class Route3OverlaySurface(
    private val activity: Activity,
    private val host: ViewGroup,
    private val authorize: () -> Boolean,
) {
    private val token = host.windowToken
    private var child: View? = null
    private var activeLease: Lease? = null
    private var generation = 0L
    private var mounting = false
    private var detaching = false
    private var disposed = false
    private var orphanedChild: View? = null
    var lastFailure: Throwable? = null
        private set

    class Lease internal constructor(internal val generation: Long)

    private fun validHost(): Boolean = !disposed && !activity.isDestroyed && !activity.isFinishing &&
        activity.hasWindowFocus() && token != null && host is FrameLayout && host.isAttachedToWindow && host.windowToken === token &&
        host.rootView === activity.window.decorView && activity.window.decorView.windowToken === token &&
        activity.window.decorView.windowVisibility == View.VISIBLE

    /** The page is created only after the host was observed idle and the coordinator has authorized
     * this exact request. Failed factory/attach does not transfer authority to an OEM sibling. */
    fun mount(factory: () -> View): Lease? {
        check(Looper.myLooper() === Looper.getMainLooper())
        if (child != null || mounting || detaching || !validHost()) return null
        mounting = true
        val expectedGeneration = generation
        var next: View? = null
        return try {
            if (!authorize() || !validHost() || generation != expectedGeneration) return null
            next = factory()
            if (next.parent != null || !authorize() || !validHost() || generation != expectedGeneration || next.parent != null) return null
            val lease = Lease(++generation)
            child = next
            activeLease = lease
            host.addView(next, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            if (child !== next || !authorize() || activeLease !== lease || generation != lease.generation ||
                next.parent !== host || !validHost()) {
                unmount(lease)
                null
            } else lease
        } catch (failure: Exception) {
            lastFailure = failure
            if (child === next) {
                child = null
                activeLease = null
                generation++
                if (next?.parent === host) {
                    remove(next)
                }
            }
            null
        } finally {
            mounting = false
        }
    }

    fun current(lease: Lease): View? {
        check(Looper.myLooper() === Looper.getMainLooper())
        val view = child ?: return null
        if (activeLease !== lease || !validHost() || !authorize()) return null
        return view.takeIf { activeLease === lease && child === it && lease.generation == generation && it.parent === host && validHost() }
    }

    /** Only the Shelf root is translated; native workspace state belongs to the host. */
    fun render(lease: Lease, fraction: Float): Boolean {
        val view = current(lease) ?: return false
        val offset = Route3Geometry.shelfOffset(host.width, fraction, host.layoutDirection == View.LAYOUT_DIRECTION_RTL) ?: return false
        view.translationX = offset
        return current(lease) === view
    }

    /** Invalidates the lease before a detach that can synchronously reenter Launcher callbacks. */
    fun unmount(lease: Lease): Boolean {
        check(Looper.myLooper() === Looper.getMainLooper())
        if (activeLease !== lease || lease.generation != generation) return false
        val view = child ?: return false
        child = null
        activeLease = null
        generation++
        return remove(view)
    }

    fun dispose() {
        check(Looper.myLooper() === Looper.getMainLooper())
        disposed = true
        val view = child ?: orphanedChild
        child = null
        activeLease = null
        generation++
        if (view != null) remove(view)
    }

    private fun remove(view: View): Boolean {
        if (view.parent !== host) {
            if (orphanedChild === view) orphanedChild = null
            return true
        }
        if (detaching) return false
        detaching = true
        return try {
            host.removeView(view)
            check(view.parent !== host) { "Shelf child was not detached" }
            if (orphanedChild === view) orphanedChild = null
            true
        } catch (failure: Exception) {
            lastFailure = failure
            // Preserve only the Shelf child for explicit cleanup; never mount a second one.
            orphanedChild = view.takeIf { it.parent === host }
            disposed = true
            // Best effort on our own view only; no sibling or system navigation changes.
            orphanedChild?.let { runCatching { it.visibility = View.GONE } }
            false
        } finally {
            detaching = false
        }
    }
}
