package dev.roy.applibrary.lsp.route3

import android.app.Activity
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import dev.roy.applibrary.lsp.route3.catalog.CatalogAppKey
import dev.roy.applibrary.lsp.route3.catalog.Route3NativeIconSample.Scope
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Unregistered relay for reports of the exact 17.3.12 OEM shortcut initializer. The relay never
 * invokes or registers the Method; a future authorized experiment must supply the original call. */
internal class Route3WorkspaceBindRead private constructor(
    private val activity: Activity,
    private val initializer: Method,
    private val source: Route3WorkspaceIconCoreRead,
    private val readScope: () -> Scope?,
    scope: Scope,
) {
    private val trace = Route3WorkspaceBindTrace<View>(scope, SystemClock::uptimeMillis)

    fun <R> observe(method: Method, receiver: Any?, args: Array<out Any?>, original: () -> R): R {
        if (Looper.myLooper() !== Looper.getMainLooper() || method != initializer || receiver !== activity || args.size != 4) {
            return original()
        }
        val icon = args[0] as? View ?: return original()
        val item = args[1]
        val cell = args[2] as? ViewGroup
        return trace.observe(icon, item, cell, readScope, {
            if (args[3] != false || item == null || cell == null) null else source.boundDrawable(icon, item, cell)
        }, original)
    }

    /** Can be polled by an authorized lab integration only after OEM dispatch/layout. The relay
     * neither arranges layout nor supplies new permissions if the original record expired. */
    fun takeStaticLayers(): Route3WorkspaceIconCoreRead.StaticLayers? {
        if (Looper.myLooper() !== Looper.getMainLooper()) return null
        return trace.take(readScope, matches = { view, item, cell, drawable ->
            source.boundDrawable(view, item, cell) === drawable && source.inIntendedCell(view, cell)
        }, laidOut = { view -> view.isAttachedToWindow && view.isLaidOut && !view.isLayoutRequested && view.width > 0 && view.height > 0 },
            capture = { view, item, bind -> source.captureStaticLayersAfterBind(view, item, bind, readScope) })
    }

    fun retire() {
        check(Looper.myLooper() === Looper.getMainLooper())
        trace.retire()
    }

    companion object {
        fun bindForLab(activity: Activity, host: Route3StandardHostRead, scope: Scope, expected: CatalogAppKey,
                       readScope: () -> Scope?): Route3WorkspaceBindRead? {
            if (Looper.myLooper() !== Looper.getMainLooper()) return null
            return try {
                if (!scope.valid() || readScope() != scope) return null
                val loader = activity.javaClass.classLoader ?: return null
                val launcher = loader.loadClass("com.android.launcher.Launcher")
                if (!launcher.isInstance(activity)) return null
                val method = launcher.getDeclaredMethod("initShortcutView",
                    loader.loadClass("com.android.launcher3.BubbleTextView"),
                    loader.loadClass("com.android.launcher3.model.data.WorkspaceItemInfo"),
                    ViewGroup::class.java, Boolean::class.javaPrimitiveType!!)
                if (method.returnType != Void.TYPE || !Modifier.isPublic(method.modifiers) ||
                    Modifier.isStatic(method.modifiers) || Modifier.isAbstract(method.modifiers) || method.isBridge) return null
                val probe = Route3WorkspaceIconCoreRead.bindForLab(activity, host, scope, expected) ?: return null
                Route3WorkspaceBindRead(activity, method, probe, readScope, scope)
            } catch (_: Exception) { null } catch (_: LinkageError) { null }
        }
    }
}
