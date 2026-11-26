package dev.roy.applibrary.lsp.route2

import android.app.Activity
import android.appwidget.AppWidgetHostView
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import dev.roy.applibrary.lsp.FeatureConfig
import dev.roy.applibrary.lsp.HookLog
import dev.roy.applibrary.lsp.LauncherCategoryPageRules.Direction
import dev.roy.applibrary.lsp.ShelfDebugCapture
import dev.roy.applibrary.lsp.ShelfDebugJournal.Event
import dev.roy.applibrary.lsp.screenVisibleRect
import dev.roy.applibrary.lsp.compat.ModernHookRegistry
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method
import java.util.IdentityHashMap

/** 17.3.12 experimental entry. No second drawer, state rewriting, HOME, or app-return hooks. */
internal object Route2LibraryHook {
    private const val PREFIX = "Shelf.R2Library:"

    private fun safe(action: () -> Unit) = Route2CallbackBoundary.sideEffect(
        { HookLog.w(PREFIX, "Shelf callback failed; preserving native route", it) }, action,
    )

    private fun systemStart(a: Activity, x: Float, y: Float): Boolean {
        val decor = a.window.decorView
        val b = decor.screenVisibleRect() ?: return true
        if (x < b.left || x >= b.right || y < b.top || y >= b.bottom) return true
        val insets = decor.rootWindowInsets ?: return true
        val system = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val gestures = insets.getInsets(WindowInsets.Type.systemGestures() or WindowInsets.Type.mandatorySystemGestures())
        val density = decor.resources.displayMetrics.density.takeIf { it.isFinite() && it > 0f } ?: 1f
        // ColorOS can report a zero bottom inset while still reserving the white-bar region.
        // Keep a conservative physical reserve while retaining side/back gesture protection.
        val left = maxOf(system.left, gestures.left)
        val top = maxOf(system.top, gestures.top)
        val right = maxOf(system.right, gestures.right)
        val bottom = maxOf(system.bottom, gestures.bottom, (48f * density).toInt())
        return x < b.left + left || x >= b.right - right ||
            y < b.top + top || y >= b.bottom - bottom
    }

