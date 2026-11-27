package dev.roy.applibrary.lsp.route3

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Point
import android.os.Looper
import android.view.View

/** Supplemental framework check for an already selected lab window. No listeners or wallpaper
 * queries. A stable Configuration does not prove an OEM theme, icon mask or wallpaper is stable;
 * those still need the independent expected appearance source supplied by the lab caller. */
internal class Route3WindowAppearanceFence private constructor(private val appearance: Route3AppearanceFence<Snapshot>) {
    private data class Snapshot(
        val config: Configuration,
        val display: Int,
        val density: Int,
        val displayMode: Int,
        val layoutDirection: Int,
        val width: Int,
        val height: Int,
        val origin: Point,
    )

    fun current(): Boolean = Looper.myLooper() === Looper.getMainLooper() && appearance.current()

    companion object {
        /** Only accept the existing decor of the exact activity/window pair. */
        fun open(activity: Activity, expectedWindow: Any): Route3WindowAppearanceFence? {
            if (Looper.myLooper() !== Looper.getMainLooper()) return null
            return try {
                val decor = activity.window.peekDecorView() ?: return null
                val resources = activity.resources
                fun sample(): Snapshot? {
                    if (activity.isDestroyed || activity.isFinishing || activity.window.peekDecorView() !== decor ||
                        activity.resources !== resources || !decor.isAttachedToWindow ||
                        !decor.hasWindowFocus() || decor.windowVisibility != View.VISIBLE || decor.windowToken !== expectedWindow ||
                        decor.width <= 0 || decor.height <= 0) return null
                    val display = decor.display ?: return null
                    val density = resources.displayMetrics.densityDpi
                    if (density <= 0 || !display.isValid) return null
                    val coords = IntArray(2)
                    decor.getLocationOnScreen(coords)
                    return Snapshot(Configuration(resources.configuration), display.displayId, density, display.mode.modeId,
                        decor.layoutDirection, decor.width, decor.height, Point(coords[0], coords[1]))
                }
                val initial = sample() ?: return null
                val fence = Route3AppearanceFence(initial, ::sample)
                Route3WindowAppearanceFence(fence).takeIf { it.current() }
            } catch (_: Exception) { null } catch (_: LinkageError) { null }
        }
    }
}
