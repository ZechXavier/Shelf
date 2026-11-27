package dev.roy.applibrary.lsp.route3

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.WindowInsets
import dev.roy.applibrary.lsp.screenVisibleRect
import dev.roy.applibrary.lsp.route3.catalog.Route3NativeIconSample
import dev.roy.applibrary.lsp.route3.Route3StaticIconGeometry.Bounds
import dev.roy.applibrary.lsp.route3.Route3StaticIconGeometry.ComparisonPlacement

/** Unregistered, single-icon lab overlay. It uses the inert preview phase only: no touch, Back,
 * focus, accessibility actions, app launch or automatic re-entry. Neither mount nor draw proves
 * presentation. Placement and independent, current vacancy evidence are in physical screen pixels. */
internal object Route3IconComparison {
    fun mountForLab(
        activity: Activity,
        host: Route3StandardHostRead,
        permit: Route3LabArm.Permit,
        sample: Route3WorkspaceIconCoreRead.StaticLayers,
        placement: ComparisonPlacement,
        readScope: () -> Route3NativeIconSample.Scope?,
        vacancyCurrent: () -> Boolean,
    ): Route3IconComparisonLifetime? {
        check(Looper.myLooper() === Looper.getMainLooper())
        val before = host.read() ?: return null
        val window = before.window
        val decor = activity.window.decorView
        val scope = sample.sourceScope
        if (!scope.valid() || sample.sourceWindow !== window || decor.windowToken !== window ||
            before.workspace.rootView !== decor || decor.display?.displayId != scope.display ||
            !permit.availableFor(window, scope.display) ||
            !placement.valid(sample.sourceFootprint, sample.sourceSize, safeScreen(decor) ?: return null) ||
            !vacancyCurrent() || !permit.consume(window, scope.display)) return null

        val handler = Handler(Looper.getMainLooper())
        var surface: Route3OverlaySurface? = null
        var child: IconView? = null
        var accepted = false
        val lifetime = Route3IconComparisonLifetime(SystemClock::uptimeMillis, stillValid = {
            permit.usable(window, scope.display) && activity.window.decorView === decor && decor.windowToken === window &&
                !activity.isFinishing && !activity.isDestroyed && decor.isAttachedToWindow && decor.hasWindowFocus() &&
                decor.display?.displayId == scope.display && decor.resources.displayMetrics.densityDpi == scope.densityDpi &&
                readScope() == scope && vacancyCurrent() && safeScreen(decor)?.let {
                    placement.valid(sample.sourceFootprint, sample.sourceSize, it)
                } == true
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
                    check(material.callback == null && placement.target.sameSize(material.bounds.let {
                        Bounds(it.left, it.top, it.right, it.bottom)
                    }))
                    IconView(activity, material, placement.target, handler, lifetime).also { child = it }
                } ?: return@start false
                slot.render(ticket, 1f)
            }
            return if (accepted) lifetime else null
        } finally {
            if (!accepted) lifetime.close()
        }
    }

    private fun safeScreen(decor: View): Bounds? {
        val frame = decor.screenVisibleRect() ?: return null
        val insets = decor.rootWindowInsets?.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or
            WindowInsets.Type.systemGestures() or WindowInsets.Type.mandatorySystemGestures()) ?: return null
        frame.inset(insets.left, insets.top, insets.right, insets.bottom)
        if (frame.isEmpty) return null
        return Bounds(frame.left, frame.top, frame.right, frame.bottom)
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
            if (ending || !lifetime.canDraw() || !isAttachedToWindow || !hasWindowFocus()) {
                if (!lifetime.canUse() || !hasWindowFocus()) endLater()
                return
            }
            val local = localPlacement() ?: run { endLater(); return }
            val checkpoint = canvas.save()
            try {
                canvas.clipRect(local.left, local.top, local.right, local.bottom)
                canvas.translate((local.left.toLong() - icon.bounds.left).toFloat(), (local.top.toLong() - icon.bounds.top).toFloat())
                icon.draw(canvas) // Only the new handle; no mutation of original bounds or renderer.
            } catch (_: Exception) { endLater() } catch (_: LinkageError) { endLater() }
            finally { canvas.restoreToCount(checkpoint) }
        }

        private fun localPlacement(): Bounds? {
            var node: View? = this
            repeat(16) {
                val current = node ?: return null
                if (!current.matrix.isIdentity) return null
                if (current === rootView) {
                    val frame = screenVisibleRect() ?: return null
                    if (frame.width() != width || frame.height() != height) return null
                    return placement.localTo(Bounds(frame.left, frame.top, frame.right, frame.bottom))
                }
                node = current.parent as? View
            }
            return null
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
