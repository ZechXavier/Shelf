package dev.roy.applibrary.lsp.route3

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import kotlin.math.abs

/** Reads an actual Launcher resource in an already-validated lab window. There is no caller in
 * default builds. No FolderInfo, folder instance, blur registration or host background is used. */
internal object Route3FolderMaterialRead {
    private const val PACKAGE = "com.android.launcher"

    /** This is still a translucent asset, not a full material. A compositor needs separate proof
     * of the same backdrop and geometry before assigning it as the visible Shelf background. */
    class Material internal constructor(val background: GradientDrawable, val iconPx: Int, val insetPx: Int)

    fun read(activity: Activity, host: Route3StandardHostRead,
             observation: Route3FolderMaterialChoice.Observation,
             currentAppearance: () -> Route3FolderMaterialChoice.Appearance?): Material? {
        if (Looper.myLooper() !== Looper.getMainLooper() || activity.packageName != PACKAGE) return null
        return try {
            val before = host.read() ?: return null
            val decor = activity.window.decorView
            val resources = activity.resources
            val theme = activity.theme
            val appearance = currentAppearance() ?: return null
            val asset = Route3FolderMaterialChoice.choose(observation, appearance) ?: return null
            if (before.window !== appearance.window || decor.windowToken !== before.window || decor !== before.workspace.rootView ||
                resources.displayMetrics.densityDpi != appearance.densityDpi) return null

            fun id(name: String, type: String): Int {
                val value = resources.getIdentifier(name, type, PACKAGE)
                check(value != 0 && resources.getResourceName(value) == "$PACKAGE:$type/$name")
                return value
            }
            val expectedColor = resources.getColor(id(asset.colorName, "color"), theme)
            val radiusPx = resources.getDimensionPixelSize(id("big_folder_bg_radius", "dimen")).toFloat()
            val iconPx = resources.getDimensionPixelSize(id("big_folder_icon_default_size", "dimen"))
            val insetPx = resources.getDimensionPixelSize(id("big_folder_content_padding", "dimen"))
            if (radiusPx <= 0f || !radiusPx.isFinite() || iconPx <= 0 || insetPx <= 0) return null
            val resourceDrawable = resources.getDrawable(id(asset.drawableName, "drawable"), theme)
            val copy = resourceDrawable.constantState?.newDrawable(resources, theme) ?: return null
            if (copy === resourceDrawable || copy.callback != null || copy.javaClass !== GradientDrawable::class.java) return null
            val shape = copy.mutate() as? GradientDrawable ?: return null
            if (shape !== copy || shape.callback != null || shape.shape != GradientDrawable.RECTANGLE ||
                shape.colors != null || shape.color?.isStateful != false || shape.color?.defaultColor != expectedColor ||
                abs(shape.cornerRadius - radiusPx) > 0.02f) return null
            val afterAppearance = currentAppearance() ?: return null
            val after = host.read() ?: return null
            if (!appearance.matches(afterAppearance) || !before.sameOwnerAndSequence(after) || decor !== activity.window.decorView ||
                decor.windowToken !== before.window || resources.displayMetrics.densityDpi != appearance.densityDpi) return null
            Material(shape, iconPx, insetPx)
        } catch (_: Exception) { null } catch (_: LinkageError) { null }
    }
}