    fun install(loader: ClassLoader): Throwable? = runCatching {
        val windows = IdentityHashMap<Activity, Window>() // UI thread only, removed at onDestroy.
        val drains = java.util.WeakHashMap<Activity, Route2CallbackBoundary.Stream>()
        val quarantined = java.util.WeakHashMap<Activity, Boolean>()
        val launcher = loader.loadClass("com.android.launcher.Launcher")
        val api = Api(loader, launcher)
        fun hook(m: Method, fn: (XposedInterface.Chain) -> Any?) = ModernHookRegistry.installFast(PREFIX + m.toGenericString(), m, XposedInterface.Hooker(fn))
        fun detach(a: Activity) {
            val s = windows.remove(a) ?: return
            if (s.router.consuming) s.claimedStream?.let { drains[a] = it }
            safe { s.dispose() }
        }
        val retryAt = java.util.WeakHashMap<Activity, Long>()
        fun get(a: Activity): Window? {
            windows[a]?.let { return it }
            val now = android.os.SystemClock.uptimeMillis()
            if (!FeatureConfig.enabled || a.isDestroyed || quarantined[a] == true || now < (retryAt[a] ?: 0)) return null
            if (!api.eligibleVersion(a)) {
                retryAt[a] = Long.MAX_VALUE
                ShelfDebugCapture.record(Event.R2_PROBE_UNAVAILABLE,value=1)
                return null
            }
            val s = Window.bind(a,api)
            if (s == null) {
                retryAt[a] = now + 1500
                ShelfDebugCapture.record(Event.R2_PROBE_UNAVAILABLE,value=2)
            } else { retryAt.remove(a); windows[a] = s }
            return s
        }
        hook(launcher.getDeclaredMethod("dispatchTouchEvent", MotionEvent::class.java)) { c ->
            val a = c.thisObject as? Activity ?: return@hook c.proceed()
            val e = c.getArg(0) as? MotionEvent ?: return@hook c.proceed()
            if (Looper.myLooper() !== Looper.getMainLooper()) return@hook c.proceed()
            val down = e.actionMasked == MotionEvent.ACTION_DOWN
            val terminal = e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL
            val stream = Route2CallbackBoundary.Stream(e.downTime, e.deviceId, e.source)
            if (!FeatureConfig.enabled) detach(a)
            if (Route2CallbackBoundary.supersedes(drains[a], stream, down)) drains.remove(a)
            if (Route2CallbackBoundary.drains(drains[a], stream, down)) {
                if (terminal) drains.remove(a)
                return@hook true
            }
            if (!FeatureConfig.enabled || drains[a] != null || quarantined[a] == true) return@hook c.proceed()

            var session = windows[a]
            if (session == null && down && a.hasWindowFocus() && !a.isFinishing) safe {
                // Don't even resolve content/driver on a reserved system-navigation stream.
                if (!systemStart(a, e.rawX, e.rawY)) session = get(a)
            }
            val s = session ?: return@hook c.proceed()
            if (down && s.router.consuming && !Route2CallbackBoundary.supersedes(s.claimedStream, stream, true)) {
                return@hook c.proceed()
            }
            if (!down && s.observedStream != stream) return@hook c.proceed()
            val claimed = !down && s.router.consuming && s.claimedStream == stream
            try {
                Route2CallbackBoundary.dispatch(
                    wasClaimed = claimed,
                    native = { cancel ->
                        if (!cancel) c.proceed() as Boolean else {
                            s.claimedStream = stream
                            val cancelEvent = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                            try { c.proceed(arrayOf(cancelEvent)) as Boolean } finally { cancelEvent.recycle() }
                        }
                    },
                    route = { cancel ->
                        val used = s.touch(e, cancel)
                        if (down && windows[a] === s) {
                            s.observedStream = stream
                            if (!s.router.consuming) s.claimedStream = null
                        }
                        used
                    },
                    onAdapterFailure = { failure, consumed ->
                        quarantined[a] = true
                        if (consumed && !terminal) drains[a] = stream
                        detach(a)
                        safe { HookLog.w(PREFIX, "Window retired after input failure", failure) }
                    },
                )
            } finally {
                if (terminal && drains[a] == stream) drains.remove(a)
                if (terminal && s.observedStream == stream && !s.router.consuming) {
                    s.observedStream = null
                    s.claimedStream = null
                }
            }
        }
        for (name in listOf("onPause","onDestroy","onConfigurationChanged")) {
            val m = generateSequence(launcher) { it.superclass }.firstNotNullOf { k -> k.declaredMethods.firstOrNull { it.name == name && it.parameterCount == (if (name == "onConfigurationChanged") 1 else 0) } }
            hook(m) { c ->
                val a = c.thisObject as? Activity
                if (a != null && Looper.myLooper() === Looper.getMainLooper() && launcher.isInstance(a)) safe {
                    if (name == "onPause") {
                        try { windows[a]?.pause() } catch (failure: Exception) {
                            quarantined[a] = true
                            detach(a)
                            throw failure
                        }
                    } else detach(a)
                    if (name == "onDestroy") {
                        drains.remove(a)
                        retryAt.remove(a)
                        quarantined.remove(a)
                    }
                }
                c.proceed()
            }
        }
        val end = api.managerType.declaredMethods.single { it.name == "onStateTransitionEnd" && it.parameterCount == 1 && !it.isBridge }
        hook(end) { c ->
            val s = if (Looper.myLooper() === Looper.getMainLooper()) {
                windows.values.firstOrNull { it.manager === c.thisObject }
            } else null
            val observed = s?.visibleEntry
            val r = c.proceed()
            if (s != null && observed != null) safe { s.afterNativeEnd(observed, c.getArg(0)) }
            r
        }
        FeatureConfig.onDisabled = { Handler(Looper.getMainLooper()).post { if (!FeatureConfig.enabled) windows.keys.toList().forEach(::detach) } }
        ShelfDebugCapture.onStarted = { Handler(Looper.getMainLooper()).post { windows.values.forEach { it.report() } } }
    }.onFailure { ModernHookRegistry.unhookPrefix(PREFIX) }.exceptionOrNull()

