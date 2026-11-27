package dev.roy.applibrary.lsp.route3

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import dev.roy.applibrary.lsp.route3.catalog.Route3NativeIconSample

/** Unregistered, single-icon lab overlay. It uses the inert preview phase only: no touch, Back,
 * focus, accessibility actions, app launch or automatic re-entry. Neither mount nor draw proves
 * presentation. Placement is supplied in Shelf child coordinates by the independent lab setup. */
internal object Route3IconComparison {
    fun mountForLab(
        activity: Activity,
        host: Route3StandardHostRead,
        permit: Route3LabArm.Permit,
        sample: Route3WorkspaceIconCoreRead.StaticLayers,
        placement: Route3StaticIconGeometry.Bounds,
        readScope: () -> Route3NativeIconSample.Scope?,
    ): Route3IconComparisonLifetime? {
        check(Looper.myLooper() === Looper.getMainLooper())
        val before = host.read() ?: return null
        val window = before.window
        val decor = activity.window.decorView
        val scope = sample.sourceScope
        if (!scope.valid() || sample.sourceWindow !== window || decor.windowToken !== window ||
            before.workspace.rootView !== decor || decor.display?.displayId != scope.display ||
            !placement.square(512) || placement.left < 0 || placement.top < 0 ||
            !permit.consume(window, scope.display)) return null

        val handler = Handler(Looper.getMainLooper())
        var surface: Route3OverlaySurface? = null
        var child: IconView? = null
        var accepted = false
        val lifetime = Route3IconComparisonLifetime(SystemClock::uptimeMillis, stillValid = {
            permit.usable(window, scope.display) && activity.window.decorView === decor && decor.windowToken === window &&
                !activity.isFinishing && !activity.isDestroyed && decor.isAttachedToWindow && decor.hasWindowFocus() &&
                decor.display?.displayId == scope.display && decor.resources.displayMetrics.densityDpi == scope.densityDpi &&
                readScope() == scope
        }, schedule = { deadline, action ->
            val task = Runnable(action)
            if (handler.postAtTime(task, deadline)) ({ handler.removeCallbacks(task) }) else null
        }, release = {
            permit.revoke()
            handler.removeCallbacksAndMessages(null) // This experiment's own Handler only.
            child?.clear()
            child = null
            surface?.dispose()
            surface = null
        })
        try {
            val slot = Route3OverlaySurface.resolveForLab(activity, before.slot) {
                lifetime.canUse() && host.read()?.sameOwnerAndSequence(before) == true && lifetime.canUse()
            } ?: return null
            surface = slot
            accepted = lifetime.start {
                val ticket = slot.mount {
                    val material = checkNotNull(sample.takeForDisplay())
                    check(material.callback == null && placement.right - placement.left == material.bounds.width() &&
                        placement.bottom - placement.top == material.bounds.height())
                    IconView(activity, material, placement, handler, lifetime).also { child = it }
                } ?: return@start false
                slot.render(ticket, 1f)
            }
            return if (accepted) lifetime else null
        } finally {
            if (!accepted) lifetime.close()
        }
    }

    private class IconView(
        context: Context,
        private var sample: Drawable?,
        private val placement: Route3StaticIconGeometry.Bounds,
        private val handler: Handler,
        private val lifetime: Route3IconComparisonLifetime,
    ) : View(context) {
        private var ending = false
        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            isFocusable = false
            isClickable = false
        }

        override fun onDraw(canvas: Canvas) {
            val icon = sample ?: return
            if (ending || !lifetime.canDraw() || !isAttachedToWindow || !hasWindowFocus() ||
                placement.right > width || placement.bottom > height) {
                if (!lifetime.canUse() || !hasWindowFocus()) endLater()
                return
            }
            val checkpoint = canvas.save()
            try {
                canvas.clipRect(placement.left, placement.top, placement.right, placement.bottom)
                canvas.translate((placement.left - icon.bounds.left).toFloat(), (placement.top - icon.bounds.top).toFloat())
                icon.draw(canvas) // Only the new handle; no mutation of original bounds or renderer.
            } catch (_: Exception) { endLater() } catch (_: LinkageError) { endLater() }
            finally { canvas.restoreToCount(checkpoint) }
        }

        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            if (!hasWindowFocus && sample != null) endLater()
            super.onWindowFocusChanged(hasWindowFocus)
        }

        // Do not remove an ancestor from inside View dispatch/layout/drawing. Suppress future draws
        // first; cleanup uses the independent Handler (or the original deadline if posting fails).
        private fun endLater() {
            if (ending) return
            clear()
            handler.post { lifetime.close() }
        }

        fun clear() {
            ending = true
            sample = null
            invalidate()
        }
    }
}
