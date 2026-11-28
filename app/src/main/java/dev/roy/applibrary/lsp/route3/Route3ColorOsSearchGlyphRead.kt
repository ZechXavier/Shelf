package dev.roy.applibrary.lsp.route3

import android.content.Context
import android.graphics.drawable.VectorDrawable
import android.os.Looper
import dev.roy.applibrary.lsp.route3.ui.Route3NativeSearchGlyph

/** Native COUI asset only. Does not inflate a search container, start a search or alter the theme. */
internal object Route3ColorOsSearchGlyphRead {
    private const val PACKAGE = "com.android.launcher"
    private val SUPPORTED_VERSIONS = setOf(170030012L, 170050004L)
    private const val GLYPH = "coui_search_view_icon_normal"
    private const val INK = "couiColorSecondNeutral"

    fun read(context: Context): Route3NativeSearchGlyph? {
        if (Looper.myLooper() !== Looper.getMainLooper() || context.packageName != PACKAGE) return null
        return try {
            if (context.packageManager.getPackageInfo(PACKAGE, 0).longVersionCode !in SUPPORTED_VERSIONS) return null
            val resources = context.resources
            val theme = context.theme ?: return null
            fun id(type: String, name: String): Int {
                val value = resources.getIdentifier(name, type, PACKAGE)
                check(value != 0 && resources.getResourceName(value) == "$PACKAGE:$type/$name")
                return value
            }
            val attrs = theme.obtainStyledAttributes(intArrayOf(id("attr", INK)))
            val color = try {
                val colors = attrs.getColorStateList(0) ?: return null
                if (colors.isStateful) return null
                colors.defaultColor
            } finally { attrs.recycle() }
            val original = resources.getDrawable(id("drawable", GLYPH), theme)
            val copy = original.constantState?.newDrawable(resources, theme)?.mutate() as? VectorDrawable ?: return null
            val px = (20 * resources.displayMetrics.density + 0.5f).toInt()
            if (copy === original || copy.callback != null || copy.isStateful || copy.alpha != 255 ||
                px <= 0 || copy.intrinsicWidth != px || copy.intrinsicHeight != px) return null
            Route3NativeSearchGlyph(copy, color)
        } catch (_: Exception) { null } catch (_: LinkageError) { null }
    }
}