    private class Api(loader: ClassLoader, launcher: Class<*>) {
        val managerType = loader.loadClass("com.android.launcher3.statemanager.StateManager")
        val state = managerType.getMethod("getState")
        val manager = launcher.getMethod("getStateManager")
        val inTransition = managerType.getMethod("isInTransition")
        val workspace = launcher.getMethod("getWorkspace")
        private val ws = workspace.returnType
        val current = ws.getMethod("getCurrentPage"); val next = ws.getMethod("getNextPage")
        val count = ws.getMethod("getPageCount"); val panels = ws.getMethod("getPanelCount")
        val screenId = ws.getMethod("getScreenIdForPageIndex", Int::class.javaPrimitiveType)
        val loading = launcher.getMethod("isWorkspaceLoading")
        val switching = ws.getMethod("isSwitchingState")
        val selecting = launcher.getMethod("isAllAppsViewInSelectState")
        val drag = launcher.getMethod("getDragController"); val dragging = drag.returnType.getMethod("isDragging")
        private val activityContext = loader.loadClass("com.android.launcher3.views.ActivityContext")
        private val floatingView = loader.loadClass("com.android.launcher3.AbstractFloatingView")
        val floating = floatingView.getMethod("getTopOpenView", activityContext)
        // getTopOpenView only sees isOpen=true; an attached category folder may still be closing.
        val attachedCategory = floatingView.getMethod("getAnyCategory", activityContext)
        private val appsContainer = loader.loadClass("com.android.launcher3.allapps.OplusLauncherAllAppsContainerView")
        val searchAnimating = appsContainer.getMethod("searchBackgroundAnimationsRunning")
        val colorAnimating = appsContainer.getMethod("isEnterColorModeAnimationRunning")
        private val states = loader.loadClass("com.android.launcher3.LauncherState")
        val normal = states.getField("NORMAL").get(null); val apps = states.getField("ALL_APPS").get(null)
        private val mode = loader.loadClass("com.android.launcher.mode.LauncherModeManager")
        private val inst = mode.getMethod("getInstance"); private val standard = mode.getMethod("isStandardMode"); private val drawer = mode.getMethod("isInDrawerMode")
        fun supportedMode(): Boolean { val m = inst.invoke(null); return standard.invoke(m) == true || drawer.invoke(m) == true }
        fun eligibleVersion(a: Activity) = a.packageName == "com.android.launcher" && a.packageManager.getPackageInfo(a.packageName,0).longVersionCode == 170030012L
    }

    private class Window(private val a: Activity, private val api: Api, private val slot: Route2CategorySlot, private val native: Route2NativeDriver) {
        val manager = requireNotNull(api.manager.invoke(a))
        private val ws = api.workspace.invoke(a) as ViewGroup
        private val cfg = ViewConfiguration.get(a)
        private val id = ShelfDebugCapture.nextIdentity()
        private var handle: Route2NativeDriver.Handle? = null
        private val session = Route2WindowSession()
        private var tracker: VelocityTracker? = null
        private var x = 0f; private var y = 0f
        var observedStream: Route2CallbackBoundary.Stream? = null
        var claimedStream: Route2CallbackBoundary.Stream? = null
        val router = Route2EdgeInput(::begin)
        private fun log(e: Event, value: Long = 0, aux: Long = 0, attempt: Route2WindowSession.Attempt? = session.active ?: session.entry) =
            ShelfDebugCapture.record(e, id, attempt?.diagnosticId ?: 0, value, aux)
        private fun norm() = api.state.invoke(manager) === api.normal
        private fun appState() = api.state.invoke(manager) === api.apps
        fun report() {
            if (ShelfDebugCapture.isRecording()) safe {
                log(Event.R2_LIBRARY_READY, slot.readiness().ordinal.toLong(), if (session.entry != null) 1 else 0)
            }
        }
        private fun nativeInteraction(): Boolean {
            if (api.loading.invoke(a) != false || api.selecting.invoke(a) != false ||
                api.dragging.invoke(api.drag.invoke(a)) != false || api.floating.invoke(null, a) != null ||
                api.attachedCategory.invoke(null, a) != null) return true
            val insets = a.window.decorView.rootWindowInsets ?: return true
            val container = slot.probe.original.container
            return insets.isVisible(WindowInsets.Type.ime()) || api.searchAnimating.invoke(container) != false ||
                api.colorAnimating.invoke(container) != false
        }
        private fun blocked() = !session.eligible || !a.hasWindowFocus() || a.isDestroyed ||
            !api.supportedMode() || api.inTransition.invoke(manager) != false || nativeInteraction()
        private fun hit(root: View, nested: Boolean = false): Boolean {
            if (!root.isShown || root.alpha <= 0f || root.screenVisibleRect()?.contains(x.toInt(),y.toInt()) != true) return false
            if (root is AppWidgetHostView || nested && (root.canScrollHorizontally(-1) || root.canScrollHorizontally(1))) return false
            if (root is ViewGroup) for (i in root.childCount-1 downTo 0) {
                val child = root.getChildAt(i)
                if (child.isShown && child.alpha>0f && child.screenVisibleRect()?.contains(x.toInt(),y.toInt())==true) return hit(child,true)
            }
            return true
        }
        private fun candidate(): Direction? {
            if (blocked()) return null
            val hasLibrary = session.entry != null
            if (hasLibrary && !appState()) return null // Input classification never writes native page state.
            if (!hasLibrary && norm()) {
                if (api.switching.invoke(ws) == true) return null
                val cur = api.current.invoke(ws) as Int; val next = api.next.invoke(ws) as Int
                if (!Route2EdgeInput.isSettledEntryPage(cur, next, api.count.invoke(ws) as Int, api.panels.invoke(ws) as Int, ws.layoutDirection == View.LAYOUT_DIRECTION_RTL) || (api.screenId.invoke(ws,cur) as Int) < 0 || !hit(ws)) return null
                return Direction.Enter
            }
            if (hasLibrary && appState() && slot.grid()?.let(::hit) == true) return Direction.Exit
            return null
        }
        private fun runCleanup(task: Route2WindowSession.Cleanup?) {
            if (task == null) return
            var completed = false
            try {
                slot.releasePage(task.restoreIfOwned)
                completed = true
            } finally {
                session.released(task, completed)
            }
        }

