package dev.roy.applibrary.lsp

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.app.Activity
import android.appwidget.AppWidgetHostView
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dev.roy.applibrary.lsp.LauncherCategoryPageRules.Direction
import dev.roy.applibrary.lsp.LspConfig.LauncherFeature
import dev.roy.applibrary.lsp.compat.HotReloadLifecycle
import dev.roy.applibrary.lsp.compat.ModernHookRegistry
import dev.roy.applibrary.lsp.compat.ModernHookRuntime
import dev.roy.applibrary.lsp.compat.ModernReflect
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

// ColorOS host adapter. ShelfReturnSession and ShelfVerticalGesture hold portable policy.
internal object LauncherCategoryPageHooker {
    private const val TAG = "LauncherCategoryPage"
    private val pendingPaletteJobs = AtomicInteger()

    fun hook(loader: ClassLoader): Throwable? {
        return runCatching {
            val api = NativeApi(loader)
            val sessions = ConcurrentHashMap<Activity, Session>()
            val failedGestures = WeakHashMap<Activity, Boolean>()
            val debugStart: () -> Unit = {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    sessions.values.forEach { session -> runCatching { session.debugSnapshot() } }
                }
            }
            fun releaseSession(activity: Activity, restoreState: Boolean = true, drain: Boolean = true) {
                val session = sessions[activity] ?: return
                if (drain && session.hasCancelledNativeStream) failedGestures[activity] = true
                runCatching { session.dispose(restoreState) }
                    .onFailure { HookLog.w(TAG, "Failed to release Shelf ownership", it) }
                sessions.remove(activity, session)
            }
            val disable: () -> Unit = {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (!FeatureConfig.enabled) sessions.keys.toList().forEach { releaseSession(it) }
                }
            }
            HotReloadLifecycle.register("launcher:category-page",
                canReload = { pendingPaletteJobs.get() == 0 && sessions.values.all { it.canReload } },
                detach = {
                    if (ShelfDebugCapture.onStarted === debugStart) ShelfDebugCapture.onStarted = null
                    if (FeatureConfig.onDisabled === disable) FeatureConfig.onDisabled = null
                    sessions.keys.toList().forEach { releaseSession(it) }
                    failedGestures.clear()
                })
            fun isPanelView(view: Any?): Boolean = view is View && sessions.values.any { it.isPanelView(view) }
            fun isActivePanelView(view: Any?): Boolean = view is View && sessions.values.any { it.hasActivePanel && it.isPanelView(view) }
            val unavailable = WeakHashMap<Activity, Boolean>()
            val reordering = ThreadLocal<Session>()
            fun install(method: Method, callback: (XposedInterface.Chain) -> Any?) {
                ModernHookRegistry.installFast("$TAG:${method.toGenericString()}", method, XposedInterface.Hooker(callback))
            }

            val standardLoader = ModernReflect.findClass("com.android.launcher3.model.OplusStandardLoaderResults", loader)
            val baseLoader = ModernReflect.findClass("com.android.launcher3.model.OplusBaseLoaderResults", loader)
            install(baseLoader.getDeclaredMethod("shouldBindAllAppsForTaskbar")) { chain ->
                LauncherCategoryPageRules.shouldBindApps(
                    LspConfig.isLauncherFeatureEnabledXposed(LauncherFeature.RightmostCategories),
                    chain.thisObject?.javaClass === standardLoader, chain.proceed() as Boolean,
                )
            }
            install(standardLoader.getDeclaredMethod("preBindAllApps")) { chain ->
                val result = chain.proceed()
                if (chain.thisObject?.javaClass === standardLoader &&
                    LspConfig.isLauncherFeatureEnabledXposed(LauncherFeature.RightmostCategories)
                ) {
                    runCatching { api.prepareStandardCategories(chain.thisObject!!) }
                        .onFailure { HookLog.w(TAG, "Failed to prepare standard-mode category data", it) }
                }
                result
            }

