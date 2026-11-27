package dev.roy.applibrary.lsp.route3

import android.app.Activity
import android.os.Looper
import android.view.MotionEvent
import dev.roy.applibrary.lsp.common.terminalSample
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Unregistered observation adapter for the saved 17.3.12 firmware. Reads controller fields;
 * never finds/clears a controller, injects a proxy event, or invokes an OEM dispatcher itself. */
internal class Route3WorkspaceTerminalRead private constructor(
    private val activity: Activity,
    private val host: Route3StandardHostRead,
    private val before: Route3StandardHostRead.Evidence,
    private val api: Api,
) {
    private val decor = activity.window.peekDecorView()
    private val trace = Route3WorkspaceTerminalTrace(before.workspace)

    private fun sameWindow(): Boolean = decor != null && activity.window.peekDecorView() === decor &&
        decor.windowToken === before.window && before.slot.windowToken === before.window && before.workspace.windowToken === before.window &&
        decor.isAttachedToWindow && before.slot.rootView === decor && before.workspace.rootView === decor

    private fun controllers(): Route3WorkspaceTerminalTrace.Controllers? {
        if (!sameWindow()) return null
        val slot = before.slot
        return Route3WorkspaceTerminalTrace.Controllers(api.flags.getInt(slot), api.active.get(slot) != null,
            api.proxy.get(slot) != null, api.consumer.get(slot) != null)
    }

    fun observeLauncher(method: Method, receiver: Any?, event: MotionEvent?, original: () -> Boolean): Boolean {
        if (!main() || method != api.launcherDispatch || receiver !== activity) return original()
        return trace.outer(sample(event), ::controllers, original)
    }

    fun observeWorkspace(method: Method, receiver: Any?, event: MotionEvent?, original: () -> Boolean): Boolean {
        if (!main() || method != api.workspaceTouch) return original()
        return trace.workspace(receiver, sample(event), original)
    }

    /** One local positive signal only. No Route3TerminalHandoff.Observation is manufactured here. */
    fun takeCandidate(request: Route3TerminalHandoff): Boolean {
        if (!main() || request.eligibility.window !== before.window || request.eligibility.host !== before.slot) return false
        val now = host.read() ?: return false
        if (now.owner !== before.owner || now.window !== before.window || now.slot !== before.slot ||
            now.workspace !== before.workspace || now.sequence != request.eligibility.sequence ||
            now.modeIdentity !== request.eligibility.modeIdentity || !sameWindow()) return false
        return trace.takeFor(request.terminal)
    }

    fun close() { check(main()); trace.close() }

    private fun sample(event: MotionEvent?) = try { event?.let(::terminalSample) }
        catch (_: Exception) { null } catch (_: LinkageError) { null }

    private class Api(loader: ClassLoader, launcher: Class<*>) {
        private val workspace = loader.loadClass("com.android.launcher3.OplusWorkspace")
        private val dragLayer = loader.loadClass("com.android.launcher3.views.BaseDragLayer")
        private val controller = loader.loadClass("com.android.launcher3.util.TouchController")
        val launcherDispatch = method(launcher, "dispatchTouchEvent")
        val workspaceTouch = method(workspace, "onTouchEvent")
        val flags = field("mTouchDispatchState", Int::class.javaPrimitiveType!!, Modifier.PRIVATE)
        val active = field("mActiveController", controller, Modifier.PROTECTED)
        val proxy = field("mProxyTouchController", controller, Modifier.PROTECTED)
        val consumer = field("mLastHandleProxyTouchEventConsumer",
            loader.loadClass("com.android.launcher3.views.BaseDragLayer\$ProxyTouchEventConsumer"), Modifier.PRIVATE)

        private fun method(owner: Class<*>, name: String) = owner.getDeclaredMethod(name, MotionEvent::class.java).apply {
            check(returnType == Boolean::class.javaPrimitiveType && modifiers == Modifier.PUBLIC && !isBridge)
        }

        private fun field(name: String, expected: Class<*>, access: Int) = dragLayer.getDeclaredField(name).apply {
            check(type === expected && modifiers == access)
            isAccessible = true // Read only.
        }
    }

    companion object {
        private fun main() = Looper.myLooper() === Looper.getMainLooper()

        fun bindForLab(activity: Activity, host: Route3StandardHostRead): Route3WorkspaceTerminalRead? {
            if (!main()) return null
            return try {
                val before = host.read() ?: return null
                val decor = activity.window.peekDecorView() ?: return null
                if (decor.windowToken !== before.window || before.workspace.rootView !== decor || before.slot.rootView !== decor) return null
                val loader = activity.javaClass.classLoader ?: return null
                val launcher = loader.loadClass("com.android.launcher.Launcher")
                if (!launcher.isInstance(activity) || before.workspace.javaClass.name != "com.android.launcher3.OplusWorkspace") return null
                Route3WorkspaceTerminalRead(activity, host, before, Api(loader, launcher))
            } catch (_: Exception) { null } catch (_: LinkageError) { null }
        }
    }
}
