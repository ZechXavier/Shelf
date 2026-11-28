package dev.roy.applibrary.lsp.route3

import android.content.Context
import dev.roy.applibrary.lsp.route3.ui.Route3NativeColors

/** Read only two checked, opaque resources from the active Launcher resource table. No theme
 * overlay, drawer inflation, wallpaper sample, cached Resources, state, or observer registration. */
internal object Route3ColorOsPaletteRead {
    private const val PACKAGE = "com.android.launcher"
    private val SUPPORTED_VERSIONS = setOf(170030012L, 170050004L)
    private const val SURFACE = "coui_color_surface"
    private const val TEXT = "launcher_all_apps_icon_text_color"

    fun read(context: Context): Route3NativeColors? {
        return try {
            if (context.packageName != PACKAGE || context.packageManager.getPackageInfo(PACKAGE, 0).longVersionCode !in SUPPORTED_VERSIONS) return null
            val resources = context.resources
            val theme = context.theme
            val surface = resources.getIdentifier(SURFACE, "color", PACKAGE)
            val text = resources.getIdentifier(TEXT, "color", PACKAGE)
            if (surface == 0 || text == 0 || resources.getResourcePackageName(surface) != PACKAGE ||
                resources.getResourcePackageName(text) != PACKAGE) return null
            Route3NativeColors(resources.getColor(surface, theme), resources.getColor(text, theme))
        } catch (_: Exception) { null } catch (_: LinkageError) { null }
    }
}