        private fun begin(c: Route2EdgeInput.Candidate): Route2EdgeInput.Gesture? {
            if (candidate() != c.direction) return null
            val attempt = session.begin(c.direction, ShelfDebugCapture.nextIdentity()) ?: return null
            val enter = c.direction == Direction.Enter
            fun finish(result: Route2WindowSession.Result) {
                if (session.active !== attempt) return
                val needsProof = (enter && result == Route2WindowSession.Result.Committed) ||
                    (!enter && (result == Route2WindowSession.Result.Refused || result == Route2WindowSession.Result.Cancelled))
                val ownsCategory = needsProof && runCatching { appState() && slot.ownsCategory() }.getOrDefault(false)
                val completion = session.finish(attempt, result, ownsCategory) ?: return
                handle = null
                runCleanup(completion.cleanup)
                if (result == Route2WindowSession.Result.Committed && enter && ShelfDebugCapture.isRecording()) {
                    a.window.decorView.postOnAnimation {
                        safe {
                            if (session.entry === attempt) log(Event.R2_LIBRARY_GRID, if (slot.shown()) 1 else 0, attempt = attempt)
                        }
                    }
                }
            }
            if (enter && !slot.capturePage()) {
                finish(Route2WindowSession.Result.Refused)
                report()
                return null
            }
            if (session.active !== attempt || !FeatureConfig.enabled || !a.hasWindowFocus()) {
                finish(Route2WindowSession.Result.Refused)
                return null
            }
            val h = try {
                native.begin(c.direction, beforeCommit = {
                    // Reentrancy is allowed at native callbacks, but not a stale commit.
                    check(session.active === attempt && FeatureConfig.enabled && a.hasWindowFocus())
                    check(if (enter) slot.selectCategory() else slot.ownsCategory()) { "Native category lease was lost" }
                }, onEnd = { result -> safe {
                    if (session.active === attempt) {
                        log(Event.R2_LIBRARY_END, result.ordinal.toLong(), if (enter) 1 else 2, attempt)
                        finish(when (result) {
                            Route2NativeDriver.Outcome.Committed -> Route2WindowSession.Result.Committed
                            Route2NativeDriver.Outcome.Cancelled -> Route2WindowSession.Result.Cancelled
                            Route2NativeDriver.Outcome.Uncertain -> Route2WindowSession.Result.Uncertain
                        })
                    }
                } })
            } catch (failure: Exception) {
                finish(Route2WindowSession.Result.Uncertain)
                throw failure
            }
            if (h == null) {
                finish(Route2WindowSession.Result.Refused)
                log(Event.R2_LIBRARY_REFUSED, attempt = attempt)
                return null
            }
            if (!FeatureConfig.enabled || session.active !== attempt) {
                h.abort()
                if (session.active === attempt) finish(Route2WindowSession.Result.Uncertain)
                return null
            }
            handle = h
            if (enter && !slot.previewCategory()) {
                h.abort()
                log(Event.R2_LIBRARY_REFUSED, 1, attempt = attempt)
                return null
            }
            log(Event.R2_LIBRARY_BEGIN, if (enter) 1 else 2, attempt = attempt)
            return object : Route2EdgeInput.Gesture {
                override fun preview(progress: Float) = session.active === attempt && h.preview(progress)
                override fun finish(complete: Boolean, logicalVelocityXPxPerSecond: Float) {
                    val stillEligible = complete && session.active === attempt && FeatureConfig.enabled &&
                        a.hasWindowFocus() && !nativeInteraction()
                    h.settle(stillEligible)
                }
                override fun abort() { h.abort() }
            }
        }
        fun touch(e: MotionEvent, cancelOriginal: () -> Unit): Boolean {
            when(e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x=e.rawX; y=e.rawY
                    tracker?.recycle(); tracker=null
                    val reserved = systemStart(a,x,y)
                    val d = if (reserved) null else candidate()
                    if (d != null) { tracker=VelocityTracker.obtain().also { it.addMovement(e) } }
                    return router.onDown(e.getPointerId(0),x,y,d?.let { Route2EdgeInput.Candidate(it,ws.layoutDirection==View.LAYOUT_DIRECTION_RTL,ws.width.toFloat(),cfg.scaledTouchSlop.toFloat(),cfg.scaledMinimumFlingVelocity.toFloat().coerceAtLeast(400f * ws.resources.displayMetrics.density)) },reserved)
                }
                MotionEvent.ACTION_MOVE -> { tracker?.addMovement(e); return if (e.pointerCount==1) router.onMove(e.getPointerId(0),e.rawX,e.rawY,cancelOriginal) else router.onPointerChange() }
                MotionEvent.ACTION_UP -> {
                    val t=tracker; tracker=null
                    try { t?.addMovement(e); t?.computeCurrentVelocity(1000,cfg.scaledMaximumFlingVelocity.toFloat()); return router.onUp(e.getPointerId(0),e.rawX,e.rawY,t?.getXVelocity(e.getPointerId(0)) ?: 0f) } finally { t?.recycle() }
                }
                MotionEvent.ACTION_CANCEL -> { tracker?.recycle(); tracker=null; return router.onCancel() }
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> return router.onPointerChange()
                else -> return router.consuming
            }
        }
        val visibleEntry: Route2WindowSession.Attempt? get() = session.entry

        fun afterNativeEnd(observed: Route2WindowSession.Attempt, destination: Any?) {
            if (destination !== api.apps) runCleanup(session.externalExit(observed))
        }
        fun pause() {
            try {
                router.invalidate()
                val held = handle
                if (held != null) held.abort() else session.active?.let { attempt ->
                    // Pause can arrive while OEM creation is still on-stack. Revoke the local
                    // attempt; any returned handle must prove the exact old owner before abort.
                    runCleanup(session.finish(attempt, Route2WindowSession.Result.Uncertain, false)?.cleanup)
                }
            } finally {
                tracker?.recycle()
                tracker = null
            }
        }
        fun dispose() {
            if (!session.dispose()) return // Invalidate before any OEM callback can reenter.
            try { pause() } finally {
                val remaining = handle
                handle = null
                safe { remaining?.abandon() }
                slot.releasePage(restore = false)
            }
        }
        companion object {
            fun bind(a: Activity, api: Api): Window? = runCatching {
                Window(a,api,Route2CategorySlot.bind(a) ?: return null, Route2NativeDriver.bind(a) ?: return null)
            }.onFailure { HookLog.w(PREFIX,"Route-two window capability unavailable",it) }.getOrNull()
        }
    }
}