            install(api.launcher.getDeclaredMethod("dispatchTouchEvent", MotionEvent::class.java)) { chain ->
                val activity = chain.thisObject as? Activity ?: return@install chain.proceed()
                val event = chain.getArg(0) as? MotionEvent ?: return@install chain.proceed()
                failedGestures[activity]?.let { claimed ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) failedGestures.remove(activity)
                    else {
                        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                            failedGestures.remove(activity)
                        }
                        return@install if (claimed) true else chain.proceed()
                    }
                }
                if (!LspConfig.isLauncherFeatureEnabledXposed(LauncherFeature.RightmostCategories)) {
                    val claimed = event.actionMasked != MotionEvent.ACTION_DOWN && sessions[activity]?.hasCancelledNativeStream == true
                    releaseSession(activity, drain = false)
                    if (claimed && event.actionMasked != MotionEvent.ACTION_UP && event.actionMasked != MotionEvent.ACTION_CANCEL) {
                        failedGestures[activity] = true
                    }
                    return@install if (claimed) true else chain.proceed()
                }
                if (unavailable[activity] == true) return@install chain.proceed()
                var session = sessions[activity]
                val handled = try {
                    if (session == null) {
                        session = Session(activity, api)
                        sessions[activity] = session
                        session.schedulePanelPreparation()
                    }
                    session.handle(event) {
                        val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                        try { chain.proceed(arrayOf(cancel)) } finally { cancel.recycle() }
                    }
                } catch (error: Throwable) {
                    val claimed = session?.hasCancelledNativeStream == true
                    runCatching { session?.dispose() }.onFailure { HookLog.w(TAG, "Failed to restore native state", it) }
                    sessions.remove(activity)
                    if (error is NoSuchMethodException || error is NoSuchFieldException || error is LinkageError) {
                        unavailable[activity] = true
                    }
                    failedGestures[activity] = claimed
                    HookLog.w(TAG, "Category entry unavailable, keeping native gestures", error)
                    claimed
                }
                if (handled) true else chain.proceed()
            }

            install(api.launcher.getDeclaredMethod("onBackPressed")) { chain ->
                val session = sessions[chain.thisObject]
                val handled = runCatching { session?.handleBack() == true }.getOrElse { error ->
                    runCatching { session?.abort() }
                    HookLog.w(TAG, "Category back gesture unavailable", error)
                    false
                }
                if (handled) null else chain.proceed()
            }

            // Lifecycle hooks: NEVER reset or restore workspace on `onPause` when panel is active!
            runCatching {
                val onResumeMethod = generateSequence<Class<*>>(api.launcher) { it.superclass }
                    .firstNotNullOfOrNull { c -> c.declaredMethods.firstOrNull { it.name == "onResume" && it.parameterCount == 0 } }
                if (onResumeMethod != null) {
                    install(onResumeMethod) { chain ->
                        val activity = chain.thisObject as? Activity
                        if (activity != null) {
                            if (!FeatureConfig.enabled) releaseSession(activity)
                            else runCatching { sessions[activity]?.onActivityPreResume() }
                                .onFailure { HookLog.w(TAG, "Shelf pre-resume unavailable", it) }
                        }
                        val res = chain.proceed()
                        if (activity != null && LspConfig.isLauncherFeatureEnabledXposed(LauncherFeature.RightmostCategories)) {
                            runCatching {
                                val session = sessions[activity] ?: Session(activity, api).also { sessions[activity] = it }
                                session.onActivityPostResume()
                                session.schedulePanelPreparation()
                            }.onFailure { HookLog.w(TAG, "Shelf resume unavailable", it) }
                        }
                        res
                    }
                }
            }

            for (name in listOf("onPause", "onDestroy", "onConfigurationChanged")) {
                val method = if (name == "onConfigurationChanged") {
                    api.launcher.getDeclaredMethod(name, Configuration::class.java)
                } else api.launcher.getDeclaredMethod(name)
                install(method) { chain ->
                    val activity = chain.thisObject as? Activity
                    if (activity != null) {
                        if (name == "onPause") {
                            if (!FeatureConfig.enabled) releaseSession(activity)
                            else runCatching { sessions[activity]?.onLauncherPaused() }
                                .onFailure { HookLog.w(TAG, "Failed to handle Shelf pause", it) }
                        } else {
                            val destroying = name == "onDestroy"
                            releaseSession(activity, restoreState = !destroying, drain = !destroying)
                            unavailable.remove(activity)
                            if (destroying) failedGestures.remove(activity)
                        }
                    }
                    chain.proceed()
                }
            }

            // Observe the OEM's actual transition; rewrite the destination before building it, not here.
            install(api.stateManager.getDeclaredMethod("onStateTransitionStart", api.baseState)) { chain ->
                val session = sessions.values.firstOrNull { it.manager === chain.thisObject }
                val targetState = chain.getArg(0)
                runCatching { session?.onNativeStateChange(targetState) }
                    .onFailure { HookLog.w(TAG, "Failed to release category gesture", it) }
                if (session?.isPanelDestination(targetState) == true) api.panelModeScope.withDrawer { chain.proceed() }
                else chain.proceed()
            }

            install(api.stateManager.getDeclaredMethod("onStateTransitionEnd", api.baseState)) { chain ->
                val session = sessions.values.firstOrNull { it.manager === chain.thisObject }
                val result = if (session?.isPanelDestination(chain.getArg(0)) == true) {
                    api.panelModeScope.withDrawer { chain.proceed() }
                } else chain.proceed()
                session?.let {
                    runCatching { session.onNativeStateComplete(chain.getArg(0)) }
                        .onFailure { HookLog.w(TAG, "Failed to restore drawer entry", it) }
                }
                result
            }

            install(api.stateManager.getDeclaredMethod("getStateHandlers")) { chain ->
                val handlers = chain.proceed()
                sessions.values.firstOrNull { it.manager === chain.thisObject }?.remapHandlers(handlers) ?: handlers
            }

            // Only a tracked return may rewrite a NORMAL destination.
            for (method in api.stateManager.declaredMethods.filter {
                it.name == "goToState" && it.parameterCount >= 1 && api.baseState.isAssignableFrom(it.parameterTypes[0])
            }) {
                install(method) { chain ->
                    val session = sessions.values.firstOrNull { it.manager === chain.thisObject }
                    val targetState = chain.getArg(0)
                    if (session != null && session.shouldReturnToPanel(targetState)) {
                        val args = chain.args.toTypedArray()
                        args[0] = api.state("ALL_APPS")
                        HookLog.d(TAG, "Category app return target (${method.parameterCount}-arg): ALL_APPS")
                        return@install api.panelModeScope.withDrawer { chain.proceed(args) }
                    }
                    if (session?.isPanelDestination(targetState) == true) api.panelModeScope.withDrawer { chain.proceed() }
                    else {
                        runCatching { session?.releaseForNativeExit(targetState) }
                            .onFailure { HookLog.w(TAG, "Shelf native exit unavailable", it) }
                        chain.proceed()
                    }
                }
            }

            api.stateManager.declaredMethods.firstOrNull { it.name == "getRestState" && it.parameterCount == 0 }?.let { m ->
                install(m) { chain ->
                    val session = sessions.values.firstOrNull { it.manager === chain.thisObject }
                    if (session?.shouldHoldPanelOnReturn == true) api.state("ALL_APPS") else chain.proceed()
                }
            }

            for (method in api.stateManager.declaredMethods.filter {
                it.name in setOf(
                    "createAnimationToNewWorkspace",
                    "createAnimationToNewWorkspaceInternal",
                    "createAtomicAnimation",
                    "goToStateAnimated",
                    "goToToggleStateWithSpringStart",
                ) && it.parameterCount >= 1
            }) {
                install(method) { chain ->
                    val session = sessions.values.firstOrNull { it.manager === chain.thisObject }
                    if (session == null) return@install chain.proceed()
                    // For createAtomicAnimation(fromState, toState, config), target is arg 1; otherwise arg 0
                    val targetIdx = if (method.name == "createAtomicAnimation" && chain.args.size >= 2) 1 else 0
                    val targetState = chain.getArg(targetIdx)
                    if (session.shouldForceAllAppsDestination(targetState)) {
                        val args = chain.args.toTypedArray()
                        args[targetIdx] = api.state("ALL_APPS")
                        if (targetIdx == 1 && args[0] === api.state("NORMAL")) {
                            args[0] = api.state("ALL_APPS")
                        }
                        HookLog.d(TAG, "Category app return animation (${method.name}): forced ALL_APPS")
                        return@install api.panelModeScope.withDrawer { chain.proceed(args) }
                    }
                    if (session.isPanelDestination(targetState)) api.panelModeScope.withDrawer { chain.proceed() }
                    else chain.proceed()
                }
            }

            // Resolve the Launcher belonging to this Quickstep helper, not a global active session.
            runCatching {
                val type = ModernReflect.findClassIfExists("com.android.quickstep.r3", loader)
                    ?: LauncherDexResolver.type(loader, "category-home-return") { dex ->
                        dex.findMethod { matcher {
                            usingStrings("resetFullscreenProgress, state =")
                            paramTypes("com.android.launcher3.BaseQuickstepLauncher")
                            returnType = "void"
                        } }.single().className
                    }
                val homeTarget = type.declaredMethods.single {
                    !it.isBridge && it.parameterTypes.singleOrNull()?.name ==
                        "com.android.quickstep.GestureState\$GestureEndTarget" &&
                        api.baseState.isAssignableFrom(it.returnType)
                }
                val getActivity = type.declaredMethods.single {
                    it.parameterCount == 0 && Modifier.isStatic(it.modifiers) &&
                        Activity::class.java.isAssignableFrom(it.returnType)
                }.apply { isAccessible = true }
                install(homeTarget) { chain ->
                    if ((chain.getArg(0) as? Enum<*>)?.name != "HOME") return@install chain.proceed()
                    val owner = runCatching { getActivity.invoke(null) as? Activity }.getOrNull()
                    if (owner != null && sessions[owner]?.shouldHoldPanelOnReturn == true) api.state("ALL_APPS") else chain.proceed()
                }
            }.onFailure { HookLog.w(TAG, "Category Quickstep return capability unavailable", it) }

            val injector = ModernReflect.findClass("com.android.launcher3.statemanager.StateManagerInjector", loader)
            install(injector.getDeclaredMethod("injectReapplyState")) { chain ->
                val activity = ModernReflect.getObjectField(chain.thisObject!!, "mActivity")
                if (sessions[activity]?.shouldRetainPanelState() != true) chain.proceed()
                else api.panelModeScope.withDrawer { chain.proceed() }
            }

            val drawerGuard = ModernReflect.findClass("com.android.launcher3.allapps.OplusDrawerCanBeBlockedUtilsKt", loader)
            install(drawerGuard.declaredMethods.single { it.name == "isDrawerOpenGestureAtCollapsedProgress" }) { chain ->
                if (sessions[chain.getArg(0)]?.hasActivePanel == true) false else chain.proceed()
            }

            for (name in listOf(
                "com.android.launcher3.uioverrides.touchcontrollers.OplusPortraitStatesTouchController",
                "com.android.launcher3.uioverrides.touchcontrollers.PortraitStatesTouchController",
                "com.android.launcher3.touch.AllAppsSwipeController",
            )) {
                val touchController = ModernReflect.findClassIfExists(name, loader) ?: continue
                install(touchController.getDeclaredMethod("canInterceptTouch\$2", MotionEvent::class.java)) { chain ->
                    val activity = ModernReflect.getObjectField(chain.thisObject!!, "mLauncher")
                    if (sessions[activity]?.hasActivePanel == true) false else chain.proceed()
                }
            }
            for (name in listOf(
                "com.android.launcher3.uioverrides.touchcontrollers.NavBarToHomeTouchController",
                "com.android.launcher3.uioverrides.touchcontrollers.OplusPortraitStatesTouchController",
            )) {
                val touchController = ModernReflect.findClass(name, loader)
                install(touchController.getDeclaredMethod("onControllerInterceptTouchEvent", MotionEvent::class.java)) { chain ->
                    val activity = ModernReflect.getObjectField(chain.thisObject!!, "mLauncher")
                    if (sessions[activity]?.hasActivePanel == true) false else chain.proceed()
                }
            }

            val appsClass = ModernReflect.findClass("com.android.launcher3.allapps.OplusLauncherAllAppsContainerView", loader)
            install(appsClass.getDeclaredMethod("resetToMainPageWhenSupportCategory")) { chain ->
                if (isPanelView(chain.thisObject)) null else chain.proceed()
            }
            // Prevent native state transitions from re-showing the "全部 | 分类" tab bar & "⋮" menu on the panel
            // or switching the panel back to tab 0 ("全部")
            for (m in appsClass.declaredMethods.filter { it.name == "updateCategoryTabVisibility" || it.name == "switchToTab" }) {
                install(m) { chain ->
                    val self = chain.thisObject as? View
                    if (self != null && isPanelView(self)) {
                        if (m.name == "switchToTab" && (chain.args.firstOrNull() as? Int) == 0) {
                            return@install chain.proceed(arrayOf(1))
                        }
                        val res = api.panelModeScope.withDrawer { chain.proceed() }
                        sessions.values.firstOrNull { it.isPanelView(self) }?.requestPanelLayout()
                        return@install res
                    }
                    // If `self` is the NATIVE `drawer` while a standalone panel is active, block it from
                    // taking over the screen on app return (fixes Screenshot 2438!)
                    val ownerSession = sessions.values.firstOrNull { it.hasActivePanel && it.isNativeDrawerView(self) }
                    if (ownerSession != null) {
                        ownerSession.enforcePanelAndHideWorkspace()
                        return@install null
                    }
                    chain.proceed()
                }
            }
            appsClass.declaredMethods.first { it.name == "getAppsList" }.let { method ->
                install(method) { chain ->
                    if (api.creatingPanel.get() == true) chain.getArg(1)?.let { api.panelStores[it] = true }
                    chain.proceed()
                }
            }
            val appsList = ModernReflect.findClass("com.android.launcher3.allapps.LauncherAlphabeticalAppsList", loader)
            for (name in listOf("refillCategoryAdapterItemsPredictedApps", "refillCategoryAdapterItemsRecentAddApps")) {
                install(appsList.getDeclaredMethod(name)) { chain ->
                    if (api.isPanelStore(ModernReflect.getObjectField(chain.thisObject!!, "mAllAppsStore"))) null else chain.proceed()
                }
            }
            val baseList = ModernReflect.findClass("com.android.launcher3.allapps.OplusAlphabeticalAppsList", loader)
            install(baseList.declaredMethods.first { it.name == "getTargetPredictedApps" }) { chain ->
                if (api.isPanelStore(chain.getArg(0))) emptyList<Any>() else chain.proceed()
            }
            val utils = ModernReflect.findClass("com.android.launcher3.allapps.AllAppsUtils", loader)
            install(utils.declaredMethods.single { it.name == "isNeedRefillPredictionsApps" }) { chain ->
                val list = chain.getArg(2)
                if (list != null && api.isPanelStore(ModernReflect.getObjectField(list, "mAllAppsStore"))) false
                else chain.proceed()
            }
            val categoryDrag = ModernReflect.findClass("com.android.launcher3.allapps.OplusCategoryItemTouchHelperCallback", loader)
            install(categoryDrag.declaredMethods.single { it.name == "onSelectedChanged" }) { chain ->
                val recycler = ModernReflect.getObjectField(chain.thisObject!!, "mRecyclerView") as? View
                val session = sessions.values.firstOrNull { recycler != null && it.isPanelView(recycler) }
                if (session == null) return@install chain.proceed()
                session.onCategoryDragChanged(chain.getArg(1) == 2)
                api.panelModeScope.withDrawer { chain.proceed() }
            }
            install(categoryDrag.declaredMethods.single { it.name == "onViewReleased" }) { chain ->
                val recycler = ModernReflect.getObjectField(chain.thisObject!!, "mRecyclerView") as? View
                val session = sessions.values.firstOrNull { recycler != null && it.isPanelView(recycler) }
                val result = chain.proceed()
                session?.commitCategoryOrder()
                result
            }
            val baseAdapter = ModernReflect.findClass("com.android.launcher3.allapps.BaseAllAppsAdapter", loader)
            install(baseAdapter.getDeclaredMethod("swapPosition", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)) { chain ->
                val list = ModernReflect.getObjectField(chain.thisObject!!, "mApps")!!
                val store = ModernReflect.getObjectField(list, "mAllAppsStore")
                val session = sessions.values.firstOrNull { it.isPanelStore(store) } ?: return@install chain.proceed()
                val previous = reordering.get()
                reordering.set(session)
                try { api.panelModeScope.withDrawer { chain.proceed() } }
                finally { if (previous == null) reordering.remove() else reordering.set(previous) }
            }
            val categoryType = ModernReflect.findClass("com.android.launcher3.allapps.appcategory.AppCategoryType", loader)
            install(categoryType.declaredMethods.single { it.name == "saveItemsOrder" }) { chain ->
                val session = reordering.get() ?: return@install chain.proceed()
                session.saveCategoryOrder(chain.getArg(0) as List<*>)
                null
            }
            install(baseList.declaredMethods.single { it.name == "notifyCategoryPageUpdate" }) { chain ->
                val store = ModernReflect.getObjectField(chain.thisObject!!, "mAllAppsStore")
                val session = sessions.values.firstOrNull { it.isPanelStore(store) } ?: return@install chain.proceed()
                session.restoreCategoryOrder(chain.getArg(1))
                val result = chain.proceed()
                ModernReflect.callMethod(chain.thisObject, "syncCategoryPageFingerprintAfterFolderReorder")
                result
            }
            val storeClass = ModernReflect.findClass("com.android.launcher3.allapps.AllAppsStore", loader)
            install(storeClass.getDeclaredMethod("notifyUpdate")) { chain ->
                val result = chain.proceed()
                sessions.values.toList().forEach { session ->
                    runCatching { session.syncStore(chain.thisObject!!) }
                        .onFailure { HookLog.w(TAG, "Failed to refresh category app list", it) }
                }
                result
            }
            val nativeStore = ModernReflect.findClass("com.android.launcher3.allapps.OplusAllAppsStore", loader)
            install(nativeStore.declaredMethods.single { it.name == "addOrUpdateApps" }) { chain ->
                if (api.isPanelStore(chain.thisObject)) api.panelModeScope.withDrawer { chain.proceed() }
                else chain.proceed()
            }
            install(nativeStore.declaredMethods.single { it.name == "setApps" && it.parameterCount == 4 }) { chain ->
                val result = chain.proceed()
                sessions.values.toList().forEach { session ->
                    runCatching { session.syncStore(chain.thisObject!!) }
                        .onFailure { HookLog.w(TAG, "Failed to bind category app list", it) }
                }
                result
            }
            val adapter = ModernReflect.findClass("com.android.launcher3.allapps.LauncherAllAppsGridAdapter", loader)
            install(adapter.getDeclaredMethod("getItemCount")) { chain ->
                val list = ModernReflect.getObjectField(chain.thisObject!!, "mApps")!!
                if (!api.isPanelStore(ModernReflect.getObjectField(list, "mAllAppsStore"))) chain.proceed()
                else api.panelModeScope.withDrawer { chain.proceed() }
            }
            for (name in listOf(
                "com.android.launcher3.allapps.OplusAllAppsGridAdapter",
                "com.android.launcher3.allapps.search.OplusAllAppsSearchAdapter",
            )) {
                val headerAdapter = ModernReflect.findClass(name, loader)
                install(headerAdapter.getDeclaredMethod("getEmptyHeaderHeight")) { chain ->
                    val list = ModernReflect.getObjectField(chain.thisObject!!, "mApps")!!
                    if (api.isPanelStore(ModernReflect.getObjectField(list, "mAllAppsStore"))) 0 else chain.proceed()
                }
            }
            val taskbar = ModernReflect.findClass("com.android.launcher3.taskbar.TaskbarUtils", loader)
            install(taskbar.declaredMethods.single { it.name == "getScreenWidth" }) { chain ->
                api.searchRowWidth.get()?.takeIf { it > 0 } ?: chain.proceed()
            }
            val search = ModernReflect.findClass("com.android.launcher3.allapps.search.LauncherAppsSearchContainerLayout", loader)
            install(api.mode.drawer) { chain ->
                if (api.panelModeScope.active) true else chain.proceed()
            }
            install(api.mode.standard) { chain ->
                if (api.panelModeScope.active) false else chain.proceed()
            }
            val inflateSearch = listOf("inflateSearchViewAnimate\$1", "inflateSearchViewAnimate").first { candidate ->
                search.declaredMethods.any { it.name == candidate && it.parameterCount == 0 }
            }
            for (name in listOf("setupColorFilter", "resetColorFilter", inflateSearch, "onLayout", "resetSearchBoxToOriginalWidthInNonColorMode")) {
                val method = search.declaredMethods.first { it.name == name }
                if (name == "resetColorFilter" || name == "resetSearchBoxToOriginalWidthInNonColorMode") {
                    if (!ModernHookRuntime.requireModule().deoptimize(method)) HookLog.w(TAG, "Search width caller deoptimization unavailable")
                }
                install(method) { chain ->
                    if (api.creatingPanel.get() != true && !isPanelView(chain.thisObject)) return@install chain.proceed()
                    api.withSearchRow(chain.thisObject as View) { api.panelModeScope.withDrawer { chain.proceed() } }
                }
            }

            // Only an icon owned by this Shelf session can arm an app return.
            val onStartingActivity = generateSequence<Class<*>>(appsClass) { it.superclass }
                .firstNotNullOf { type -> type.declaredMethods.singleOrNull { it.name == "onStartingActivity" && it.parameterCount == 1 } }
            install(onStartingActivity) { chain ->
                val source = chain.getArg(0) as? View
                val session = sessions.values.firstOrNull { it.ownsLaunchSource(source) }
                    ?: return@install chain.proceed()
                val launch = runCatching { session.beginPanelLaunch(source!!) }
                    .onFailure { HookLog.w(TAG, "Could not capture Shelf launch", it) }.getOrNull()
                try {
                    api.panelModeScope.withDrawer { chain.proceed() }
                } catch (error: Throwable) {
                    session.cancelPanelLaunch(launch)
                    throw error
                }
            }

            val baseLauncher = ModernReflect.findClass("com.android.launcher3.Launcher", loader)
            for (startMethod in generateSequence<Class<*>>(api.launcher) { it.superclass }
                .takeWhile { baseLauncher.isAssignableFrom(it) }
                .flatMap { it.declaredMethods.asSequence() }
                .filter { it.name == "startActivitySafely" && it.parameterCount >= 1 && View::class.java.isAssignableFrom(it.parameterTypes[0]) }
                .toList()) {
                install(startMethod) { chain ->
                    val session = sessions[chain.thisObject]
                    val source = chain.getArg(0) as? View
                    if (session == null || !session.ownsLaunchSource(source)) return@install chain.proceed()
                    session.startPanelActivity(source!!, startMethod.returnType) {
                        api.panelModeScope.withDrawer { chain.proceed() }
                    }
                }
            }

            val categoryFolder = ModernReflect.findClass("com.android.launcher3.allapps.categoryfolder.CategoryFolder", loader)
            install(categoryFolder.getDeclaredMethod("closeQuitAllApp", Boolean::class.javaPrimitiveType)) { chain ->
                val folder = chain.thisObject as ViewGroup
                val session = sessions.values.firstOrNull { it.isPanelFolder(folder) }
                    ?: return@install chain.proceed()
                if (session.isInvokingZoomClose(folder)) return@install chain.proceed()
                if (session.shouldKeepExpandedFolder(folder)) {
                    HookLog.d(TAG, "Category folder retained for app return (within threshold)")
                    return@install null
                }
                // CRITICAL FIX for `2451.jpg` ("Swiping up the bottom gesture bar causes the subfolder to
                // drop like a waterfall into a blank blurred background, then pop the App Library back in"):
                // `closeQuitAllApp` is ColorOS's "drop folder down like a waterfall and quit AllApps" animation!
                // When the user swipes up the bottom bar inside an open App Library subfolder, they want the
                // subfolder to smoothly zoom-close back into its 2x2 category card on the App Library page!
                val animate = (chain.getArg(0) as? Boolean) ?: true
                if (animate) session.recordFolderExitOrigin()
                if (animate && session.animateCloseSubFolderToGrid(folder, "closeQuitAllApp")) {
                    HookLog.d(TAG, "Redirected closeQuitAllApp -> smooth zoom-close back to category card")
                    null
                } else {
                    chain.proceed()
                }
            }
            install(categoryFolder.getDeclaredMethod("closeComplete", Boolean::class.javaPrimitiveType)) { chain ->
                val folder = chain.thisObject as ViewGroup
                val session = sessions.values.firstOrNull { it.isPanelFolder(folder) }
                    ?: return@install chain.proceed()
                val nodes = runCatching { session.folderAnimationNodes(folder) }.getOrElse { emptyList() }
                try { api.panelModeScope.withDrawer { chain.proceed() } }
                finally {
                    runCatching { session.releaseClosedFolder(folder, nodes) }
                        .onFailure { HookLog.w(TAG, "Category folder close cleanup unavailable", it) }
                }
            }

            for (caller in listOf(baseLauncher, api.launcher).flatMap { type ->
                type.declaredMethods.filter { it.name == "onNewIntent" || it.name == "closeOpenFolder" }
            }) {
                if (!ModernHookRuntime.requireModule().deoptimize(caller)) HookLog.w(TAG, "Category folder close caller deoptimization unavailable")
            }

            for (homeIntent in listOf(baseLauncher, api.launcher).distinct().flatMap { type ->
                type.declaredMethods.filter { it.name == "onNewIntent" &&
                    it.parameterTypes.contentEquals(arrayOf(Intent::class.java)) && it.returnType == Void.TYPE }
            }) {
                install(homeIntent) { chain ->
                    val intent = chain.getArg(0) as? Intent
                    val handled = intent != null && intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_HOME) &&
                        runCatching { sessions[chain.thisObject]?.handleForegroundHome() == true }
                            .onFailure { HookLog.w(TAG, "Category Home intent unavailable", it) }.getOrDefault(false)
                    if (handled) null else chain.proceed()
                }
            }

            // Suppress native close only for the folder owned by a tracked launch.
            for (closeOpen in listOf(baseLauncher, api.launcher).flatMap { type ->
                type.declaredMethods.filter { it.name == "closeOpenFolder" }
            }) {
                install(closeOpen) { chain ->
                    val session = sessions[chain.thisObject]
                    if (session != null && session.hasActivePanel && session.shouldBlockNativeFolderClose()) {
                        return@install null
                    }
                    chain.proceed()
                }
            }

            install(baseLauncher.getDeclaredMethod("isBackToAllApps")) { chain ->
                if (sessions[chain.thisObject]?.shouldHoldPanelOnReturn == true) true else chain.proceed()
            }

            val nativeSearchBar = ModernReflect.findClass("com.coui.appcompat.searchview.COUISearchBar", loader)
            val backgroundBounds = nativeSearchBar.getDeclaredField("mBackgroundRect").apply { isAccessible = true }
            install(nativeSearchBar.getDeclaredMethod("onLayout", Boolean::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            )) { chain ->
                val result = chain.proceed()
                val bar = chain.thisObject as View
                sessions.values.firstOrNull { it.isPanelView(bar) }?.syncSearchBackground(bar, backgroundBounds.get(bar) as Rect)
                result
            }

            // Keep OEM matching behavior available; trace lookup and target validation separately.
            val appCloseTarget = api.launcher.declaredMethods.single { it.name == "getFirstMatchForAppClose" }
            if (!ModernHookRuntime.requireModule().deoptimize(appCloseTarget)) HookLog.w(TAG, "Category app close caller deoptimization unavailable")
            install(appCloseTarget) { chain ->
                val session = sessions[chain.thisObject] ?: return@install chain.proceed()
                session.recordReturnMatchEntry()
                if (!runCatching { session.prepareIconReturn() }
                        .onFailure { HookLog.w(TAG, "Shelf return preparation failed", it) }.getOrDefault(false)) {
                    session.recordReturnMatchSkipped()
                    return@install chain.proceed()
                }
                val nativeMatch = shelfTrace("Shelf.nativeIconLookup") { api.panelModeScope.withDrawer { chain.proceed() } } as? View
                val target = runCatching { shelfTrace("Shelf.returnTarget") { session.resolveAppCloseReturnTarget(nativeMatch) } }
                    .onFailure { HookLog.w(TAG, "Shelf icon target unavailable", it) }.getOrNull()
                session.recordIconGeometry("return", target)
                target
            }

            val nativeController = ModernReflect.findClass("com.android.launcher3.allapps.OplusAllAppsTransitionController", loader)
            val interceptedControllers = setOf("uninterested", "setState", "setStateWithAnimation", "setProgress", "setAlphas")
            for (method in nativeController.declaredMethods.filter { it.name in interceptedControllers && !it.isBridge }) {
                install(method) { chain ->
                    val controllerOwner = sessions.values.firstOrNull {
                        it.isNativeDrawerController(chain.thisObject) || it.isPanelController(chain.thisObject)
                    } ?: return@install chain.proceed()
                    if (controllerOwner.isNativeDrawerController(chain.thisObject)) {
                        // The native drawer is hidden for the ownership transaction. Do not touch the panel here.
                        controllerOwner.hideNativeDrawer()
                        return@install null
                    }
                    if (controllerOwner.shouldHoldPanelOnReturn) {
                        if (method.name == "setProgress" && chain.args.size == 1 && chain.args[0] is Float &&
                            !controllerOwner.isPreparingNativeBackdrop) return@install null
                        if ((method.name == "setState" || method.name == "setStateWithAnimation") &&
                            chain.args.firstOrNull() === api.state("NORMAL")) {
                            val args = chain.args.toTypedArray()
                            args[0] = api.state("ALL_APPS")
                            return@install api.panelModeScope.withDrawer { chain.proceed(args) }
                        }
                    }
                    api.panelModeScope.withDrawer { chain.proceed() }
                }
            }

            install(search.getDeclaredMethod("onSearchBarClick")) { chain ->
                if (!isActivePanelView(chain.thisObject)) return@install chain.proceed()
                ShelfDebugCapture.record(ShelfDebugJournal.Event.OEM_SEARCH_ENTER)
                api.panelModeScope.withDrawer { chain.proceed() }
            }
            val searchBase = ModernReflect.findClass("com.android.launcher3.allapps.search.LauncherTaskbarAppsSearchContainerLayout", loader)
            install(searchBase.declaredMethods.single { it.name == "onSearchResult" }) { chain ->
                if (!isActivePanelView(chain.thisObject)) return@install chain.proceed()
                val result = api.panelModeScope.withDrawer { chain.proceed() }
                val matched = (chain.getArg(0) as? List<*>)?.size
                ShelfDebugCapture.record(ShelfDebugJournal.Event.OEM_SEARCH_RESULTS, value = matched?.toLong() ?: -1L)
                result
            }
            val searchLists = ModernReflect.findClass("com.android.launcher3.allapps.search.SearchListUtils", loader)
            install(searchLists.declaredMethods.single { it.name == "getSearchListTargetTranslateY" }) { chain ->
                if (isPanelView(chain.getArg(1))) 0f else chain.proceed()
            }
            val imeCallback = ModernReflect.findClass("com.android.launcher3.allapps.search.TranslateInsetsAnimationCallback", loader)
            fun isPanelIme(callback: Any?): Boolean = callback != null &&
                isActivePanelView(ModernReflect.getObjectField(callback, "view"))
            for (name in listOf("onPrepare", "onStart", "onProgress", "onEnd")) {
                install(imeCallback.declaredMethods.single { it.name == name }) { chain ->
                    if (isPanelIme(chain.thisObject)) api.panelModeScope.withDrawer { chain.proceed() }
                    else chain.proceed()
                }
            }
            install(imeCallback.declaredMethods.single { it.name == "updateTranslateY" }) { chain ->
                if (!isPanelIme(chain.thisObject)) return@install chain.proceed()
                api.panelModeScope.withDrawer {
                    chain.proceed(arrayOf(0f, 0f, chain.getArg(2), chain.getArg(3)))
                }
            }
            install(imeCallback.declaredMethods.single { it.name == "startSearchViewAndRecyclerViewAnim" }) { chain ->
                if (!isPanelIme(chain.thisObject)) return@install chain.proceed()
                val view = ModernReflect.getObjectField(chain.thisObject!!, "view") as View
                val margin = view.resources.getIdentifier("all_apps_category_search_container_margin_bottom_search", "dimen", "com.android.launcher")
                require(margin != 0) { "Native search margin missing" }
                val offset = view.paddingBottom - view.resources.getDimensionPixelSize(margin)
                api.panelModeScope.withDrawer { chain.proceed(arrayOf(offset, chain.getArg(1))) }
            }
            val holder = ModernReflect.findClass("com.android.launcher3.allapps.BaseAllAppsContainerView\$AdapterHolder", loader)
            install(holder.getDeclaredMethod("applyPadding")) { chain ->
                val result = chain.proceed()
                val view = ModernReflect.getObjectField(chain.thisObject!!, "mRecyclerView") as? View
                if (view != null) sessions.values.firstOrNull { it.isActivePanelView(view) }?.onNativePadding(view)
                result
            }
            val recycler = ModernReflect.findClass("com.android.launcher3.allapps.OplusAllAppsRecyclerView", loader)
            val colorPages = ModernReflect.findClass("com.android.launcher3.allapps.colorfilter.OplusColorFilterPagedView", loader)
            for (name in listOf("updateLayoutForPage", "updateListLayoutParam", "updateTitleLayoutParam", "updateSwitchPageAnimParam")) {
                val method = colorPages.declaredMethods.single { it.name == name }
                install(method) { chain ->
                    val target = if (Modifier.isStatic(method.modifiers)) chain.getArg(0) else chain.thisObject
                    val result = chain.proceed()
                    sessions.values.firstOrNull { target is View && it.isPanelView(target) }?.requestPanelLayout()
                    result
                }
            }
            install(ModernReflect.findMethodExact(recycler, "shouldInterceptBeyondTopAndBottom", arrayOf(MotionEvent::class.java))) { chain ->
                if (isPanelView(chain.thisObject)) false else chain.proceed()
            }
            val allAppsState = loader.loadClass("com.android.launcher3.uioverrides.states.OplusAllAppsState")
            val scrimColor = allAppsState.getMethod("getWorkspaceScrimColor", baseLauncher)
            install(scrimColor) { chain ->
                if (sessions[chain.getArg(0)]?.hasActivePanel == true) Color.TRANSPARENT else chain.proceed()
            }
            val baseApps = ModernReflect.findClass("com.android.launcher3.allapps.BaseAllAppsContainerView", loader)
            install(baseApps.getDeclaredMethod("drawOnScrim", Canvas::class.java)) { chain ->
                if (isPanelView(chain.thisObject)) null else chain.proceed()
            }
            val pager = ModernReflect.findClass("com.android.launcher3.allapps.OplusCategoryPagedView", loader)
            for (name in listOf("onInterceptTouchEvent", "onTouchEvent")) {
                install(ModernReflect.findMethodExact(pager, name, arrayOf(MotionEvent::class.java))) { chain ->
                    if (pager.isInstance(chain.thisObject) && sessions.values.any { it.isPanelView(chain.thisObject as View) }) false
                    else chain.proceed()
                }
            }
            ShelfDebugCapture.onStarted = debugStart
            FeatureConfig.onDisabled = disable
            HookLog.i(TAG, "Shelf hooks installed: ${dev.roy.applibrary.BuildConfig.VERSION_NAME} (${dev.roy.applibrary.BuildConfig.VERSION_CODE})")
        }.onFailure {
            ModernHookRegistry.unhookPrefix("$TAG:")
            HookLog.w(TAG, "Rightmost category page hooks unavailable", it)
        }.exceptionOrNull()
    }

    private class NativeApi(loader: ClassLoader) {
        val creatingPanel = ThreadLocal<Boolean>()
        val panelModeScope = LauncherCategoryModeScope()
        val searchRowWidth = ThreadLocal<Int>()
        fun <T> withSearchRow(view: View, block: () -> T): T {
            val previous = searchRowWidth.get()
            val width = view.layoutParams?.width?.takeIf { it > 0 } ?: view.width
            if (width > 0) searchRowWidth.set(width)
            try { return block() }
            finally { if (previous == null) searchRowWidth.remove() else searchRowWidth.set(previous) }
        }
        val panelStores: MutableMap<Any, Boolean> = Collections.synchronizedMap(WeakHashMap())
        fun isPanelStore(store: Any?): Boolean = store != null && panelStores[store] == true
        val launcher = ModernReflect.findClass("com.android.launcher3.Launcher", loader)
        val stateManager = ModernReflect.findClass("com.android.launcher3.statemanager.StateManager", loader)
        val baseState = ModernReflect.findClass("com.android.launcher3.statemanager.BaseState", loader)
        val state = ModernReflect.findClass("com.android.launcher3.LauncherState", loader)
        val config = ModernReflect.findClass("com.android.launcher3.states.StateAnimationConfig", loader)
        val mode = LauncherModeApi(loader)
        private val floating = ModernReflect.findClass("com.android.launcher3.AbstractFloatingView", loader)
        private val activityContext = ModernReflect.findClass("com.android.launcher3.views.ActivityContext", loader)
        val goToState = stateManager.getDeclaredMethod("goToState", baseState, Boolean::class.javaPrimitiveType)
        val getState = stateManager.getDeclaredMethod("getState")
        private val topView = floating.getDeclaredMethod("getTopOpenView", activityContext)
        private val appClosing = runCatching {
            ModernReflect.findClass("com.android.launcher3.anim.engine.helper.AnimStateQueryUtil", loader)
                .getDeclaredMethod("isAppClosing", ModernReflect.findClass("com.android.launcher3.Launcher", loader))
        }.onFailure { HookLog.w(TAG, "Category return animation query unavailable", it) }.getOrNull()
        private var touchQueryWarningShown = false
        private val recentsGesture = ModernReflect.findClassIfExists("com.android.quickstep.views.OplusRecentsViewImpl", loader)
            ?.methods?.firstOrNull { it.name == "isGustureActive" && it.parameterCount == 0 }
        private val appAnimation = appClosing?.let { query ->
            runCatching { query.declaringClass.getDeclaredMethod("isAppAnimRunning", query.parameterTypes[0]) }.getOrNull()
        }

        // Preserve the existing gate; expose the first unmet group without per-poll logging.
        fun inputBlockers(activity: Activity, manager: Any, allApps: Any): Int {
            if (!activity.hasWindowFocus()) return 1
            return runCatching {
                if (getState.invoke(manager) !== allApps) return@runCatching 2
                val resumed = ModernReflect.callMethod(activity, "isResumed") as? Boolean
                val closing = appClosing?.invoke(null, activity) as? Boolean
                val animating = appAnimation?.invoke(null, activity) as? Boolean
                val gesture = recentsGesture?.invoke(ModernReflect.callMethod(activity, "getOverviewPanel")) as? Boolean
                val blockers = (if (resumed != true) 4 else 0) or (if (closing == true) 8 else 0) or
                    (if (animating == true) 16 else 0) or (if (gesture == true) 32 else 0)
                if (blockers != 0) blockers else if (ModernReflect.callMethod(manager, "isInTransition") == false) 0 else 64
            }.getOrElse {
                if (!touchQueryWarningShown) {
                    touchQueryWarningShown = true
                    HookLog.w(TAG, "Shelf animation completion query unavailable", it)
                }
                128
            }
        }

        fun prepareStandardCategories(results: Any) {
            val appState = requireNotNull(ModernReflect.getObjectField(results, "mApp"))
            val context = requireNotNull(ModernReflect.callMethod(appState, "getContext"))
            val appList = requireNotNull(ModernReflect.getObjectField(results, "mBgAllAppsList"))
            val installed = ModernReflect.getObjectField(appList, "data") as ArrayList<*>
            val loader = results.javaClass.classLoader
            val categoryMove = ModernReflect.findClass("com.android.launcher3.allapps.categoryfolder.CategoryMoveHelper", loader)
            ModernReflect.callStaticMethod(categoryMove, "loadCategoryMapFromDatabase", context, false)
            val legacyAssets = ModernReflect.findClassIfExists("s2.l", loader)
            if (legacyAssets != null) {
                ModernReflect.callMethod(ModernReflect.callStaticMethod(legacyAssets, "q", context), "z", installed)
            } else {
                val assets = LauncherDynamicTargets.assets(loader)
                val instance = assets.declaredMethods.single { Modifier.isStatic(it.modifiers) &&
                    it.returnType == assets && it.parameterTypes.contentEquals(arrayOf(Context::class.java)) }
                LauncherDynamicTargets.updateAssets(loader).invoke(instance.invoke(null, context), installed)
            }
            HookLog.d(TAG, "Standard loader prepared: apps=${installed.size}")
            val palette = ModernReflect.findClass("com.android.launcher3.allapps.colorfilter.DrawerIconPalette", loader)
            val executor = LauncherDynamicTargets.executor(loader).get(null) as Executor
            pendingPaletteJobs.incrementAndGet()
            try {
                executor.execute {
                    try {
                        if (HotReloadLifecycle.isRetiring) return@execute
                        runCatching {
                            ModernReflect.callStaticMethod(palette, "parseAllColorDatas")
                            HookLog.d(TAG, "Standard palette ready=${ModernReflect.callStaticMethod(palette, "loadFinished")}")
                        }.onFailure { HookLog.w(TAG, "Failed to parse standard-mode icon colors", it) }
                    } finally { pendingPaletteJobs.decrementAndGet() }
                }
            } catch (error: Throwable) {
                pendingPaletteJobs.decrementAndGet()
                throw error
            }
        }

        fun topView(activity: Activity): Any? = topView.invoke(null, activity)
        fun state(name: String): Any = state.getDeclaredField(name).get(null)!!
        fun supportsMode(): Boolean {
            val instance = mode.instance.invoke(null)
            return LauncherCategoryPageRules.supportsMode(
                mode.standard.invoke(instance) == true,
                mode.drawer.invoke(instance) == true,
            )
        }

    }

    private class Session(private val activity: Activity, private val api: NativeApi) {
        val manager = requireNotNull(ModernReflect.callMethod(activity, "getStateManager"))
        private val workspace = ModernReflect.callMethod(activity, "getWorkspace") as ViewGroup
        private val drawer = ModernReflect.callMethod(activity, "getAppsView") as ViewGroup
        private val drawerController = requireNotNull(ModernReflect.callMethod(activity, "getAllAppsController"))
        private val desktopTouchSetter = runCatching {
            ModernReflect.findMethodExact(activity.javaClass, "setTouchInProgress", arrayOf(Boolean::class.javaPrimitiveType!!))
        }.getOrNull()
        private val debugSession = ShelfDebugCapture.nextIdentity()
        private var debugTransaction = 0L
        private fun debug(event: ShelfDebugJournal.Event, value: Long = 0, aux: Long = 0, flags: Int = 0) {
            ShelfDebugCapture.record(event, debugSession, debugTransaction, value, aux, flags)
        }

        fun debugSnapshot() {
            if (!ShelfDebugCapture.isRecording()) return
            val state = api.getState.invoke(manager)
            debug(ShelfDebugJournal.Event.SNAPSHOT, nativeStateCode(state),
                flags = (if (hasActivePanel) 1 else 0) or (if (openedFromEdge) 2 else 0) or
                    (if (ownsGesture) 4 else 0) or (if (appReturn.current != null) 8 else 0))
            runCatching { panel?.debugSnapshot(debugSession, debugTransaction) }
        }

        private fun nativeStateCode(state: Any?): Long = when {
            state === normal -> 1L
            state === allApps -> 2L
            state === overview -> 3L
            else -> 0L
        }

        private var panel: LauncherCategoryPanel? = null
        private var preparingPanel = false
        private var retryPrepareAfter = 0L
        private var disposed = false

        fun schedulePanelPreparation() {
            if (disposed || panel != null || preparingPanel || SystemClock.uptimeMillis() < retryPrepareAfter) return
            preparingPanel = true
            if (!workspace.post {
                    android.os.Looper.myQueue().addIdleHandler {
                        try {
                            if (!disposed && !activity.isDestroyed && workspace.isAttachedToWindow &&
                                activity.hasWindowFocus() && api.getState.invoke(manager) === normal &&
                                direction == null && api.supportsMode() && FeatureConfig.enabled
                            ) {
                                val prepared = LauncherCategoryPanel(activity, manager, drawer, drawerController, api.creatingPanel,
                                    { api.panelStores[it] = true }, { api.panelStores.remove(it) }, api.panelModeScope)
                                shelfTrace("Shelf.prepareIdle") { prepared.prepare() }
                                if (disposed) prepared.dispose() else panel = prepared
                            }
                        } catch (error: Throwable) {
                            retryPrepareAfter = SystemClock.uptimeMillis() + 1_000L
                            HookLog.w(TAG, "Category panel preparation failed; leaving native input in control", error)
                        } finally { preparingPanel = false }
                        false
                    }
                }) preparingPanel = false
        }
        private val apps: ViewGroup get() = panel?.takeIf { it.active }?.apps ?: drawer
        private val controller: Any get() = panel?.takeIf { it.active }?.controller ?: drawerController
        private val hotseat = ModernReflect.callMethod(activity, "getHotseat") as View
        private val indicator = ModernReflect.callMethod(workspace, "getPageIndicator") as? View
        private val normal = api.state("NORMAL")
        private val allApps = api.state("ALL_APPS")
        private val overview = api.state("OVERVIEW")
        private val hostCommit = ShelfHostCommit<Any>()

        private fun commitDestination(destination: Any): Boolean {
            val wasChanging = changingState
            changingState = true
            try {
                debug(ShelfDebugJournal.Event.NATIVE_COMMIT_BEGIN, nativeStateCode(destination))
                val started = if (ShelfDebugCapture.isRecording()) SystemClock.elapsedRealtimeNanos() else 0L
                val result = shelfTrace("Shelf.nativeCommit") {
                    hostCommit.to(destination, { requireNotNull(api.getState.invoke(manager)) }) { target ->
                        if (target === allApps) api.panelModeScope.withDrawer { api.goToState.invoke(manager, target, false) }
                        else api.goToState.invoke(manager, target, false)
                    }
                }
                debug(ShelfDebugJournal.Event.NATIVE_COMMIT_END, nativeStateCode(destination),
                    if (started == 0L) 0 else (SystemClock.elapsedRealtimeNanos() - started) / 1_000L,
                    if (result) 1 else 0)
                return result
            } catch (error: Throwable) {
                debug(ShelfDebugJournal.Event.HOST_ERROR, 1)
                throw error
            } finally { changingState = wasChanging }
        }
        private val configuration = ViewConfiguration.get(activity)
        private val interpolator = ModernReflect.callMethod(workspace, "getMDefaultInterpolator") as TimeInterpolator
        private val slop = configuration.scaledTouchSlop.toFloat()
        private val flingThreshold = runCatching {
            (ModernReflect.getObjectField(workspace, "mFlingThresholdVelocity") as Int).toFloat()
        }.getOrDefault(configuration.scaledMinimumFlingVelocity.toFloat())
        private var candidate: Direction? = null
        private var direction: Direction? = null
        private var downX = 0f
        private var downY = 0f
        private var pointer = -1
        private var tracker: VelocityTracker? = null
        private var animator: ValueAnimator? = null
        private var snapshots = emptyList<ViewState>()
        private var normalSurfaces = emptyList<ViewState>()
        private var openedFromEdge = false
        private var fraction = 0f
        private var viewport = 0f
        private var changingState = false
        private var discardUntilUp = false
        private var entryPage = -1
        private var startingFraction = 0f
        private var verticalExit = false
        private var waitingForEdge = false
        private var settlingComplete = false
        private var categoryDragging = false
        private var enforcingPanel = false
        private var releasingNativeExit = false
        var isPreparingNativeBackdrop = false
            private set

        fun hideNativeDrawer() { panel?.hideNativeDrawer() }

        data class LaunchSource(val icon: View, val identity: LauncherCategoryPanel.AppIdentity?, val folder: ViewGroup?, val card: View?)

        private val appReturn = ShelfReturnSession<LaunchSource>()
        private var launchCallDepth = 0
        private val lifecycleHandler = android.os.Handler(android.os.Looper.getMainLooper())
        private var launchExpiry: Runnable? = null
        private var returnPoll: Runnable? = null

        private var transitionApps: ViewGroup? = null
        private var transitionContent: View? = null
        private var transitionTranslate: View? = null
        private var appsBaselineX = 0f
        val hasCancelledNativeStream: Boolean get() = direction != null || discardUntilUp ||
            folderBottomGesture.claimed || panel?.ownsPullGesture == true
        val ownsGesture: Boolean get() = hasCancelledNativeStream || animator != null
        val canReload: Boolean get() = !ownsGesture && tracker == null && !categoryDragging &&
            !preparingPanel && appReturn.current == null && !changingState && !hasActivePanel
        val hasActivePanel: Boolean get() = panel?.active == true

        val shouldHoldPanelOnReturn: Boolean
            get() = FeatureConfig.enabled && hasActivePanel && openedFromEdge && direction == null &&
                !changingState && !releasingNativeExit && appReturn.retainsPanel

        fun shouldForceAllAppsDestination(targetState: Any?): Boolean =
            targetState === normal && shouldHoldPanelOnReturn

        /**
         * Keeps the standalone category panel 100% opaque at `translationX = 0f` and
         * parks the underlying `workspace`, `hotseat`, and `indicator` off-screen /
         * invisible so the home screen NEVER bleeds through behind the search bar
         * during app close transitions (fixes Screenshots 2435 & 2436).
         */
        fun enforcePanelAndHideWorkspace() {
            if (enforcingPanel || !hasActivePanel || !openedFromEdge || direction == Direction.Exit) return
            enforcingPanel = true
            try {
                val w = workspace.width.toFloat().takeIf { it > 0f } ?: viewport.takeIf { it > 0f } ?: 1080f
                normalSurfaces.forEach { it.park(-w * horizontalSign()) }
                panel?.reconcileOwner()
            } finally {
                enforcingPanel = false
            }
        }

        fun onLauncherPaused() {
            try {
                val active = direction
                if (active != null) {
                    val running = animator
                    animator = null
                    running?.removeAllListeners()
                    running?.removeAllUpdateListeners()
                    running?.cancel()
                    finish(active, running != null && settlingComplete)
                }
            } catch (error: Throwable) {
                runCatching { abort(closeLibrary = true) }
                HookLog.w(TAG, "Shelf pause could not settle edge gesture", error)
            } finally {
                appReturn.pause()
                debug(ShelfDebugJournal.Event.LAUNCH_PAUSED, if (appReturn.current == null) 0 else 1)
                launchExpiry?.let(lifecycleHandler::removeCallbacks)
                launchExpiry = null
                returnPoll?.let(lifecycleHandler::removeCallbacks)
                returnPoll = null
            }
        }

        fun onActivityPreResume() {
            if (shouldHoldPanelOnReturn) prepareIconReturn()
        }

        fun onActivityPostResume() {
            val launch = appReturn.returning() ?: return
            if (!hasActivePanel || !openedFromEdge) return
            debug(ShelfDebugJournal.Event.RETURN_RESUMED)
            shelfTrace("Shelf.returnResume") {
                if (restoreReturnDestination(launch)) scheduleReturnCompletion(launch)
            }
        }

        private fun restoreReturnDestination(launch: ShelfReturnSession.Launch<LaunchSource>): Boolean {
            if (api.getState.invoke(manager) === allApps) return true
            if (launch.takeRecovery() && commitDestination(allApps)) {
                enforcePanelAndHideWorkspace()
                return true
            }
            HookLog.w(TAG, "Shelf return could not commit native state; releasing owner")
            clearAppReturn(launch)
            releaseForNativeExit(normal, late = true)
            return false
        }

        private fun scheduleReturnCompletion(launch: ShelfReturnSession.Launch<LaunchSource>) {
            returnPoll?.let(lifecycleHandler::removeCallbacks)
            val started = SystemClock.uptimeMillis()
            var idleFrames = 0
            var lastBlockers = -1
            val poll = object : Runnable {
                override fun run() {
                    if (appReturn.current !== launch) return
                    val elapsed = SystemClock.uptimeMillis() - started
                    val blockers = api.inputBlockers(activity, manager, allApps)
                    if (lastBlockers != blockers) {
                        lastBlockers = blockers
                        debug(ShelfDebugJournal.Event.RETURN_PROBE, blockers.toLong(), elapsed)
                    }
                    idleFrames = if (blockers == 0) idleFrames + 1 else 0
                    if (elapsed >= 2_000L || elapsed >= 160L && idleFrames >= 3) {
                        debug(if (idleFrames < 3) ShelfDebugJournal.Event.RETURN_TIMEOUT else ShelfDebugJournal.Event.RETURN_FINISHED, elapsed, idleFrames.toLong())
                        if (idleFrames < 3) HookLog.w(TAG, "Shelf return completion timed out")
                        clearAppReturn(launch)
                    } else lifecycleHandler.postDelayed(this, 32L)
                }
            }
            returnPoll = poll
            lifecycleHandler.postDelayed(poll, 32L)
        }

        fun shouldBlockNativeFolderClose(): Boolean =
            appReturn.current?.source?.folder?.let(::shouldKeepExpandedFolder) == true

        fun handle(event: MotionEvent, cancelOriginal: () -> Unit): Boolean {
            val newStream = event.actionMasked == MotionEvent.ACTION_DOWN
            val terminal = event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL
            if (folderBottomGesture.claimed || panel?.ownsPullGesture == true) {
                if (terminal || newStream) {
                    folderBottomGesture.end()
                    panel?.finishPullGesture()
                }
                if (!newStream) return true
            }
            if (newStream) discardUntilUp = false
            if (discardUntilUp) {
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    discardUntilUp = false
                }
                return true
            }
            if (animator != null) {
                val pending = direction
                if (event.actionMasked == MotionEvent.ACTION_DOWN && pending != null &&
                    LauncherCategoryPageRules.handOffDesktopTouch(pending, settlingComplete)
                ) {
                    animator?.end()
                } else {
                    if (event.actionMasked != MotionEvent.ACTION_DOWN) return true
                    val running = animator
                    animator = null
                    running?.removeAllListeners()
                    running?.removeAllUpdateListeners()
                    running?.cancel()
                    startingFraction = fraction
                    downX = event.rawX
                    downY = event.rawY
                    releaseTracker()
                    pointer = event.getPointerId(0)
                    tracker = VelocityTracker.obtain().apply { addMovement(event) }
                    return true
                }
            }
            if (categoryDragging && direction == null) {
                candidate = null
                releaseTracker()
                return false
            }
            if (newStream) verticalExit = isHomeGestureStart(event)
            // Pull-down-to-search on the App Library main category page:
            if (direction == null && panel?.handlePullToSearchTouch(event,
                    newStream && hasActivePanel && openedFromEdge && !shouldHoldPanelOnReturn && api.getState.invoke(manager) === allApps &&
                        showingCategoryTab() && api.topView(activity) == null && !verticalExit,
                    cancelOriginal) == true
            ) {
                candidate = null
                releaseTracker()
                return true
            }
            // Bottom-bar upward swipe while a subfolder is open -> zoom-close subfolder back to category card!
            if (direction == null && handleBottomBarSwipeForOpenSubFolder(event, cancelOriginal)) {
                candidate = null
                releaseTracker()
                return true
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    releaseTracker()
                    startingFraction = 0f
                    candidate = candidateAt(event)
                    if (verticalExit) candidate = Direction.Exit
                    if (!hasActivePanel) schedulePanelPreparation()
                    waitingForEdge = candidate == Direction.Enter && !atEntryEdge()
                    if (candidate != null) {
                        downX = event.rawX
                        downY = event.rawY
                        pointer = event.getPointerId(0)
                        tracker = VelocityTracker.obtain().apply { addMovement(event) }
                    }
                    return false
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    candidate = null
                    releaseTracker()
                    if (direction != null) {
                        settle(false, 0f)
                        discardUntilUp = true
                        return true
                    }
                    return false
                }
            }
            tracker?.addMovement(event)
            val dx = if (verticalExit) downY - event.rawY else (event.rawX - downX) * horizontalSign()
            val dy = if (verticalExit) event.rawX - downX else event.rawY - downY
            if ((event.actionMasked == MotionEvent.ACTION_MOVE || event.actionMasked == MotionEvent.ACTION_UP) && direction == null) {
                val pending = candidate ?: return false
                if (abs(dy) > slop * 1.5f && abs(dy) >= abs(dx) ||
                    LauncherCategoryPageRules.forwardDistance(dx, pending) < -slop * 1.5f
                ) {
                    candidate = null
                    releaseTracker()
                    return false
                }
                if (waitingForEdge) {
                    if (atEntryEdge() && event.actionMasked == MotionEvent.ACTION_MOVE) {
                        waitingForEdge = false
                        downX = event.rawX
                        downY = event.rawY
                        releaseTracker()
                        pointer = event.getPointerId(0)
                        tracker = VelocityTracker.obtain().apply { addMovement(event) }
                    }
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        candidate = null
                        releaseTracker()
                    }
                    return false
                }
                if (!LauncherCategoryPageRules.canStart(dx, dy, pending, slop)) {
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        candidate = null
                        releaseTracker()
                    }
                    return false
                }
                if (!canBegin(pending)) {
                    debug(ShelfDebugJournal.Event.INPUT_DECLINED, if (pending == Direction.Enter) 1 else 2)
                    candidate = null
                    releaseTracker()
                    return false
                }
                direction = pending
                debugTransaction = ShelfDebugCapture.nextIdentity()
                debug(ShelfDebugJournal.Event.INPUT_CLAIMED, if (pending == Direction.Enter) 1 else 2)
                cancelOriginal()
                debug(ShelfDebugJournal.Event.INPUT_CANCELLED)
                if (direction !== pending) {
                    discardUntilUp = true
                    return true
                }
                begin(pending)
                if (direction !== pending) return true
            }
            val active = direction ?: run {
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    candidate = null
                    releaseTracker()
                }
                return false
            }
            val effectiveDx = LauncherCategoryPageRules.continuedDelta(dx, startingFraction, viewport, active)
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> render(LauncherCategoryPageRules.progress(effectiveDx, viewport, active))
                MotionEvent.ACTION_UP -> {
                    render(LauncherCategoryPageRules.progress(effectiveDx, viewport, active))
                    tracker?.computeCurrentVelocity(1000, configuration.scaledMaximumFlingVelocity.toFloat())
                    val velocity = if (verticalExit) -(tracker?.getYVelocity(pointer) ?: 0f)
                        else (tracker?.getXVelocity(pointer) ?: 0f) * horizontalSign()
                    settle(LauncherCategoryPageRules.shouldComplete(effectiveDx, viewport, velocity, active, flingThreshold), velocity)
                    releaseTracker()
                }
                MotionEvent.ACTION_CANCEL -> {
                    settle(false, 0f)
                    releaseTracker()
                }
            }
            return true
        }

        private fun isHomeGestureStart(event: MotionEvent): Boolean {
            if (!hasActivePanel || !openedFromEdge || api.getState.invoke(manager) !== allApps ||
                api.topView(activity) != null || isSearching() || !api.supportsMode() ||
                ModernReflect.callMethod(activity, "isAllAppsViewInSelectState") == true ||
                ModernReflect.callMethod(ModernReflect.callMethod(activity, "getDragController"), "isDragging") == true
            ) return false
            return inContentBottomBand(event, 48f)
        }

        private fun inContentBottomBand(event: MotionEvent, dp: Float): Boolean {
            val bounds = apps.screenVisibleRect() ?: return false
            val inset = ViewCompat.getRootWindowInsets(apps)?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
            val region = maxOf(inset, (dp * apps.resources.displayMetrics.density).toInt())
            return bounds.contains(event.rawX.toInt(), event.rawY.toInt()) && event.rawY >= bounds.bottom - region
        }

        fun isNativeDrawerView(view: View?): Boolean = view != null && view === drawer

        private fun horizontalSign(): Float = if (workspace.layoutDirection == View.LAYOUT_DIRECTION_RTL) -1f else 1f

        private fun atEntryEdge(): Boolean {
            if (entryPage < 0) return false
            val rtl = workspace.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val edge = ModernReflect.callMethod(workspace, "getScrollForPage", entryPage) as Int
            if (LauncherCategoryPageRules.isAtEntryEdge(workspace.scrollX, edge, slop.toInt(), rtl)) return true
            // Also check if workspace is already settled on entryPage with no page transition running:
            // after sitting idle, ColorOS workspace scrollX can have a residual offset, which previously
            // locked `waitingForEdge = true` and made the user's swipe bounce back several times!
            val currentPage = ModernReflect.callMethod(workspace, "getCurrentPage") as Int
            val nextPage = ModernReflect.callMethod(workspace, "getNextPage") as Int
            return currentPage == entryPage && nextPage == entryPage
        }

        private fun candidateAt(event: MotionEvent): Direction? {
            if (!api.supportsMode() || api.topView(activity) != null ||
                ModernReflect.callMethod(activity, "isWorkspaceLoading") == true ||
                ModernReflect.callMethod(activity, "isAllAppsViewInSelectState") == true ||
                ModernReflect.callMethod(ModernReflect.callMethod(activity, "getDragController"), "isDragging") == true
            ) return null
            val state = api.getState.invoke(manager)
            if (state === normal) {
                if (ModernReflect.callMethod(workspace, "isSwitchingState") == true) return null
                val page = ModernReflect.callMethod(workspace, "getCurrentPage") as Int
                val next = ModernReflect.callMethod(workspace, "getNextPage") as Int
                val count = ModernReflect.callMethod(workspace, "getPageCount") as Int
                val panels = ModernReflect.callMethod(workspace, "getPanelCount") as Int
                val rtl = workspace.layoutDirection == View.LAYOUT_DIRECTION_RTL
                entryPage = LauncherCategoryPageRules.entryPage(page, next, count, panels, rtl)
                if (entryPage < 0 ||
                    (ModernReflect.callMethod(workspace, "getScreenIdForPageIndex", entryPage) as Int) < 0 ||
                    !workspace.contains(event) || nestedTouchTarget(workspace, event, skipPager = false)
                ) return null
                if (panel?.readyForEntry != true) {
                    debug(ShelfDebugJournal.Event.ENTRY_NOT_READY, if (panel == null) 0 else 1)
                    panel?.retryWarmupIfNeeded()
                    return null
                }
                return Direction.Enter
            }
            if (state === allApps && openedFromEdge && !isSearching() &&
                showingCategoryTab()
            ) {
                val category = ModernReflect.callMethod(apps, "getCategoryRecyclerView") as? View ?: return null
                if (category.contains(event) && !nestedTouchTarget(category, event, skipPager = true)) return Direction.Exit
            }
            return null
        }

        private fun canBegin(pending: Direction): Boolean {
            if (categoryDragging || api.topView(activity) != null || !api.supportsMode() ||
                ModernReflect.callMethod(activity, "isAllAppsViewInSelectState") == true ||
                ModernReflect.callMethod(ModernReflect.callMethod(activity, "getDragController"), "isDragging") == true
            ) return false
            if (pending == Direction.Exit) return api.getState.invoke(manager) === allApps && openedFromEdge && !isSearching()
            val page = ModernReflect.callMethod(workspace, "getCurrentPage") as Int
            val next = ModernReflect.callMethod(workspace, "getNextPage") as Int
            val count = ModernReflect.callMethod(workspace, "getPageCount") as Int
            val panels = ModernReflect.callMethod(workspace, "getPanelCount") as Int
            val rtl = workspace.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val canShowCategories = api.panelModeScope.withDrawer {
                runCatching { ModernReflect.callMethod(drawer, "needShowCategoryTab") == true }.getOrDefault(true)
            }
            return panel?.readyForEntry == true && api.getState.invoke(manager) === normal && atEntryEdge() &&
                LauncherCategoryPageRules.entryPage(page, next, count, panels, rtl) >= 0 &&
                canShowCategories
        }

        private fun begin(pending: Direction) = shelfTrace("Shelf.beginEdge") {
            debug(ShelfDebugJournal.Event.EDGE_BEGIN, if (pending == Direction.Enter) 1 else 2)
            viewport = workspace.width.toFloat().coerceAtLeast(1f)
            panel?.setEdgeInProgress(true)
            if (pending == Direction.Enter) {
                normalSurfaces = listOfNotNull(workspace, hotseat, indicator).map(::ViewState)
                if ((ModernReflect.callMethod(workspace, "getCurrentPage") as Int) != entryPage) {
                    shelfTrace("Shelf.snapEdge") { ModernReflect.callMethod(workspace, "snapToPageImmediately", entryPage) }
                }
                if (direction !== pending) return@shelfTrace
                val enteringPanel = panel ?: return@shelfTrace
                shelfTrace("Shelf.acquireOwner") { enteringPanel.activate() }
                debug(ShelfDebugJournal.Event.OWNER_ACQUIRED)
                if (direction !== pending) {
                    enteringPanel.deactivate()
                    return@shelfTrace
                }
            }
            if (direction !== pending) return@shelfTrace
            transitionApps = apps
            val content = ModernReflect.callMethod(controller, "getAllAppContent") as View
            transitionContent = content
            transitionTranslate = if (content.resourceName() == "b_level_apps_view_translate") content else nativeView("apps_view_translate") ?: content
            appsBaselineX = transitionApps!!.translationX
            snapshots = listOfNotNull(workspace, transitionApps, transitionContent, transitionTranslate, hotseat, indicator)
                .distinct().map(::ViewState)
            // Set the gesture's fixed geometry once. Host state changes only when the swipe settles.
            workspace.visibility = View.VISIBLE
            normalSurfaces.forEach { it.restoreGeometry() }
            transitionApps!!.apply { visibility = View.VISIBLE; alpha = 1f; translationY = 0f }
            transitionTranslate!!.apply { visibility = View.VISIBLE; alpha = 1f; translationY = 0f }
            transitionContent!!.apply { translationY = 0f; scaleX = 1f; scaleY = 1f }
            panel?.hideNativeDrawer()
            render(0f)
        }

        private fun render(progress: Float) = shelfTrace("Shelf.edgeFrame") {
            if (progress == fraction && progress != 0f) return@shelfTrace
            fraction = progress
            val active = direction ?: return@shelfTrace
            val open = if (active == Direction.Enter) progress else 1f - progress
            val width = viewport * horizontalSign()
            for (original in normalSurfaces) {
                original.view.translationX = original.x - width * open
                original.view.alpha = original.alpha * (1f - open)
            }
            transitionApps?.translationX = appsBaselineX + width * (1f - open)
        }

        private fun settle(complete: Boolean, velocity: Float) {
            val active = direction ?: return
            candidate = null
            settlingComplete = complete
            val target = if (complete) 1f else 0f
            val distance = viewport * abs(target - fraction)
            val nativeDuration = if (abs(velocity) >= flingThreshold) {
                ModernReflect.callMethod(workspace, "calculateScrollDuration", distance, velocity.toInt()) as Int
            } else runCatching { ModernReflect.getObjectField(workspace, "mPageSnapAnimationDuration") as Int }.getOrDefault(360)
            val animation = ValueAnimator.ofFloat(fraction, target)
            animation.duration = LauncherCategoryPageRules.settleDuration(nativeDuration)
            animation.interpolator = interpolator
            animation.addUpdateListener {
                runCatching { render(it.animatedValue as Float) }.onFailure { error ->
                    HookLog.w(TAG, "Category animation interrupted", error)
                    abort()
                }
            }
            animation.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animator !== animation) return
                    animator = null
                    runCatching { finish(active, complete) }.onFailure {
                        HookLog.w(TAG, "Failed to complete category transition", it)
                        abort(closeLibrary = true)
                    }
                }
            })
            animator = animation
            animation.start()
        }

        private fun finish(active: Direction, complete: Boolean) = shelfTrace("Shelf.commitEdge") {
            val showCategories = LauncherCategoryPageRules.showCategories(active, complete)
            changingState = true
            try {
                // An interrupted drag gives back its snapshot. At a committed endpoint, keep
                // the rendered position and let only the destination take ownership.
                if (!complete) restoreViews() else snapshots = emptyList()
                if (!showCategories) {
                    shelfTrace("Shelf.releaseOwner") { panel?.deactivate() }
                    debug(ShelfDebugJournal.Event.OWNER_RELEASED)
                    normalSurfaces.forEach { it.restore() }
                }
                check(commitDestination(if (showCategories) allApps else normal)) { "Native launcher rejected Shelf destination" }
                openedFromEdge = showCategories
                debug(ShelfDebugJournal.Event.EDGE_FINISHED, if (active == Direction.Enter) 1 else 2,
                    if (showCategories) 2 else 1, if (complete) 1 else 0)
                if (showCategories) enforcePanelAndHideWorkspace() else {
                    clearAppReturn()
                    releaseDesktopTouch()
                    normalSurfaces = emptyList()
                }
            } finally {
                direction = null
                startingFraction = 0f
                verticalExit = false
                waitingForEdge = false
                transitionApps = null
                transitionContent = null
                transitionTranslate = null
                changingState = false
                releaseTracker()
                panel?.setEdgeInProgress(false)
                if (ShelfDebugCapture.isRecording()) runCatching { debugSnapshot() }
            }
        }

        private val folderBottomGesture = ShelfVerticalGesture()
        private var bottomGestureFolder: ViewGroup? = null

        private fun handleBottomBarSwipeForOpenSubFolder(event: MotionEvent, cancelOriginal: () -> Unit): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    bottomGestureFolder = null
                    return folderBottomGesture.end()
                }
                MotionEvent.ACTION_POINTER_DOWN -> folderBottomGesture.anotherPointer()
                MotionEvent.ACTION_DOWN -> {
                    // A swipe starting inside the folder's own viewport remains its scroll gesture.
                    bottomGestureFolder = if (hasActivePanel && openedFromEdge && !shouldHoldPanelOnReturn &&
                        inContentBottomBand(event, 56f)) panel?.findOpenPanelFolder()?.takeUnless { it.contains(event) }
                    else null
                    folderBottomGesture.down(event.getPointerId(0), event.rawX, event.rawY, bottomGestureFolder != null)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!folderBottomGesture.tracking) return false
                    val folder = bottomGestureFolder ?: return false
                    if (folderBottomGesture.move(event.getPointerId(0), event.rawX, event.rawY, folder.isAttachedToWindow,
                            true, slop, slop * 1.15f) == ShelfVerticalGesture.Decision.Claim &&
                        panel?.findOpenPanelFolder() === folder
                    ) {
                        folderBottomGesture.claim()
                        cancelOriginal()
                        animateCloseSubFolderToGrid(folder, "content-edge")
                        return true
                    }
                }
            }
            return false
        }

        fun animateCloseSubFolderToGrid(folder: ViewGroup, source: String): Boolean {
            debug(ShelfDebugJournal.Event.FOLDER_CLOSE_REQUEST, when (source) {
                "back" -> 1; "home-intent" -> 2; "content-edge" -> 3; "closeQuitAllApp" -> 4; else -> 0
            })
            val accepted = panel?.animateCloseOpenSubFolder(folder) == true
            debug(ShelfDebugJournal.Event.FOLDER_CLOSE_RESULT, if (accepted) 1 else 0)
            if (accepted) HookLog.d(TAG, "Shelf folder close: source=$source")
            return accepted
        }

        fun handleBack(): Boolean {
            if (!openedFromEdge || ownsGesture || api.getState.invoke(manager) !== allApps) return false
            // If a subfolder is open in the App Library, back gesture should zoom-close the subfolder
            // back to the 2x2 category card (never waterfall-drop to blank blur)!
            val openFolder = panel?.findOpenPanelFolder()
            if (openFolder != null) {
                clearAppReturn()
                return animateCloseSubFolderToGrid(openFolder, "back")
            }
            if (isSearching() || api.topView(activity) != null || !showingCategoryTab()) return false
            direction = Direction.Exit
            begin(Direction.Exit)
            settle(true, 0f)
            return true
        }

        fun handleForegroundHome(): Boolean {
            debug(ShelfDebugJournal.Event.HOME_OBSERVED, flags = (if (openedFromEdge) 1 else 0) or
                (if (appReturn.current != null) 2 else 0) or (if (ownsGesture) 4 else 0))
            if (!openedFromEdge || ownsGesture || changingState || appReturn.current != null ||
                !activity.hasWindowFocus() || api.getState.invoke(manager) !== allApps
            ) return false
            val folder = panel?.findOpenPanelFolder() ?: return false
            return animateCloseSubFolderToGrid(folder, "home-intent")
        }

        private fun recordOemCaller(event: ShelfDebugJournal.Event) {
            if (!ShelfDebugCapture.isRecording()) return
            // Fingerprints correlate OEM callers; do not export stack traces, app names or paths.
            val owners = Throwable().stackTrace.asSequence().filter {
                it.className.startsWith("com.android.launcher3.") || it.className.startsWith("com.android.quickstep.")
            }.take(12).toList()
            fun StackTraceElement.fingerprint() = (31L * className.hashCode() + methodName.hashCode())
            debug(event, owners.getOrNull(1)?.fingerprint() ?: 0L, owners.getOrNull(2)?.fingerprint() ?: 0L, owners.size)
        }

        fun recordFolderExitOrigin() = recordOemCaller(ShelfDebugJournal.Event.FOLDER_EXIT_CALLER)

        fun releaseForNativeExit(state: Any?, late: Boolean = false) {
            if ((state !== normal && state !== overview) || changingState || releasingNativeExit ||
                !hasActivePanel || state === normal && shouldHoldPanelOnReturn
            ) return
            releasingNativeExit = true
            debug(ShelfDebugJournal.Event.NATIVE_EXIT, nativeStateCode(state), flags = if (late) 1 else 0)
            recordOemCaller(ShelfDebugJournal.Event.NATIVE_EXIT_CALLER)
            try {
                val surfaceBaseline = normalSurfaces
                if (late) normalSurfaces = emptyList()
                abort(restoreState = false, closeLibrary = true)
                if (late) surfaceBaseline.forEach { it.releaseParkingIfUnchanged() }
            } finally { releasingNativeExit = false }
        }

        fun onNativeStateChange(state: Any?) {
            debug(ShelfDebugJournal.Event.NATIVE_STATE_START, nativeStateCode(state), flags = if (changingState) 1 else 0)
            if (changingState || releasingNativeExit) return
            releaseForNativeExit(state)
            if (state === allApps && hasActivePanel) enforcePanelAndHideWorkspace()
            if (direction != null && !appReturn.retainsPanel) abort(restoreState = false)
        }

        fun onNativeStateComplete(state: Any?) {
            debug(ShelfDebugJournal.Event.NATIVE_STATE_END, nativeStateCode(state), flags = if (changingState) 1 else 0)
            if (changingState || releasingNativeExit) return
            if (state === allApps && hasActivePanel && openedFromEdge) {
                enforcePanelAndHideWorkspace()
            } else if (state === normal && shouldHoldPanelOnReturn) {
                appReturn.returning()?.let { restoreReturnDestination(it) }
            } else releaseForNativeExit(state, late = true)
        }

        fun ownsLaunchSource(view: View?): Boolean = view != null && hasActivePanel && openedFromEdge &&
            direction == null && (isPanelView(view) || panelFolderFor(view) != null)

        fun beginPanelLaunch(view: View): ShelfReturnSession.Launch<LaunchSource>? {
            val previous = appReturn.current
            if (previous != null && previous.phase != ShelfReturnSession.Phase.Returning) return null
            val folder = panelFolderFor(view)
            val source = LaunchSource(view, panel?.appIdentity(view.tag), folder, panel?.resolveOuterFolderIcon(folder, view))
            if (previous != null) clearAppReturn(previous, flushStore = false)
            val launch = appReturn.begin(source, SystemClock.elapsedRealtime(), folder != null) ?: return null
            debugTransaction = ShelfDebugCapture.nextIdentity()
            debug(ShelfDebugJournal.Event.LAUNCH_BEGIN, if (folder == null) 0 else 1)
            panel?.inAppReturnTransition = true
            launchExpiry = Runnable {
                if (launch.phase == ShelfReturnSession.Phase.Pending || launch.phase == ShelfReturnSession.Phase.Launched) {
                    clearAppReturn(launch)
                }
            }.also { lifecycleHandler.postDelayed(it, 1_200L) }
            recordIconGeometry("launch", view)
            return launch
        }

        fun startPanelActivity(view: View, returnType: Class<*>, proceed: () -> Any?): Any? {
            if (launchCallDepth != 0) return proceed()
            val launch = runCatching { beginPanelLaunch(view) }
                .onFailure { HookLog.w(TAG, "Could not capture Shelf launch", it) }.getOrNull()
                ?: appReturn.current?.takeIf { it.source.icon === view }
            launchCallDepth++
            try {
                val result = proceed()
                debug(ShelfDebugJournal.Event.LAUNCH_RESULT,
                    if (returnType == Void.TYPE) 0 else if (result == null || result == false) 2 else 1)
                if (launch != null && returnType != Void.TYPE) {
                    if (result == null || result == false) clearAppReturn(launch) else appReturn.confirm(launch)
                }
                return result
            } catch (error: Throwable) {
                cancelPanelLaunch(launch)
                throw error
            } finally { launchCallDepth-- }
        }

        fun cancelPanelLaunch(launch: ShelfReturnSession.Launch<LaunchSource>?) {
            if (launch != null) clearAppReturn(launch)
        }

        private fun clearAppReturn(launch: ShelfReturnSession.Launch<LaunchSource>? = appReturn.current, flushStore: Boolean = true) {
            if (!appReturn.clear(launch)) return
            launchExpiry?.let(lifecycleHandler::removeCallbacks)
            launchExpiry = null
            returnPoll?.let(lifecycleHandler::removeCallbacks)
            returnPoll = null
            if (flushStore) panel?.finishAppReturn()
        }

        fun shouldReturnToPanel(state: Any?): Boolean = shouldForceAllAppsDestination(state)

        fun shouldKeepExpandedFolder(folder: ViewGroup): Boolean {
            val launch = appReturn.current ?: return false
            return launch.source.folder === folder && folder.isAttachedToWindow &&
                launch.folderTarget != ShelfReturnSession.FolderTarget.Grid
        }

        private fun panelFolderFor(view: View?): ViewGroup? {
            var current = view
            while (current != null) {
                if (current is ViewGroup && current.javaClass.name == "com.android.launcher3.allapps.categoryfolder.CategoryFolder" &&
                    isPanelFolder(current)
                ) return current
                current = current.parent as? View
            }
            return null
        }

        fun isInvokingZoomClose(folder: ViewGroup): Boolean = panel?.isInvokingZoomClose(folder) == true
        fun isPanelFolder(folder: ViewGroup): Boolean = panel?.ownsFolder(folder) == true
        fun folderAnimationNodes(folder: ViewGroup): List<View> = panel?.folderAnimationNodes(folder).orEmpty()

        fun releaseClosedFolder(folder: ViewGroup, nodes: List<View>) {
            panel?.releaseClosedFolder(folder, nodes)
            debug(ShelfDebugJournal.Event.FOLDER_CLOSE_COMPLETE, nodes.size.toLong())
            if (ShelfDebugCapture.isRecording()) runCatching { debugSnapshot() }
        }

        fun recordReturnMatchEntry() = debug(ShelfDebugJournal.Event.RETURN_MATCH_ENTRY,
            flags = if (shouldHoldPanelOnReturn) 1 else 0)

        fun recordReturnMatchSkipped() = debug(ShelfDebugJournal.Event.RETURN_MATCH_SKIPPED)

        fun resolveAppCloseReturnTarget(nativeMatch: View?): View? {
            val target = findAppCloseReturnTarget(nativeMatch)
            debug(ShelfDebugJournal.Event.RETURN_TARGET, if (target == null) 0 else 1,
                flags = if (nativeMatch === target && target != null) 1 else 0)
            return target
        }

        private fun findAppCloseReturnTarget(nativeMatch: View?): View? {
            val launch = appReturn.current ?: return null
            val source = launch.source
            val folder = source.folder
            val ownerPanel = panel ?: return null
            val exactCandidates = listOfNotNull(source.icon, nativeMatch)
            if (launch.folderTarget == ShelfReturnSession.FolderTarget.Expanded && folder != null) {
                exactCandidates.firstOrNull {
                    panelFolderFor(it) === folder && ownerPanel.isValidAppTarget(it, source.identity)
                }?.let { return it }
            }
            return exactCandidates.firstOrNull { isPanelView(it) && ownerPanel.isValidAppTarget(it, source.identity) }
                ?: ownerPanel.resolveBoundGridTarget(source.card, source.identity)
        }

        fun syncStore(source: Any) { panel?.onStoreChanged(source) }
        fun isPanelStore(value: Any?): Boolean = panel?.ownsStore(value) == true
        fun onCategoryDragChanged(dragging: Boolean) {
            categoryDragging = dragging
            if (dragging) {
                candidate = null
                releaseTracker()
            }
        }
        fun saveCategoryOrder(items: List<*>) { panel?.saveCategoryOrder(items) }
        fun commitCategoryOrder() { panel?.commitCategoryOrder() }
        fun restoreCategoryOrder(items: Any?) { panel?.restoreCategoryOrder(items) }
        fun requestPanelLayout() { panel?.requestLayoutReconcile() }
        fun onNativePadding(view: View) { panel?.onNativePadding(view) }
        fun isActivePanelView(view: View): Boolean = hasActivePanel && isPanelView(view)

        fun prepareIconReturn(): Boolean = shelfTrace("Shelf.returnPrepare") {
            if (!shouldHoldPanelOnReturn) return@shelfTrace false
            val launch = appReturn.returning() ?: return@shelfTrace false
            if (launch.folderTarget != null) return@shelfTrace true
            val folder = launch.source.folder
            val target = launch.freezeTarget(SystemClock.elapsedRealtime(), FeatureConfig.currentFolderThresholdMs(),
                folder?.isAttachedToWindow == true && panel?.findOpenPanelFolder() === folder)
            debug(ShelfDebugJournal.Event.RETURN_PREPARED,
                if (target == ShelfReturnSession.FolderTarget.Expanded) 1 else 0,
                SystemClock.elapsedRealtime() - launch.startedAtMs)
            if (target == ShelfReturnSession.FolderTarget.Grid && folder?.parent != null) {
                shelfTrace("Shelf.returnCloseExpiredFolder") { panel?.closeFolderImmediatelyForExpiredReturn(folder) }
            }
            isPreparingNativeBackdrop = true
            try { shelfTrace("Shelf.returnBackdrop") { panel?.prepareNativeBackdrop() } }
            finally { isPreparingNativeBackdrop = false }
            panel?.lockPanelSurfaceVisible(keepExpandedFolder = folder?.takeIf { target == ShelfReturnSession.FolderTarget.Expanded })
            enforcePanelAndHideWorkspace()
            true
        }

        fun syncSearchBackground(view: View, bounds: Rect) {
            val row = ModernReflect.callMethod(panel?.apps, "getSearchView") as? View ?: return
            api.withSearchRow(row) { panel?.syncSearchBackground(view, bounds) }
        }
        fun recordIconGeometry(event: String, view: View?) {
            if (!android.os.Trace.isEnabled()) return
            if (view == null) { HookLog.d(TAG, "Category icon $event: target=false"); return }
            val location = IntArray(2)
            view.getLocationOnScreen(location)
            val ancestors = mutableListOf<String>()
            var parent = view.parent as? View
            while (parent != null && isPanelView(parent)) {
                ancestors.add("${parent.resourceName()}:y=${parent.translationY},s=${parent.scaleY},a=${parent.alpha}")
                parent = parent.parent as? View
            }
            HookLog.d(TAG, "Category icon $event: panel=${isPanelView(view)}, folder=${panelFolderFor(view) != null}, x=${location[0]}, y=${location[1]}, parents=$ancestors")
        }
        fun remapHandlers(handlers: Any?): Any? = panel?.remapHandlers(handlers) ?: handlers
        fun shouldRetainPanelState(): Boolean = hasActivePanel && (api.getState.invoke(manager) === allApps || shouldHoldPanelOnReturn)
        fun isPanelDestination(state: Any?): Boolean = hasActivePanel && (state === allApps || shouldForceAllAppsDestination(state))
        fun isPanelController(value: Any?): Boolean = hasActivePanel && panel?.controller === value
        fun isNativeDrawerController(value: Any?): Boolean = hasActivePanel && drawerController === value
        fun isPanelView(view: View): Boolean {
            val root = panel?.root ?: return false
            var current: View? = view
            while (current != null && current !== root) current = current.parent as? View
            return current === root
        }

        fun dispose(restoreState: Boolean = true) {
            debug(ShelfDebugJournal.Event.SESSION_DISPOSED)
            disposed = true
            try { abort(restoreState, closeLibrary = true) }
            finally {
                try { clearAppReturn() }
                finally {
                    val old = panel
                    panel = null
                    old?.dispose()
                }
            }
        }

        fun abort(restoreState: Boolean = true, closeLibrary: Boolean = false) {
            debug(ShelfDebugJournal.Event.EDGE_ABORTED, flags = (if (restoreState) 1 else 0) or (if (closeLibrary) 2 else 0))
            candidate = null
            releaseTracker()
            val active = direction
            val running = animator
            animator = null
            running?.removeAllListeners()
            running?.removeAllUpdateListeners()
            running?.cancel()
            restoreViews()
            changingState = true
            try {
                if (restoreState && (active != null || closeLibrary && (openedFromEdge || hasActivePanel))) {
                    val restoreDesktop = active == Direction.Enter || closeLibrary
                    if (restoreDesktop) {
                        panel?.deactivate()
                        normalSurfaces.forEach { it.restoreOwnedProperties() }
                        commitDestination(normal)
                    } else {
                        commitDestination(allApps)
                    }
                }
                if (active == Direction.Enter || closeLibrary) {
                    panel?.deactivate()
                    normalSurfaces.forEach { it.restoreOwnedProperties() }
                    if (restoreState) releaseDesktopTouch()
                    normalSurfaces = emptyList()
                    openedFromEdge = false
                    clearAppReturn()
                }
            } finally {
                if (active != null) discardUntilUp = true
                direction = null
                startingFraction = 0f
                verticalExit = false
                waitingForEdge = false
                categoryDragging = false
                transitionApps = null
                transitionContent = null
                transitionTranslate = null
                changingState = false
                panel?.setEdgeInProgress(false)
            }
        }

        private fun restoreViews() {
            snapshots.forEach { it.restore() }
            snapshots = emptyList()
        }

        private fun releaseTracker() {
            tracker?.recycle()
            tracker = null
            pointer = -1
        }

        private fun releaseDesktopTouch() {
            ModernReflect.callMethod(workspace, "resetTouchState")
            workspace.requestDisallowInterceptTouchEvent(false)
            desktopTouchSetter?.invoke(activity, false)
        }

        private fun isSearching(): Boolean = ModernReflect.callMethod(apps, "hasEnterSearchMode") == true

        private fun showingCategoryTab() = ModernReflect.callMethod(apps, "needShowCategoryTab") == true &&
            ModernReflect.callMethod(apps, "isPersonalTab") == false

        private fun nativeView(name: String): View? {
            val id = apps.resources.getIdentifier(name, "id", "com.android.launcher")
            return if (id == 0) null else apps.findViewById(id)
        }
    }

    private class ViewState(val view: View) {
        val x = view.translationX
        private val y = view.translationY
        val alpha = view.alpha
        private val scaleX = view.scaleX
        private val scaleY = view.scaleY
        private val visibility = view.visibility

        private var parkedX: Float? = null

        fun park(targetX: Float) {
            parkedX = targetX
            view.translationX = targetX
            view.alpha = 0f
        }

        fun releaseParkingIfUnchanged() {
            val parked = parkedX ?: return
            if (view.translationX == parked) view.translationX = x
            if (view.alpha == 0f) view.alpha = alpha
            parkedX = null
        }

        fun restoreOwnedProperties() {
            view.translationX = x
            view.alpha = alpha
        }

        fun restoreGeometry() {
            view.translationY = y
            view.scaleX = scaleX
            view.scaleY = scaleY
        }

        fun restore() {
            restoreGeometry()
            view.translationX = x
            view.alpha = alpha
            view.visibility = visibility
        }
    }

    private fun View.resourceName(): String? = runCatching { resources.getResourceEntryName(id) }.getOrNull()

    private fun View.contains(event: MotionEvent): Boolean =
        screenVisibleRect()?.contains(event.rawX.toInt(), event.rawY.toInt()) == true

    private fun nestedTouchTarget(view: View, event: MotionEvent, skipPager: Boolean, root: Boolean = true): Boolean {
        if (!view.contains(event)) return false
        if (view is AppWidgetHostView) return true
        val containerPager = view.javaClass.name.endsWith("AllAppsPagedView")
        if (!root && (!skipPager || !containerPager) && (view.canScrollHorizontally(-1) || view.canScrollHorizontally(1))) return true
        if (view is ViewGroup) {
            for (index in view.childCount - 1 downTo 0) {
                val child = view.getChildAt(index)
                if (child.contains(event) && nestedTouchTarget(child, event, skipPager, root = false)) return true
            }
        }
        return false
    }
}
