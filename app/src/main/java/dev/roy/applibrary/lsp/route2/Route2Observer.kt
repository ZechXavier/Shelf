package dev.roy.applibrary.lsp.route2

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import dev.roy.applibrary.lsp.FeatureConfig
import dev.roy.applibrary.lsp.HookLog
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
    private const val PAGE_CHANGED = 8

    fun install(loader: ClassLoader): Throwable? = runCatching {
        val launcher = loader.loadClass("com.android.launcher.Launcher")
        val resume = launcher.getDeclaredMethod("onResume")
        val manager = loader.loadClass("com.android.launcher3.statemanager.StateManager")
        val transitionEnd = manager.declaredMethods.single { it.name == "onStateTransitionEnd" && it.parameterCount == 1 && !it.isBridge }
        val hostManager = launcher.getMethod("getStateManager")
        val hostApps = launcher.getMethod("getAppsView")
        val pageChanged = runCatching {
            loader.loadClass("com.android.launcher3.allapps.OplusLauncherAllAppsContainerView")
                .getDeclaredMethod("onActivePageChanged", Int::class.javaPrimitiveType)
        }.getOrNull()
        val modes = loader.loadClass("com.android.launcher.mode.LauncherModeManager")
        val modeInstance = modes.getMethod("getInstance")
        val standard = modes.getMethod("isStandardMode")
        val drawer = modes.getMethod("isInDrawerMode")
        // Optional extra evidence must never disable the existing basic observer on a mismatch.
        val drawerRead = runCatching { DrawerRead(loader, manager, hostManager, modes, drawer, modeInstance) }.getOrNull()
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
                val reason = when {
                    reasons == STARTED -> 3L
                    (reasons and PAGE_CHANGED) != 0 -> 4L
                    (reasons and STATE_END) != 0 -> 2L
                    else -> 1L
                }
                report(Event.R2_NATIVE_CONTENT, value = reason, aux = snap.currentPage.toLong(), flags = flags)
                val evidence = probe.categoryEvidence(if (unchanged) snap else snap.copy(sameOwner = false)) {
                    mode == 1 && drawerRead?.stableExpanded(a, surface) == true
                }
                report(Event.R2_NATIVE_CATEGORY_EVIDENCE, value = evidence.binding.code,
                    aux = evidence.data.code, flags = evidence.page.code)
            }.onFailure { report(Event.R2_PROBE_UNAVAILABLE, value = 3) }
        }
        fun safeObservation(action: () -> Unit) = Route2CallbackBoundary.sideEffect(
            { HookLog.w(PREFIX, "Optional observation failed", it) }, action,
        )
        val queue = Route2ObservationQueue(ui::post, ShelfDebugCapture::currentRecordingId) { capture, reasons ->
            safeObservation { window.get()?.let { sample(it, capture, reasons) } }
        }
        ModernHookRegistry.installFast(PREFIX + "Resume", resume, XposedInterface.Hooker { chain ->
            val result = chain.proceed()
            val a = chain.thisObject as? Activity
            if (a != null && Looper.myLooper() === Looper.getMainLooper()) safeObservation {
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
            if (ShelfDebugCapture.isRecording() && Looper.myLooper() === Looper.getMainLooper()) safeObservation {
                val a = window.get()
                if (a != null && hostManager.invoke(a) === chain.thisObject) queue.request(STATE_END)
            }
            result
        })
        pageChanged?.let { method -> ModernHookRegistry.installFast(PREFIX + "CategoryPage", method, XposedInterface.Hooker { chain ->
            val result = chain.proceed()
            if (ShelfDebugCapture.isRecording() && Looper.myLooper() === Looper.getMainLooper()) safeObservation {
                val a = window.get()
                if (a != null && hostApps.invoke(a) === chain.thisObject) queue.request(PAGE_CHANGED)
            }
            result
        }) }
        ShelfDebugCapture.onStarted = {
            safeObservation {
                val capture = ShelfDebugCapture.currentRecordingId()
                ui.post { safeObservation { if (ShelfDebugCapture.currentRecordingId() == capture) queue.request(STARTED) } }
            }
        }
    }.onFailure { ModernHookRegistry.unhookPrefix(PREFIX) }.exceptionOrNull()

    private class DrawerRead(loader: ClassLoader, manager: Class<*>, private val hostManager: java.lang.reflect.Method,
                             modes: Class<*>, private val drawer: java.lang.reflect.Method,
                             private val modeInstance: java.lang.reflect.Method) {
        private val baseState = loader.loadClass("com.android.launcher3.statemanager.BaseState")
        private val allApps = requireNotNull(loader.loadClass("com.android.launcher3.LauncherState").getField("ALL_APPS").get(null))
        private val stable = manager.getMethod("isInStableState", baseState)
        private val transitioning = manager.getMethod("isInTransition")
        private val userControlled = manager.getMethod("isUserControlledAnimationActive")
        private val changingMode = modes.getMethod("isChangingMode")
        private val expanded = loader.loadClass("com.android.launcher3.allapps.OplusAllAppsTransitionController").getMethod("isAllAppsExpanded")
        private val activityContext = loader.loadClass("com.android.launcher3.views.ActivityContext")
        private val floating = loader.loadClass("com.android.launcher3.AbstractFloatingView")
        private val topOpen = floating.getMethod("getTopOpenView", activityContext)
        private val attachedCategory = floating.getMethod("getAnyCategory", activityContext)

        fun stableExpanded(a: Activity, surface: NativeSurface): Boolean {
            val decor = a.window.decorView
            val view = surface.container as? View ?: return false
            val windowToken = decor.windowToken ?: return false
            if (!a.hasWindowFocus() || a.isFinishing || a.isDestroyed || decor.windowVisibility != View.VISIBLE ||
                !view.isAttachedToWindow || view.windowToken !== windowToken ||
                decor.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) != false) return false
            val m = hostManager.invoke(a) ?: return false
            val mode = modeInstance.invoke(null)
            return drawer.invoke(mode) == true && changingMode.invoke(mode) == false &&
                stable.invoke(m, allApps) == true && transitioning.invoke(m) == false && userControlled.invoke(m) == false &&
                expanded.invoke(surface.controller) == true && topOpen.invoke(null, a) == null && attachedCategory.invoke(null, a) == null
        }
    }
}
