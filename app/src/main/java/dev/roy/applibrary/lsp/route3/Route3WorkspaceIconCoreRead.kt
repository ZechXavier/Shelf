package dev.roy.applibrary.lsp.route3

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.os.Looper
import android.view.View
import dev.roy.applibrary.lsp.route3.catalog.CatalogAppKey
import dev.roy.applibrary.lsp.route3.catalog.Route3NativeIconSample
import java.lang.reflect.Modifier

/** Unregistered, local comparison probe only. A caller must observe an original workspace bind
 * and independently track the current lab window, catalog and appearance generations. This does
 * not enumerate the workspace or supply app icons to Shelf. It asks for no OEM writes or draw(). */
internal class Route3WorkspaceIconCoreRead private constructor(
    private val host: Route3StandardHostRead,
    private val baseline: Route3StandardHostRead.Evidence,
    private val scope: Route3NativeIconSample.Scope,
    private val expected: CatalogAppKey,
    private val api: Api,
) {
    /** Immutable copy of the native resolved base bitmap, not a faithful copy of the final View's
     * pixels. The sample deliberately does not claim live effects, shadows or native input. */
    class Core internal constructor(private var pixels: Bitmap?) : Route3NativeIconSample.Owned<Bitmap> {
        override val material: Bitmap get() = checkNotNull(pixels)
        override fun discard() { pixels?.recycle(); pixels = null }
    }

    private val admission = Route3NativeIconSample(expected, scope)

    /** Invoke only after original native binding, with its original item and ID. This is not a
     * way to create those facts. Carries no OEM View, model or live Drawable out of the call. */
    fun captureAfterBind(icon: View, originalItem: Any, nativeBind: Long,
                         readScope: () -> Route3NativeIconSample.Scope?): Route3NativeIconSample.Owned<Bitmap>? {
        if (Looper.myLooper() !== Looper.getMainLooper()) return null
        val observation = Route3NativeIconSample.Observed(expected, scope, nativeBind, Route3NativeIconSample.MaterialKind.Workspace)
        return admission.acquire(observation, readScope) {
            val before = source(icon, originalItem) ?: return@acquire null
            val pixels = before.bmp.copy(Bitmap.Config.ARGB_8888, false) ?: return@acquire null
            if (pixels === before.bmp) return@acquire null // Never dispose or alter a host-owned bitmap.
            val owned = Core(pixels)
            var accepted = false
            try {
                val after = source(icon, originalItem)
                accepted = after != null && before.matches(after) && !pixels.isMutable && !pixels.isRecycled &&
                    pixels.config == before.bmp.config && pixels.width == before.bmp.width && pixels.height == before.bmp.height &&
                    pixels.colorSpace == before.bmp.colorSpace
                if (accepted) owned else null
            } finally { if (!accepted) owned.discard() }
        }
    }

    private class Source(val view: View, val cell: View, val container: View, val drawable: Drawable, val bmp: Bitmap) {
        private val generation = bmp.generationId
        fun matches(other: Source): Boolean = view === other.view && cell === other.cell && container === other.container &&
            drawable === other.drawable && bmp === other.bmp && generation == other.generation
    }

    private fun source(icon: View, originalItem: Any): Source? {
        val now = host.read() ?: return null
        if (!baseline.sameOwnerAndSequence(now) || icon.javaClass !== api.iconType || originalItem.javaClass !== api.workspaceItem ||
            !icon.isAttachedToWindow || !icon.isShown || !icon.isLaidOut || icon.windowToken !== baseline.window ||
            icon.display?.displayId != scope.display || icon.resources.displayMetrics.densityDpi != scope.densityDpi ||
            icon.tag !== originalItem || api.presentation.getInt(icon) != 0) return null
        val container = icon.parent as? View ?: return null
        val cell = container.parent as? View ?: return null
        if (container.javaClass !== api.containerType || !api.cellType.isInstance(cell) || cell.parent !== baseline.workspace ||
            api.children.invoke(cell) !== container) return null
        // Restrict to real app items in the desktop container. Read the explicit stored Intent;
        // getTargetComponent() would enter OEM redirect/fallback logic, so it is not used here.
        val intent = api.intent.get(originalItem) as? Intent ?: return null
        if (api.itemType.getInt(originalItem) != 0 || api.itemContainer.getInt(originalItem) != -100 || api.status.getInt(originalItem) != 0 ||
            api.user.get(originalItem) != expected.user || intent.component != expected.component ||
            intent.action != Intent.ACTION_MAIN || !intent.hasCategory(Intent.CATEGORY_LAUNCHER)) return null
        val drawable = api.icon.invoke(icon) as? Drawable ?: return null
        if (drawable.javaClass !== api.drawableType || !drawable.isVisible || drawable.alpha != 255 || drawable.colorFilter != null ||
            api.badge.invoke(drawable) != null || api.cover.invoke(drawable) != null || api.disabled.invoke(drawable) != false) return null
        val bmp = api.bitmap.invoke(drawable) as? Bitmap ?: return null
        if (bmp.isRecycled || bmp.config != Bitmap.Config.ARGB_8888 || bmp.width !in 2..512 || bmp.height !in 2..512 ||
            bmp.colorSpace?.isSrgb != true || icon.tag !== originalItem) return null
        return Source(icon, cell, container, drawable, bmp)
    }

    private class Api(loader: ClassLoader) {
        val iconType = loader.loadClass("com.android.launcher3.OplusBubbleTextView")
        private val bubble = loader.loadClass("com.android.launcher3.BubbleTextView")
        val workspaceItem = loader.loadClass("com.android.launcher3.model.data.WorkspaceItemInfo")
        private val item = loader.loadClass("com.android.launcher3.model.data.ItemInfo")
        val cellType = loader.loadClass("com.android.launcher3.CellLayout")
        val containerType = loader.loadClass("com.android.launcher3.ShortcutAndWidgetContainer")
        val drawableType = loader.loadClass("com.oplus.icons.OplusFastBitmapDrawable")
        private val fast = loader.loadClass("com.android.launcher3.icons.FastBitmapDrawable")
        val presentation = bubble.getDeclaredField("mDisplay").apply {
            check(type == Int::class.javaPrimitiveType && Modifier.isProtected(modifiers) && Modifier.isFinal(modifiers) && !Modifier.isStatic(modifiers))
            isAccessible = true // Read only; presentation mode is never changed.
        }
        val intent = field(workspaceItem, "intent", Intent::class.java)
        val status = field(workspaceItem, "status", Int::class.javaPrimitiveType!!)
        val itemType = field(item, "itemType", Int::class.javaPrimitiveType!!)
        val itemContainer = field(item, "container", Int::class.javaPrimitiveType!!)
        val user = field(item, "user", android.os.UserHandle::class.java)
        val children = getter(cellType, "getShortcutsAndWidgets", containerType)
        val icon = getter(bubble, "getIcon", Drawable::class.java)
        val bitmap = getter(fast, "getBitmap", Bitmap::class.java)
        val badge = getter(drawableType, "getBadge", Drawable::class.java)
        val cover = getter(drawableType, "getCoverDrawable", loader.loadClass("com.oplus.icons.AbstractCoverDrawable"))
        val disabled = getter(fast, "isDisabled", Boolean::class.javaPrimitiveType!!)

        private fun getter(owner: Class<*>, name: String, type: Class<*>) = owner.getDeclaredMethod(name).apply {
            check(returnType === type && Modifier.isPublic(modifiers) && !Modifier.isStatic(modifiers) && !isBridge)
        }

        private fun field(owner: Class<*>, name: String, type: Class<*>) = owner.getDeclaredField(name).apply {
            check(this.type === type && Modifier.isPublic(modifiers) && !Modifier.isStatic(modifiers))
        }
    }

    companion object {
        fun bindForLab(activity: Activity, host: Route3StandardHostRead, scope: Route3NativeIconSample.Scope,
                       expected: CatalogAppKey): Route3WorkspaceIconCoreRead? {
            if (Looper.myLooper() !== Looper.getMainLooper() || !scope.valid() || scope.display != 0) return null
            return try {
                val baseline = host.read() ?: return null
                val decor = activity.window.decorView
                if (decor.windowToken !== baseline.window || decor !== baseline.workspace.rootView ||
                    decor.display?.displayId != scope.display || decor.resources.displayMetrics.densityDpi != scope.densityDpi) return null
                val loader = activity.javaClass.classLoader ?: return null
                Route3WorkspaceIconCoreRead(host, baseline, scope, expected, Api(loader))
            } catch (_: Exception) { null } catch (_: LinkageError) { null }
        }
    }
}
