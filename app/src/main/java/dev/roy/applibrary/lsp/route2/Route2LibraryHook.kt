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
import dev.roy.applibrary.lsp.LauncherCategoryPageRules as Rules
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
    fun install(loader: ClassLoader): Throwable? = runCatching {
        val windows = IdentityHashMap<Activity, Window>() // UI thread only, removed at onDestroy.
        val drains = java.util.WeakHashMap<Activity, Boolean>()
        val launcher = loader.loadClass("com.android.launcher.Launcher")
        val api = Api(loader, launcher)
        fun hook(m: Method, fn: (XposedInterface.Chain) -> Any?) = ModernHookRegistry.installFast(PREFIX + m.toGenericString(), m, XposedInterface.Hooker(fn))
        fun detach(a: Activity) {
            val s = windows.remove(a) ?: return
            if (s.router.consuming) drains[a] = true
            s.dispose()
        }
        val retryAt = java.util.WeakHashMap<Activity, Long>()
        fun get(a: Activity): Window? {
            windows[a]?.let { return it }
            val now = android.os.SystemClock.uptimeMillis()
            if (!FeatureConfig.enabled || a.isDestroyed || now < (retryAt[a] ?: 0)) return null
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
        Route2StandardModel.install(loader,PREFIX)
        hook(launcher.getDeclaredMethod("onResume")) { c ->
            val r = c.proceed()
            val a = c.thisObject as? Activity
            if (a != null) {
                FeatureConfig.bindHostContext(a)
                if (FeatureConfig.enabled) a.window.decorView.post { runCatching { get(a)?.warm() } }
            }
            r
        }
        hook(launcher.getDeclaredMethod("dispatchTouchEvent", MotionEvent::class.java)) { c ->
            val a = c.thisObject as? Activity ?: return@hook c.proceed()
            val e = c.getArg(0) as? MotionEvent ?: return@hook c.proceed()
            if (drains[a] == true) {
                if (e.actionMasked == MotionEvent.ACTION_DOWN) drains.remove(a) else {
                    if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) drains.remove(a)
                    return@hook true
                }
            }
            if (!FeatureConfig.enabled) {
                detach(a)
                if (drains[a] == true && e.actionMasked != MotionEvent.ACTION_DOWN) {
                    if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) drains.remove(a)
                    return@hook true
                }
                drains.remove(a); return@hook c.proceed()
            }
            val s = windows[a] ?: if (e.actionMasked == MotionEvent.ACTION_DOWN) runCatching { get(a) }.getOrNull() else null
            if (s == null) return@hook c.proceed()
            val used = try { s.touch(e) {
                val cancel = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }
                try { c.proceed(arrayOf(cancel)) } finally { cancel.recycle() }
            } } catch (x: Exception) {
                val used = s.router.consuming
                detach(a); HookLog.w(PREFIX,"Window detached after input failure",x); used
            }
            if (used) true else c.proceed()
        }
        for (name in listOf("onPause","onDestroy","onConfigurationChanged")) {
            val m = generateSequence(launcher) { it.superclass }.firstNotNullOf { k -> k.declaredMethods.firstOrNull { it.name == name && it.parameterCount == (if (name == "onConfigurationChanged") 1 else 0) } }
            hook(m) { c ->
                val a = c.thisObject as? Activity
                if (a != null && launcher.isInstance(a)) {
                    if (name == "onPause") windows[a]?.pause() else detach(a)
                    if (name == "onDestroy") drains.remove(a)
                }
                c.proceed()
            }
        }
        val end = api.managerType.declaredMethods.single { it.name == "onStateTransitionEnd" && it.parameterCount == 1 && !it.isBridge }
        hook(end) { c ->
            val r = c.proceed()
            windows.values.firstOrNull { it.manager === c.thisObject }?.afterNativeEnd()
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
        val floating = loader.loadClass("com.android.launcher3.AbstractFloatingView").getMethod("getTopOpenView",loader.loadClass("com.android.launcher3.views.ActivityContext"))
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
        private var visible = false
        private var busy = false
        private var retired = false
        private var dead = false
        private var transaction = 0L
        private var tracker: VelocityTracker? = null
        private var x = 0f; private var y = 0f
        val router = Route2EdgeInput(::begin)
        private fun log(e: Event, value: Long = 0, aux: Long = 0) = ShelfDebugCapture.record(e,id,transaction,value,aux)
        private fun norm() = api.state.invoke(manager) === api.normal
        private fun appState() = api.state.invoke(manager) === api.apps
        fun report() { runCatching { log(Event.R2_LIBRARY_READY,slot.readiness().ordinal.toLong(), if (visible) 1 else 0) } }
        fun warm() { if (!dead && !retired && FeatureConfig.enabled && !busy && norm() && api.inTransition.invoke(manager) == false && api.supportedMode()) slot.warmHidden() }
        private fun blocked() = dead || retired || !a.hasWindowFocus() || a.isDestroyed || !api.supportedMode() || api.inTransition.invoke(manager) != false || api.loading.invoke(a) == true || api.selecting.invoke(a) == true || api.dragging.invoke(api.drag.invoke(a)) == true || api.floating.invoke(null,a) != null
        private fun systemStart(x: Float, y: Float): Boolean {
            val decor = a.window.decorView
            val b = decor.screenVisibleRect() ?: return true
            if (x < b.left || x >= b.right || y < b.top || y >= b.bottom) return true
            val insets = decor.rootWindowInsets ?: return true
            val system = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val gestures = insets.getInsets(WindowInsets.Type.systemGestures())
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
            if (busy || blocked()) return null
            if (visible && !appState()) forget(true)
            if (!visible && norm()) {
                if (api.switching.invoke(ws) == true) return null
                val cur = api.current.invoke(ws) as Int; val next = api.next.invoke(ws) as Int
                if (!Route2EdgeInput.isSettledEntryPage(cur, next, api.count.invoke(ws) as Int, api.panels.invoke(ws) as Int, ws.layoutDirection == View.LAYOUT_DIRECTION_RTL) || (api.screenId.invoke(ws,cur) as Int) < 0 || !hit(ws)) return null
                return Direction.Enter
            }
            if (visible && appState() && slot.probe.read()?.let { it.sameOwner && !it.workTabs && it.currentPage==1 && !it.searching && !it.colorMode } == true && slot.grid()?.let(::hit) == true) return Direction.Exit
            return null
        }
        private fun begin(c: Route2EdgeInput.Candidate): Route2EdgeInput.Gesture? {
            if (candidate() != c.direction) return null
            val enter = c.direction == Direction.Enter
            if (enter && !slot.capturePage()) { report(); warm(); return null }
            transaction = ShelfDebugCapture.nextIdentity()
            busy = true
            val token = transaction
            fun done(o: Route2NativeDriver.Outcome) {
                if (token != transaction || dead) return
                busy = false; handle = null
                log(Event.R2_LIBRARY_END,o.ordinal.toLong(),if (enter) 1 else 2)
                when (o) {
                    Route2NativeDriver.Outcome.Committed -> if (enter) {
                        visible = appState()
                        if (visible && slot.probe.read()?.currentPage != 1) runCatching { slot.selectCategory() }
                        a.window.decorView.postOnAnimation { if (!dead && visible && token == transaction) runCatching { log(Event.R2_LIBRARY_GRID,if (slot.shown()) 1 else 0) } }
                    } else forget(true)
                    Route2NativeDriver.Outcome.Cancelled -> if (enter) forget(true)
                    Route2NativeDriver.Outcome.Uncertain -> { retired = true; forget(false) }
                }
            }
            val h = try { native.begin(c.direction, onCommitStarted = { if (enter && token == transaction && !dead) check(slot.selectCategory()) { "Native category did not activate" } }, onEnd = ::done) } catch (e: Exception) { busy=false; if (enter) forget(true); throw e }
            if (h == null) { busy = false; if (enter) forget(true); log(Event.R2_LIBRARY_REFUSED); return null }
            handle = h
            if (enter && !runCatching { slot.previewCategory() }.getOrDefault(false)) {
                h.abort()
                log(Event.R2_LIBRARY_REFUSED,1)
                return null
            }
            log(Event.R2_LIBRARY_BEGIN,if (enter) 1 else 2)
            return object : Route2EdgeInput.Gesture {
                override fun preview(progress: Float) = h.preview(progress)
                override fun finish(complete: Boolean, logicalVelocityXPxPerSecond: Float) { h.settle(complete) }
                override fun abort() { h.abort() }
            }
        }
        fun touch(e: MotionEvent, cancelOriginal: () -> Unit): Boolean {
            when(e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x=e.rawX; y=e.rawY
                    tracker?.recycle(); tracker=null
                    val reserved = systemStart(x,y)
                    val d = if (reserved) null else candidate()
                    if (d != null) { tracker=VelocityTracker.obtain().also { it.addMovement(e) }; if (d==Direction.Enter) warm() }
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
        fun afterNativeEnd() { if (!dead && visible && !busy) a.window.decorView.post { if (!dead && !busy && visible && !appState()) forget(norm()) } }
        private fun forget(restore: Boolean) { visible = false; runCatching { slot.releasePage(restore) } }
        fun pause() { router.invalidate(); handle?.abort(); slot.finishWarm(); tracker?.recycle(); tracker=null }
        fun dispose() { pause(); handle?.abandon(); handle=null; dead=true; busy=false; forget(runCatching { norm() }.getOrDefault(false)) }
        companion object {
            fun bind(a: Activity, api: Api): Window? = runCatching {
                Window(a,api,Route2CategorySlot.bind(a) ?: return null, Route2NativeDriver.bind(a) ?: return null)
            }.onFailure { HookLog.w(PREFIX,"Route-two window capability unavailable",it) }.getOrNull()
        }
    }
}
