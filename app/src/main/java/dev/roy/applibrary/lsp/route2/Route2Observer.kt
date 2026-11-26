package dev.roy.applibrary.lsp.route2

import android.app.Activity
import android.os.Handler
import android.os.Looper
import dev.roy.applibrary.lsp.FeatureConfig
import dev.roy.applibrary.lsp.ShelfDebugCapture
import dev.roy.applibrary.lsp.ShelfDebugJournal.Event
import dev.roy.applibrary.lsp.compat.ModernHookRegistry
import io.github.libxposed.api.XposedInterface
import java.lang.ref.WeakReference

/** Separate build path. Observes OEM returns only; no input hook, state rewrite or UI mutation. */
internal object Route2Observer {
    private const val PREFIX = "Shelf.Route2Observe:"
    private const val RESUMED = 1
    private const val STATE_END = 2
    private const val STARTED = 4

    fun install(loader: ClassLoader): Throwable? = runCatching {
        val launcher = loader.loadClass("com.android.launcher.Launcher")
        val resume = launcher.getDeclaredMethod("onResume")
        val manager = loader.loadClass("com.android.launcher3.statemanager.StateManager")
        val transitionEnd = manager.declaredMethods.single { it.name == "onStateTransitionEnd" && it.parameterCount == 1 && !it.isBridge }
        val hostManager = launcher.getMethod("getStateManager")
        val modes = loader.loadClass("com.android.launcher.mode.LauncherModeManager")
        val modeInstance = modes.getMethod("getInstance")
        val standard = modes.getMethod("isStandardMode")
        val drawer = modes.getMethod("isInDrawerMode")
        val ui = Handler(Looper.getMainLooper())
        // The hook registry outlives a window. Never hold Activity, View or store strongly here.
        var window = WeakReference<Activity>(null)
        var initial = listOf<WeakReference<Any>>()
        var sessionId = 0L
        fun sample(a: Activity, capture: Long, reasons: Int) {
            if (!FeatureConfig.enabled || ShelfDebugCapture.currentRecordingId() != capture || a.isDestroyed || window.get() !== a) return
            val episode = sessionId
            fun report(event: Event, value: Long, aux: Long = 0, flags: Int = 0) {
                if (window.get() === a && sessionId == episode) {
                    ShelfDebugCapture.recordForCapture(capture, event, episode, value = value, aux = aux, flags = flags)
                }
            }
            runCatching {
                if (a.packageManager.getPackageInfo(a.packageName, 0).longVersionCode != 170030012L) {
                    report(Event.R2_PROBE_UNAVAILABLE, value = 1)
                    return
                }
                val probe = Route2ContentProbe.bind(a)
                val snap = probe?.read()
                if (probe == null || snap == null) {
                    report(Event.R2_PROBE_UNAVAILABLE, value = 2)
                    return
                }
                val surface = probe.original
                val identity = listOf(surface.container, surface.controller, surface.store)
                if (initial.isEmpty()) initial = identity.map { WeakReference(it) }
                val unchanged = snap.sameOwner && identity.indices.all { initial[it].get() === identity[it] }
                val nativeMode = modeInstance.invoke(null)
                val mode = when { drawer.invoke(nativeMode) == true -> 1; standard.invoke(nativeMode) == true -> 2; else -> 0 }
                val flags = mode or (if (unchanged) 4 else 0) or (if (snap.workTabs) 8 else 0) or
                    (if (snap.categoryAllowed) 16 else 0) or (if (snap.categoryBound) 32 else 0) or
                    (if (snap.categoryLaidOut) 64 else 0) or (if (snap.searching) 128 else 0) or (if (snap.colorMode) 256 else 0)
                // Preserve the original reason taxonomy for existing capture readers.
                val reason = when { reasons == STARTED -> 3L; (reasons and STATE_END) != 0 -> 2L; else -> 1L }
                report(Event.R2_NATIVE_CONTENT, value = reason, aux = snap.currentPage.toLong(), flags = flags)
            }.onFailure { report(Event.R2_PROBE_UNAVAILABLE, value = 3) }
        }
        val queue = Route2ObservationQueue(ui::post, ShelfDebugCapture::currentRecordingId) { capture, reasons ->
            window.get()?.let { sample(it, capture, reasons) }
        }
        ModernHookRegistry.installFast(PREFIX + "Resume", resume, XposedInterface.Hooker { chain ->
            val result = chain.proceed()
            val a = chain.thisObject as? Activity
            if (a != null && Looper.myLooper() === Looper.getMainLooper()) {
                FeatureConfig.bindHostContext(a)
                if (window.get() !== a) {
                    queue.clear()
                    window = WeakReference(a)
                    initial = emptyList()
                    sessionId = ShelfDebugCapture.nextIdentity()
                }
                queue.request(RESUMED)
            }
            result
        })
        ModernHookRegistry.installFast(PREFIX + "End", transitionEnd, XposedInterface.Hooker { chain ->
            val result = chain.proceed()
            if (ShelfDebugCapture.isRecording() && Looper.myLooper() === Looper.getMainLooper()) {
                val a = window.get()
                if (a != null && runCatching { hostManager.invoke(a) === chain.thisObject }.getOrDefault(false)) queue.request(STATE_END)
            }
            result
        })
        ShelfDebugCapture.onStarted = {
            val capture = ShelfDebugCapture.currentRecordingId()
            ui.post { if (ShelfDebugCapture.currentRecordingId() == capture) queue.request(STARTED) }
        }
    }.onFailure { ModernHookRegistry.unhookPrefix(PREFIX) }.exceptionOrNull()
}
