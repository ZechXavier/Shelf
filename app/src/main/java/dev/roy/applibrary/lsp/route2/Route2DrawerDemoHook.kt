package dev.roy.applibrary.lsp.route2

import android.app.Activity
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import dev.roy.applibrary.lsp.FeatureConfig
import dev.roy.applibrary.lsp.HookLog
import dev.roy.applibrary.lsp.ShelfDebugCapture
import dev.roy.applibrary.lsp.ShelfDebugJournal.Event
import dev.roy.applibrary.lsp.compat.ModernHookRegistry
import io.github.libxposed.api.XposedInterface
import java.lang.ref.WeakReference

/** Opt-in binary entry for one explicit Drawer-only round. No model, warmup, navigation or
 * animation hooks. This entry does not establish that the first Home/presentation test passed. */
internal object Route2DrawerDemoHook {
    private const val PREFIX = "Shelf.DrawerDemo:"
    private var retainedPreferences: SharedPreferences? = null
    private var retainedListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    fun install(loader: ClassLoader, preferences: SharedPreferences): Throwable? = runCatching {
        val launcher = loader.loadClass("com.android.launcher.Launcher")
        val ui = Handler(Looper.getMainLooper())
        fun read() = Route2DrawerDemoArm.Snapshot(
            preferences.getBoolean(DrawerDemoPreferences.ENABLED, false),
            preferences.getLong(DrawerDemoPreferences.ARM, 0L),
        )
        val gate = Route2DrawerDemoArm(read()) // Historical preference is deliberately not a ticket.
        var snapshot = read()
        var activity = WeakReference<Activity>(null)
        var input: Route2OemTerminalInput? = null
        var liveTicket: Route2DrawerDemoArm.Ticket? = null
        var status = "演示入口已加载；请先验证正常回桌面，再关闭并开启本轮开关。"
        fun report(detail: String) {
            status = detail
            FeatureConfig.enabled = snapshot.enabled
            FeatureConfig.reportStatus("drawer_demo", detail)
        }
        fun safely(action: () -> Unit) = Route2CallbackBoundary.sideEffect(
            { HookLog.w(PREFIX, "Optional drawer experiment callback failed", it) }, action,
        )
        fun retire() {
            val previous = input
            input = null
            liveTicket = null
            gate.retire()
            safely { previous?.close() }
        }
        fun synchronize() {
            val fresh = read()
            if (fresh != snapshot) {
                val previous = input
                input = null
                liveTicket = null
                snapshot = fresh
                gate.update(fresh)
                safely { previous?.close() }
                report(if (fresh.enabled) "已收到新的单轮邀请；等待已有焦点的抽屉模式桌面。" else
                    "演示已关闭，不再请求抽屉。旧版已注入作用域仍须由框架重新加载。")
            }
        }
        fun currentWindow(a: Activity) = !a.isDestroyed && !a.isFinishing && a.hasWindowFocus() &&
            a.window.decorView.isAttachedToWindow && a.window.decorView.windowToken != null &&
            a.window.decorView.windowVisibility == View.VISIBLE
        fun observeContext(a: Activity) {
            if (activity.get() !== a) {
                if (activity.get() != null) retire()
                activity = WeakReference(a)
            }
            FeatureConfig.bindHostContext(a)
        }
        fun lookup(name: String, count: Int) = generateSequence(launcher) { it.superclass }.firstNotNullOf { cls ->
            cls.declaredMethods.firstOrNull { it.name == name && it.parameterCount == count && !it.isBridge }
        }
        fun hook(name: String, count: Int, callback: (XposedInterface.Chain) -> Any?) {
            ModernHookRegistry.installFast(PREFIX + name, lookup(name, count), XposedInterface.Hooker(callback))
        }
        hook("onResume", 0) { chain ->
            val result = chain.proceed()
            val a = chain.thisObject as? Activity
            if (a != null && Looper.myLooper() === Looper.getMainLooper()) safely {
                observeContext(a)
                synchronize()
                report(status)
            }
            result
        }
        hook("dispatchTouchEvent", 1) { chain ->
            val a = chain.thisObject as? Activity ?: return@hook chain.proceed()
            val event = chain.getArg(0) as? MotionEvent ?: return@hook chain.proceed()
            if (Looper.myLooper() !== Looper.getMainLooper()) return@hook chain.proceed()
            safely {
                observeContext(a)
                synchronize()
                if (input == null && event.actionMasked == MotionEvent.ACTION_DOWN && currentWindow(a)) {
                    val ticket = gate.take()
                    if (ticket != null) {
                        liveTicket = ticket
                        input = Route2OemTerminalInput.bindForLab(a, authorization = {
                            val fresh = runCatching { read() }.getOrNull()
                            fresh != null && gate.permits(ticket, fresh) && currentWindow(a)
                        }, onFailure = { failure ->
                            report("本轮发生适配错误，停止后续请求；不会自动重试。")
                            HookLog.w(PREFIX, "Drawer demo stopped", failure)
                        })
                        if (input == null) {
                            retire()
                            report("本轮未建立：需现有抽屉模式、稳定桌面及目标版本；请勿切换模式来绕过检查。")
                        } else report("单轮观察已建立；从最后一页继续左滑，仅尝试原生默认抽屉。")
                    }
                }
            }
            val selected = input ?: return@hook chain.proceed()
            // The port calls original exactly once before considering an OEM drawer request.
            // Never catch and replay a failed original dispatch.
            val result = selected.dispatch(event) { chain.proceed() as Boolean }
            safely {
                if (input === selected) when (selected.phase) {
                    Route2DrawerCommit.Phase.Succeeded -> {
                        ShelfDebugCapture.record(Event.R2_LIBRARY_END, value = 0)
                        report("本轮观察到原生稳定展开；未证明系统呈现或首次 Home 正常。请关闭本轮开关。")
                        retire()
                    }
                    Route2DrawerCommit.Phase.Failed -> {
                        ShelfDebugCapture.record(Event.R2_LIBRARY_REFUSED, value = selected.failure?.ordinal?.toLong() ?: -1)
                        report("本轮结束或未能证明展开；不自动重试。请关闭本轮开关。")
                        retire()
                    }
                    else -> Unit
                }
            }
            result
        }
        for (name in listOf("onPause", "onDestroy", "onConfigurationChanged")) {
            hook(name, if (name == "onConfigurationChanged") 1 else 0) { chain ->
                val a = chain.thisObject as? Activity
                if (a != null && Looper.myLooper() === Looper.getMainLooper() && activity.get() === a) safely {
                    if (liveTicket != null) {
                        retire()
                        report("窗口已暂停或更换，本轮作废；普通 Home 仍由系统处理。")
                    }
                    if (name == "onDestroy") activity.clear()
                }
                chain.proceed()
            }
        }
        hook("onWindowFocusChanged", 1) { chain ->
            val result = chain.proceed()
            val a = chain.thisObject as? Activity
            if (a != null && Looper.myLooper() === Looper.getMainLooper() && activity.get() === a && chain.getArg(0) == false) safely {
                if (liveTicket != null) {
                    retire()
                    report("桌面焦点已离开，本轮作废；不会跟随应用或系统手势接管。")
                }
            }
            result
        }
        retainedPreferences = preferences
        retainedListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> ui.post { safely { synchronize() } } }
        preferences.registerOnSharedPreferenceChangeListener(retainedListener)
        FeatureConfig.enabled = snapshot.enabled
        report(status)
    }.onFailure {
        retainedListener?.let { listener -> retainedPreferences?.unregisterOnSharedPreferenceChangeListener(listener) }
        retainedListener = null
        retainedPreferences = null
        ModernHookRegistry.unhookPrefix(PREFIX)
    }.exceptionOrNull()
}
