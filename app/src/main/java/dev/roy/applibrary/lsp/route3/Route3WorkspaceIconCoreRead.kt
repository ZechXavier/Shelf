package dev.roy.applibrary.lsp.route3

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.VectorDrawable
import android.os.Looper
import android.view.View
import dev.roy.applibrary.lsp.screenVisibleRect
import dev.roy.applibrary.lsp.route3.catalog.CatalogAppKey
import dev.roy.applibrary.lsp.route3.catalog.Route3NativeIconSample
import dev.roy.applibrary.lsp.route3.ui.Route3OwnedIcon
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

    /** A brand-new OEM Drawable, plus a separately cloned static badge. One-use diagnostic only. */
    class StaticLayers internal constructor(private var drawable: Drawable?, private var bitmap: Bitmap?,
                                            val sourceScope: Route3NativeIconSample.Scope,
                                            val sourceApp: CatalogAppKey,
                                            val sourceWindow: Any,
                                            val sourceFootprint: Route3StaticIconGeometry.Bounds,
                                            val sourceSize: Route3StaticIconGeometry.Bounds) :
        Route3NativeIconSample.Owned<Drawable> {
        override val material: Drawable get() = checkNotNull(drawable)
        /** Transfers the unpublished result. After rendering, allow normal GC instead of recycling
         * a bitmap the render thread may still have in an already-recorded display list. */
        internal fun takeForDisplay(): Drawable? = drawable.also { drawable = null; bitmap = null }

        internal fun takeForRow(current: () -> Boolean): Route3OwnedIcon<Drawable>? {
            val icon = drawable ?: return null
            val pixels = bitmap ?: return null
            val owned = Route3OwnedIcon(icon, diagnostic = current) { _, published ->
                if (!published) pixels.recycle()
            }
            drawable = null
            bitmap = null
            return owned
        }
        override fun discard() {
            drawable = null
            val owned = bitmap
            bitmap = null
            owned?.recycle()
        }
    }

    fun captureStaticLayersAfterBind(icon: View, originalItem: Any, nativeBind: Long,
                                    readScope: () -> Route3NativeIconSample.Scope?): StaticLayers? {
        if (Looper.myLooper() !== Looper.getMainLooper()) return null
        val observation = Route3NativeIconSample.Observed(expected, scope, nativeBind, Route3NativeIconSample.MaterialKind.Workspace)
        return admission.acquire(observation, readScope) {
            val before = source(icon, originalItem, allowBadge = true) ?: return@acquire null
            val badge = before.badge
            val geometry = before.layers
            val sourceRect = icon.screenVisibleRect() ?: return@acquire null
            if (sourceRect.width() != icon.width || sourceRect.height() != icon.height) return@acquire null
            val bits = before.bmp.copy(Bitmap.Config.ARGB_8888, false) ?: return@acquire null
            if (bits === before.bmp) return@acquire null
            var keep = false
            try {
                if (!independentCopy(bits, before.bmp)) return@acquire null
                val newBadge = if (badge == null) null else {
                    val copy = badge.constantState?.newDrawable(icon.resources, icon.context.theme) as? VectorDrawable ?: return@acquire null
                    if (copy === badge || copy.callback != null || copy.mutate() !== copy || !eligibleBadge(copy) ||
                        copy.intrinsicWidth != badge.intrinsicWidth || copy.intrinsicHeight != badge.intrinsicHeight) return@acquire null
                    copy
                }
                val out = api.layers.newIcon.newInstance(bits, before.iconColor) as? Drawable ?: return@acquire null
                if (out === before.drawable || out.callback != null || !ordinaryDrawable(out) ||
                    api.bitmap.invoke(out) !== bits || api.badge.invoke(out) != null) return@acquire null
                val base = geometry.base
                out.setBounds(base.left, base.top, base.right, base.bottom)
                if (newBadge != null) api.layers.setBadge.invoke(out, newBadge)
                val candidateGeometry = Route3StaticIconGeometry.Layers(bounds(out.bounds), newBadge?.let { bounds(it.bounds) })
                if (api.badge.invoke(out) !== newBadge || (newBadge != null && !eligibleBadge(newBadge)) ||
                    !geometry.agreesWith(candidateGeometry)) return@acquire null
                val after = source(icon, originalItem, allowBadge = true) ?: return@acquire null
                if (!before.matches(after) || icon.screenVisibleRect() != sourceRect) return@acquire null
                val result = StaticLayers(out, bits, scope, expected, baseline.window, bounds(sourceRect), geometry.base)
                keep = true
                result
            } finally { if (!keep) bits.recycle() }
        } as? StaticLayers
    }

    private fun independentCopy(copy: Bitmap, original: Bitmap) = !copy.isMutable && !copy.isRecycled &&
        copy.config == original.config && copy.width == original.width && copy.height == original.height &&
        copy.colorSpace == original.colorSpace && copy.isPremultiplied == original.isPremultiplied &&
        copy.hasAlpha() == original.hasAlpha() && copy.density == original.density

    private fun bounds(rect: Rect) = Route3StaticIconGeometry.Bounds(rect.left, rect.top, rect.right, rect.bottom)

    private fun eligibleBadge(badge: VectorDrawable) = badge.javaClass === VectorDrawable::class.java && badge.isVisible &&
        !badge.isStateful && badge.colorFilter == null && badge.alpha == 255 && !badge.isAutoMirrored && badge.level == 0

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
                accepted = after != null && before.matches(after) && independentCopy(pixels, before.bmp)
                if (accepted) owned else null
            } finally { if (!accepted) owned.discard() }
        }
    }

    private class Source(val view: View, val cell: View, val container: View, val drawable: Drawable, val bmp: Bitmap,
                         val badge: VectorDrawable?, val layers: Route3StaticIconGeometry.Layers, val iconColor: Int) {
        private val generation = bmp.generationId
        fun matches(other: Source): Boolean = view === other.view && cell === other.cell && container === other.container &&
            drawable === other.drawable && bmp === other.bmp && generation == other.generation && badge === other.badge &&
            layers == other.layers && iconColor == other.iconColor
    }

    /** The real native initializer may finish before the icon is attached or laid out.
     * Later capture separately checks the exact actual cell, window, bitmap and layers. */
    internal fun boundDrawable(icon: View, item: Any, cell: Any): Drawable? {
        if (icon.javaClass !== api.iconType || item.javaClass !== api.workspaceItem ||
            !api.cellType.isInstance(cell) || (cell as View).parent !== baseline.workspace ||
            icon.tag !== item || api.presentation.getInt(icon) != 0 || !expectedItem(item)) return null
        return (api.icon.invoke(icon) as? Drawable)?.takeIf { it.javaClass === api.drawableType }
    }

    internal fun inIntendedCell(icon: View, cell: Any): Boolean {
        val container = icon.parent as? View ?: return !icon.isAttachedToWindow
        return container.javaClass === api.containerType && container.parent === cell &&
            api.children.invoke(cell) === container
    }

    private fun expectedItem(originalItem: Any): Boolean {
        // Read the explicit stored Intent; getTargetComponent() can enter OEM redirect/fallback logic.
        val intent = api.intent.get(originalItem) as? Intent ?: return false
        return api.itemType.getInt(originalItem) == 0 && api.itemContainer.getInt(originalItem) == -100 && api.status.getInt(originalItem) == 0 &&
            api.user.get(originalItem) == expected.user && intent.component == expected.component &&
            intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER)
    }

    private fun source(icon: View, originalItem: Any, allowBadge: Boolean = false): Source? {
        val now = host.read() ?: return null
        if (!baseline.sameOwnerAndSequence(now) || icon.javaClass !== api.iconType || originalItem.javaClass !== api.workspaceItem ||
            !icon.isAttachedToWindow || !icon.isShown || !icon.isLaidOut || icon.windowToken !== baseline.window ||
            icon.display?.displayId != scope.display || icon.resources.displayMetrics.densityDpi != scope.densityDpi ||
            icon.tag !== originalItem || api.presentation.getInt(icon) != 0) return null
        val container = icon.parent as? View ?: return null
        val cell = container.parent as? View ?: return null
        if (container.javaClass !== api.containerType || !api.cellType.isInstance(cell) || cell.parent !== baseline.workspace ||
            api.children.invoke(cell) !== container) return null
        val drawable = boundDrawable(icon, originalItem, cell) ?: return null
        if (!ordinaryDrawable(drawable)) return null
        val rawBadge = api.badge.invoke(drawable)
        val badge = if (rawBadge == null) null else {
            val vector = rawBadge as? VectorDrawable ?: return null
            if (!allowBadge || vector.callback !== drawable || !eligibleBadge(vector) || api.layers.badgeVisible.invoke(drawable) != true) return null
            vector
        }
        val layers = Route3StaticIconGeometry.Layers(bounds(drawable.bounds), badge?.let { bounds(it.bounds) })
        if (!layers.valid()) return null
        val bmp = api.bitmap.invoke(drawable) as? Bitmap ?: return null
        if (bmp.isRecycled || bmp.config != Bitmap.Config.ARGB_8888 || bmp.width !in 2..512 || bmp.height !in 2..512 ||
            bmp.colorSpace?.isSrgb != true || icon.tag !== originalItem) return null
        return Source(icon, cell, container, drawable, bmp, badge, layers, api.layers.iconColor.getInt(drawable))
    }

    private fun ordinaryDrawable(drawable: Drawable): Boolean = drawable.javaClass === api.drawableType &&
        drawable.isVisible && drawable.alpha == 255 && drawable.colorFilter == null &&
        api.cover.invoke(drawable) == null && api.disabled.invoke(drawable) == false && api.layers.scale.invoke(drawable) == 1f &&
        api.layers.transX.getFloat(drawable) == 0f && api.layers.transY.getFloat(drawable) == 0f &&
        api.layers.subLayer.invoke(drawable) == null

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
        val layers = LayerApi()

        inner class LayerApi {
            val newIcon = drawableType.getConstructor(Bitmap::class.java, Int::class.javaPrimitiveType!!)
            val setBadge = fast.getDeclaredMethod("setBadge", Drawable::class.java).apply {
                check(returnType == Void.TYPE && Modifier.isPublic(modifiers) && !Modifier.isStatic(modifiers) && !isBridge)
            }
            val scale = getter(fast, "getScale", Float::class.javaPrimitiveType!!)
            val subLayer = getter(fast, "getSubLayerBitmap", Bitmap::class.java)
            val badgeVisible = getter(fast, "isBadgeVisible", Boolean::class.javaPrimitiveType!!)
            val iconColor = protectedField("mIconColor", Int::class.javaPrimitiveType!!, final = true)
            val transX = protectedField("mTransX", Float::class.javaPrimitiveType!!, final = false)
            val transY = protectedField("mTransY", Float::class.javaPrimitiveType!!, final = false)

            private fun protectedField(name: String, expected: Class<*>, final: Boolean) = fast.getDeclaredField(name).apply {
                check(type === expected && Modifier.isProtected(modifiers) && !Modifier.isStatic(modifiers) &&
                    Modifier.isFinal(modifiers) == final)
                isAccessible = true
            }
        }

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
