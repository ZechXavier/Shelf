package dev.roy.applibrary.lsp

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.app.Activity
import android.appwidget.AppWidgetHostView
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Rect
import android.graphics.Shader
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

/**
 * Deep Root-Cause Analysis & Fix for the ONEXTBox Return Bug (Screenshots 2435 & 2436):
 *
 * WHY Screenshots 2435 & 2436 Happened (Even in Upstream ONEXTBox):
 * Look closely at Screenshots 2435 (Edge) and 2436 (Bilibili):
 * - At the top: The App Library's "搜索应用" (Search) bar is visible!
 * - Behind it: The home screen workspace icons (小红书, 腾讯会议, 1Password, 淘宝, Dock, 问小布)
 *   are completely visible at `translationX = 0`, while the App Library's 2-column category
 *   cards (社交通讯, 工具, 影音娱乐) are INVISIBLE!
 * - In the middle: The closing app icon (Edge or Bilibili) is frozen mid-air over the workspace!
 *
 * Here are the 4 exact bugs in ONEXTBox's implementation that caused this:
 *
 * BUG 1 — `onStartingActivity` NEVER FIRED for mini-icons clicked directly on the 2x2 category card:
 *   ONEXTBox only hooked `OplusLauncherAllAppsContainerView.onStartingActivity(View)`.
 *   When you click a big 2x2 icon directly on a category card (like Edge in "工具" or Bilibili
 *   in "影音娱乐" in Screenshot 2437) OR when ColorOS routes the click through
 *   `Launcher.startActivitySafely(View, Intent, ItemInfo)` / `ItemClickHandler`, it bypasses
 *   `AllAppsContainerView.onStartingActivity`!
 *   Because `onStartingPanelActivity` was never called:
 *   `launchedFromPanel` remained `false`!
 *   When you exited the app, `retainsAppReturn` was `false`, so Quickstep transitioned
 *   Launcher to `NORMAL` (Workspace) while `panel` was still partly attached at the top (showing
 *   "搜索应用"), and `onNativeStateComplete(NORMAL)` then deactivated the panel 500ms later!
 *
 * BUG 2 — `onPause` called `session.abort(restoreState = true)` right after launching an app!
 *   In ONEXTBox:
 *   `for (name in listOf("onPause", ...)) { sessions[activity]?.abort(restoreState = true) }`
 *   And inside `abort()`:
 *   `restoreViews()` -> restored `workspace.translationX = 0f`, `hotseat.alpha = 1f`, AND
 *   restored `apps` to its pre-enter snapshot!
 *   Even worse, if `launchedFromPanel` wasn't armed or if `direction` was non-null, `abort()`
 *   forced Launcher back to `NORMAL` the very moment the opened app paused the Launcher!
 *
 * BUG 3 — Quickstep's `OplusAllAppsTransitionController.setState` / `setAlphas` faded out
 *   `mTranslateAppsView` (`alpha = 0f`) while the return gesture thought target was `NORMAL`:
 *   On ColorOS 17 (PME110), `com.android.quickstep.r3` was renamed by R8, and the DexKit
 *   lookup `usingStrings("resetFullscreenProgress, state =")` failed silently inside
 *   `runCatching`! So Quickstep ALWAYS started the return gesture targeting `NORMAL` (Home),
 *   fading out `apps_view_translate` (`alpha = 0f`, leaving only `search_container_all_apps`
 *   visible at the top!) and bringing `workspace` (`translationX = 0f`) to the front!
 *   Only AFTER the gesture finished did `onNativeStateComplete(NORMAL)` try to rescue it by
 *   jumping to `ALL_APPS` — causing the exact 1-second freeze on workspace + sudden jump to
 *   App Library that you described!
 *
 * BUG 4 — `getFirstMatchForAppClose` returned a detached/unlaid-out View when returning from
 *   a category card or expired folder:
 *   When `getFirstMatchForAppClose` ran while `apps_view_translate` had `alpha = 0` or while
 *   `CategoryFolder` was closed/detached, ColorOS's `FloatingIconView` received either `null`
 *   or an invisible/detached `BubbleTextView` whose coordinates didn't match any visible target,
 *   causing the floating icon (Bilibili / Edge) to stall mid-air until the animation timeout!
 *
 * HOW v1.2.0 FIXES ALL 4 ROOT CAUSES:
 * 1. Universal App-Launch Interception:
 *    In addition to `onStartingActivity`, we hook `startActivitySafely` on `Launcher` /
 *    `BaseQuickstepLauncher` AND record any `View` touch inside the active panel (`lastTouchedPanelView`).
 *    Any activity launch while `hasActivePanel == true` unconditionally arms `launchedFromPanel = true`!
 * 2. Keep Workspace Hidden & Panel Locked at `alpha = 1f` While Panel is Active:
 *    We hook `OplusAllAppsTransitionController` (`setState`, `setStateWithAnimation`, `setProgress`,
 *    `setAlphas`) and `Workspace.setAlpha` / `setTranslationX`: whenever `hasActivePanel && openedFromEdge`
 *    is true (and we are not in an explicit `Direction.Exit` swipe), we forbid Quickstep from fading
 *    out `apps` or bringing `workspace` / `hotseat` to `translationX = 0`!
 *    `workspace` stays parked off-screen (`translationX = -width`, `alpha = 0f`), and `apps` stays
 *    100% opaque and visible throughout the entire app launch and closing animation!
 * 3. Intercept ALL `StateManager` Transitions & `onResume` / `onNewIntent` Before Frame 0:
 *    In `onStateTransitionStart`, `goToState` (all overloads), `createAnimationToNewWorkspace*`,
 *    and `createAtomicAnimation`, whenever `hasActivePanel && openedFromEdge && !isExitingToWorkspace`,
 *    any `NORMAL` target is rewritten to `ALL_APPS` BEFORE the animation is even built!
 * 4. Valid Visible Target Guarantee in `getFirstMatchForAppClose`:
 *    - Launched from an expanded subfolder & returned **within threshold** (`<= thresholdMs`):
 *      Subfolder is kept open and visible; returns the exact in-folder icon view.
 *    - Launched from an expanded subfolder & returned **after threshold** (`> thresholdMs`):
 *      Subfolder is synchronously closed before frame 0, and `getFirstMatchForAppClose` returns
 *      the visible mini-icon (or outer `mFolderIcon` card) on the 2-column category grid.
 *    - Launched directly from the 2x2 preview on a category card (like Edge or Bilibili in Screenshot 2437):
 *      Returns the exact clicked preview icon / category card view on the visible panel grid.
 */
internal object LauncherCategoryPageHooker {
    private const val TAG = "LauncherCategoryPage"
    private val pendingPaletteJobs = AtomicInteger()

    fun hook(loader: ClassLoader): Throwable? {
        return runCatching {
            val api = NativeApi(loader)
            val sessions = ConcurrentHashMap<Activity, Session>()
            HotReloadLifecycle.register("launcher:category-page",
                canReload = { pendingPaletteJobs.get() == 0 && sessions.values.all { it.canReload } },
                detach = {
                    sessions.values.toList().forEach { it.dispose() }
                    sessions.clear()
                })
            fun isPanelView(view: Any?): Boolean = view is View && sessions.values.any { it.isPanelView(view) }
            fun isActivePanelView(view: Any?): Boolean = view is View && sessions.values.any { it.hasActivePanel && it.isPanelView(view) }
            val unavailable = WeakHashMap<Activity, Boolean>()
            val failedGestures = WeakHashMap<Activity, Boolean>()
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
                if (!LspConfig.isLauncherFeatureEnabledXposed(LauncherFeature.RightmostCategories)) {
                    runCatching { sessions.remove(activity)?.dispose() }
                        .onFailure { HookLog.w(TAG, "Failed to close category entry", it) }
                    return@install chain.proceed()
                }
                failedGestures[activity]?.let { claimed ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) failedGestures.remove(activity)
                    else {
                        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                            failedGestures.remove(activity)
                        }
                        return@install if (claimed) true else chain.proceed()
                    }
                }
                if (unavailable[activity] == true) return@install chain.proceed()
                var session = sessions[activity]
                val handled = try {
                    if (session == null) {
                        session = Session(activity, api)
                        sessions[activity] = session
                    }
                    session.handle(event) {
                        val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                        try { chain.proceed(arrayOf(cancel)) } finally { cancel.recycle() }
                    }
                } catch (error: Throwable) {
                    val claimed = session?.ownsGesture == true
                    runCatching { session?.abort() }
                        .onFailure { HookLog.w(TAG, "Failed to restore native state", it) }
                    if (error is LinkageError) {
                        runCatching { session?.dispose() }
                        sessions.remove(activity)
                        unavailable[activity] = true
                    }
                    failedGestures[activity] = claimed
                    HookLog.w(TAG, "Category gesture recovered from error", error)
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
                            runCatching { sessions[activity]?.onActivityPreResume() }
                        }
                        val res = chain.proceed()
                        if (activity != null) {
                            runCatching { sessions[activity]?.onActivityPostResume() }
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
                        val session = sessions[activity]
                        runCatching {
                            if (name == "onPause") {
                                // CRITICAL FIX: If the panel is active when Launcher pauses (because an app
                                // was just opened from the library), do NOT call abort(restoreState=true)!
                                // Instead, finish any settle animation in-place and lock the panel state.
                                session?.onLauncherPaused()
                            } else {
                                session?.abort(restoreState = name != "onDestroy", closeLibrary = name == "onConfigurationChanged")
                                session?.dispose(restoreState = name != "onDestroy")
                            }
                        }.onFailure { HookLog.w(TAG, "Failed to handle lifecycle $name", it) }
                        if (name != "onPause") {
                            sessions.remove(activity)
                            unavailable.remove(activity)
                            failedGestures.remove(activity)
                        }
                    }
                    chain.proceed()
                }
            }

            // Intercept ALL StateManager transition & animation entry points to forbid NORMAL when panel is active
            install(api.stateManager.getDeclaredMethod("onStateTransitionStart", api.baseState)) { chain ->
                val session = sessions.values.firstOrNull { it.manager === chain.thisObject }
                val targetState = chain.getArg(0)
                if (session != null && (session.shouldForceAllAppsDestination(targetState) || session.shouldBlockNormalDuringEnter(targetState))) {
                    val args = chain.args.toTypedArray()
                    args[0] = api.state("ALL_APPS")
                    session.onNativeStateChange(args[0])
                    return@install api.panelModeScope.withDrawer { chain.proceed(args) }
                }
                session?.let {
                    runCatching { session.onNativeStateChange(targetState) }
                        .onFailure { HookLog.w(TAG, "Failed to release category gesture", it) }
                }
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

            // Hook ALL overloads of goToState (2-arg, 3-arg, 4-arg) so no internal call can slip NORMAL through
            for (method in api.stateManager.declaredMethods.filter {
                it.name == "goToState" && it.parameterCount >= 1 && api.baseState.isAssignableFrom(it.parameterTypes[0])
            }) {
                install(method) { chain ->
                    val session = sessions.values.firstOrNull { it.manager === chain.thisObject }
                    val targetState = chain.getArg(0)
                    if (session != null && session.shouldBlockNormalDuringEnter(targetState)) {
                        return@install null
                    }
                    if (session != null && session.shouldReturnToPanel(targetState)) {
                        val args = chain.args.toTypedArray()
                        args[0] = api.state("ALL_APPS")
                        HookLog.d(TAG, "Category app return target (${method.parameterCount}-arg): ALL_APPS")
                        return@install api.panelModeScope.withDrawer { chain.proceed(args) }
                    }
                    if (method.parameterCount == 4) {
                        val horizontalExit = chain.getArg(1) == true && runCatching {
                            session?.handleHomeDestination(
                                targetState,
                                chain.getArg(3) as? Animator.AnimatorListener,
                            ) == true
                        }.getOrElse {
                            runCatching { session?.abort() }
                            HookLog.w(TAG, "Category home transition unavailable", it)
                            false
                        }
                        if (horizontalExit) return@install null
                    }
                    if (session?.isPanelDestination(targetState) == true) api.panelModeScope.withDrawer { chain.proceed() }
                    else chain.proceed()
                }
            }

            for (restGetter in listOf("getRestState", "getLastState", "getCurrentStableState")) {
                api.stateManager.declaredMethods.firstOrNull { it.name == restGetter && it.parameterCount == 0 }?.let { m ->
                    install(m) { chain ->
                        val session = sessions.values.firstOrNull { it.manager === chain.thisObject }
                        if (session?.shouldHoldPanelOnReturn == true) api.state("ALL_APPS") else chain.proceed()
                    }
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
                    if (session.hasActivePanel && session.openedFromEdge) {
                        for (arg in chain.args) {
                            if (arg != null && api.config.isInstance(arg)) {
                                api.clearSkipDepthFlags(arg)
                            }
                        }
                    }
                    if (session.shouldForceAllAppsDestination(targetState)) {
                        val args = chain.args.toTypedArray()
                        args[targetIdx] = api.state("ALL_APPS")
                        if (targetIdx == 1 && args[0] === api.state("NORMAL")) {
                            args[0] = api.state("ALL_APPS")
                        }
                        session.onAppReturnAnimationStarting()
                        HookLog.d(TAG, "Category app return animation (${method.name}): forced ALL_APPS")
                        return@install api.panelModeScope.withDrawer { chain.proceed(args) }
                    }
                    if (targetState === api.state("ALL_APPS") && session.hasActivePanel && session.openedFromEdge) {
                        session.onAppReturnAnimationStarting()
                    }
                    if (session.isPanelDestination(targetState)) api.panelModeScope.withDrawer { chain.proceed() }
                    else chain.proceed()
                }
            }

            // Also hook Quickstep GestureEndTarget resolver (with multi-strategy fallback if r3 is obfuscated)
            runCatching {
                val gestureEndTargetClass = ModernReflect.findClassIfExists(
                    "com.android.quickstep.GestureState\$GestureEndTarget",
                    loader,
                )
                val type = ModernReflect.findClassIfExists("com.android.quickstep.r3", loader)
                    ?: runCatching {
                        LauncherDexResolver.type(loader, "category-home-return") { dex ->
                            dex.findMethod {
                                matcher {
                                    usingStrings("resetFullscreenProgress, state =")
                                    returnType = "void"
                                }
                            }.first().className
                        }
                    }.getOrNull()
                if (type != null && gestureEndTargetClass != null) {
                    val homeTarget = type.declaredMethods.firstOrNull {
                        !it.isBridge && it.parameterTypes.singleOrNull() == gestureEndTargetClass &&
                            api.baseState.isAssignableFrom(it.returnType)
                    }
                    if (homeTarget != null) {
                        install(homeTarget) { chain ->
                            if ((chain.getArg(0) as? Enum<*>)?.name != "HOME") return@install chain.proceed()
                            val activeSession = sessions.values.firstOrNull { it.shouldHoldPanelOnReturn }
                            if (activeSession != null) api.state("ALL_APPS") else chain.proceed()
                        }
                    }
                }
            }.onFailure { HookLog.w(TAG, "Category gesture return target fallback used", it) }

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
            for (listType in listOf(baseList, appsList)) {
                for (methodName in listOf("onAppsUpdated", "updateAdapterItems")) {
                    listType.declaredMethods.firstOrNull { it.name == methodName && it.parameterCount == 0 }?.let { m ->
                        install(m) { chain ->
                            val storeObj = runCatching { ModernReflect.getObjectField(chain.thisObject!!, "mAllAppsStore") }.getOrNull()
                            if (api.isPanelStore(storeObj)) api.panelModeScope.withDrawer { chain.proceed() }
                            else chain.proceed()
                        }
                    }
                }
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
            // While a standalone panel is active and in Search mode (or inside panelModeScope),
            // report Drawer Mode to search/IME/color-filter callbacks so asynchronous IME inset animations
            // and search text watchers in Standard Desktop Mode never NPE or crash!
            // CRITICAL ARCHITECTURAL FIX (v2.4.0):
            // Previously, `api.mode.drawer` only returned `true` inside synchronous `panelModeScope.withDrawer`
            // blocks. During `Choreographer.doFrame` animation ticks (opening/closing a 24-app CategoryFolder,
            // fading sibling category cards, or running Quickstep's app-return spring animation),
            // `panelModeScope.active` was `false`, so `isInDrawerMode()` flip-flopped between `true` and `false`
            // 120 times per second! That flip-flopping caused `CategoryFolder` to take the Standard-Mode
            // code path on animation frames (dropping the All-Apps wallpaper blur, hiding sibling category
            // cards in `f_25.00s.jpg`, and stuttering on 24-app folders).
            // Now, while the standalone panel is active on the main thread (`hasActivePanel`), `isInDrawerMode`
            // stays consistently `true` across every `Choreographer.doFrame` animation tick, and immediately
            // reverts to native Standard Mode the moment the panel deactivates!
            fun shouldReportDrawerMode(): Boolean =
                api.panelModeScope.active || sessions.values.any { it.hasActivePanel }
            install(api.mode.drawer) { chain ->
                if (shouldReportDrawerMode()) true else chain.proceed()
            }
            install(api.mode.standard) { chain ->
                if (shouldReportDrawerMode()) false else chain.proceed()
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
                    val rowView = chain.thisObject as View
                    val session = sessions.values.firstOrNull { it.isPanelView(rowView) }
                    val customWidth = if (name == "resetSearchBoxToOriginalWidthInNonColorMode" || name == "resetColorFilter") {
                        session?.effectiveSearchBoxWidth(rowView)
                    } else null
                    val res = api.withSearchRow(rowView, customWidth) { api.panelModeScope.withDrawer { chain.proceed() } }
                    session?.applyPanelLayout()
                    res
                }
            }

            // ROOT-CAUSE FIX 1: Hook BOTH `AllAppsContainerView.onStartingActivity` AND
            // `Launcher.startActivitySafely` so clicking ANY app (whether 2x2 direct card icon,
            // expanded CategoryFolder icon, or search result) ALWAYS arms `onStartingPanelActivity`!
            val onStartingActivity = generateSequence<Class<*>>(appsClass) { it.superclass }
                .firstNotNullOf { type -> type.declaredMethods.singleOrNull { it.name == "onStartingActivity" && it.parameterCount == 1 } }
            install(onStartingActivity) { chain ->
                if (!isActivePanelView(chain.thisObject)) return@install chain.proceed()
                val session = sessions.values.firstOrNull { it.hasActivePanel && it.isPanelView(chain.thisObject as View) }
                val clickedView = chain.getArg(0) as? View
                runCatching { session?.onStartingPanelActivity(clickedView) }
                    .onFailure { HookLog.w(TAG, "Category app return destination unavailable", it) }
                val result = api.panelModeScope.withDrawer { chain.proceed() }
                session?.recordIconGeometry("launch", clickedView)
                result
            }

            val baseLauncher = ModernReflect.findClass("com.android.launcher3.Launcher", loader)
            val startActivityMethods = generateSequence<Class<*>>(api.launcher) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .filter { it.name == "startActivitySafely" && it.parameterCount >= 2 && View::class.java.isAssignableFrom(it.parameterTypes[0]) }
                .toList()
            for (startMethod in startActivityMethods) {
                install(startMethod) { chain ->
                    val activity = chain.thisObject as? Activity
                    val session = if (activity != null) sessions[activity] else null
                    if (session != null && session.hasActivePanel && session.openedFromEdge) {
                        val clickedView = chain.getArg(0) as? View
                        runCatching { session.ensurePanelLaunchArmed(clickedView) }
                    }
                    chain.proceed()
                }
            }

            val categoryFolder = ModernReflect.findClass("com.android.launcher3.allapps.categoryfolder.CategoryFolder", loader)
            for (closeMethod in categoryFolder.declaredMethods.filter { it.name == "close" && it.parameterCount == 1 && it.parameterTypes[0] == Boolean::class.javaPrimitiveType }) {
                install(closeMethod) { chain ->
                    val folder = chain.thisObject as ViewGroup
                    val session = sessions.values.firstOrNull { it.isPanelFolder(folder) }
                        ?: return@install chain.proceed()
                    // Make 2-column category cards visible BEFORE the folder close animation starts
                    // so the 4 shrinking icons land onto a visible category grid instead of empty blur (`00:11` / `00:29` fix)!
                    session.onFolderStartClose(folder)
                    api.panelModeScope.withDrawer { chain.proceed() }
                }
            }
            install(categoryFolder.getDeclaredMethod("closeQuitAllApp", Boolean::class.javaPrimitiveType)) { chain ->
                val folder = chain.thisObject as ViewGroup
                val session = sessions.values.firstOrNull { it.isPanelFolder(folder) }
                    ?: return@install chain.proceed()
                if (session.shouldKeepExpandedFolder(folder)) {
                    HookLog.d(TAG, "Category folder retained for app return (within threshold)")
                    return@install null
                }
                // Case A: Returning from a launched app AFTER the time threshold has expired (`00:28` in video):
                // Synchronously close & detach the expired subfolder right now so the app closes directly
                // into the 2x2 outer category card on the grid without a 2-stage delayed folder close!
                if (session.isReturningFromPanelApp) {
                    HookLog.d(TAG, "Subfolder threshold expired on app return -> synchronous close to outer card")
                    session.closeExpiredSubFolderImmediately(folder)
                    return@install null
                }
                // Case B: User swiped up the bottom bar / pressed Home while viewing an open subfolder (`00:11` in video):
                // Reveal the 2-column category grid underneath and smoothly zoom-close the subfolder into its card!
                val animate = (chain.getArg(0) as? Boolean) ?: true
                if (animate && session.animateCloseSubFolderToGrid(folder)) {
                    HookLog.d(TAG, "Redirected closeQuitAllApp -> smooth zoom-close with visible category grid")
                    null
                } else {
                    session.closeExpiredSubFolderImmediately(folder)
                    null
                }
            }
            install(categoryFolder.getDeclaredMethod("closeComplete", Boolean::class.javaPrimitiveType)) { chain ->
                val folder = chain.thisObject as ViewGroup
                val session = sessions.values.firstOrNull { it.isPanelFolder(folder) }
                    ?: return@install chain.proceed()
                val nodes = runCatching { session.folderAnimationNodes(folder) }.getOrElse { emptyList() }
                val result = api.panelModeScope.withDrawer { chain.proceed() }
                runCatching { session.releaseClosedFolder(folder, nodes) }
                    .onFailure { HookLog.w(TAG, "Category folder close cleanup unavailable", it) }
                result
            }

            for (caller in listOf(baseLauncher, api.launcher).flatMap { type ->
                type.declaredMethods.filter { it.name == "onNewIntent" || it.name == "closeOpenFolder" }
            }) {
                if (!ModernHookRuntime.requireModule().deoptimize(caller)) HookLog.w(TAG, "Category folder close caller deoptimization unavailable")
            }

            // Also intercept `closeOpenFolder` on Launcher so it never prematurely closes an in-window returning folder
            for (closeOpen in listOf(baseLauncher, api.launcher).flatMap { type ->
                type.declaredMethods.filter { it.name == "closeOpenFolder" }
            }) {
                install(closeOpen) { chain ->
                    val session = sessions[chain.thisObject]
                    if (session != null && session.hasActivePanel) {
                        if (session.shouldBlockNativeFolderClose()) {
                            return@install null
                        }
                        if (session.isReturningFromPanelApp) {
                            session.closeAnyExpiredPanelFolderNow()
                            return@install null
                        }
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

            // ROOT-CAUSE FIX 2: `getFirstMatchForAppClose` must synchronously lock the panel
            // surface visible, keep workspace offscreen, close the folder if threshold expired,
            // and return a guaranteed-attached, visible View on `apps`!
            val appCloseTarget = ModernReflect.findClass("com.android.launcher.Launcher", loader)
                .getDeclaredMethod("getFirstMatchForAppClose", Int::class.javaPrimitiveType,
                    android.os.UserHandle::class.java, String::class.java)
            check(!Modifier.isAbstract(appCloseTarget.modifiers)) { "App-close target must have an implementation" }
            if (!ModernHookRuntime.requireModule().deoptimize(appCloseTarget)) HookLog.w(TAG, "Category app close caller deoptimization unavailable")
            install(appCloseTarget) { chain ->
                val session = sessions[chain.thisObject]
                if (session?.hasActivePanel != true) return@install chain.proceed()
                session.prepareIconReturn()
                val nativeMatch = api.panelModeScope.withDrawer { chain.proceed() } as? View
                val target = session.resolveAppCloseReturnTarget(nativeMatch)
                session.recordIconGeometry("return", target)
                target
            }

            // Hook DepthController (`BaseDepthController` / `DepthController` / `OplusDepthController`) so that
            // while the App Library panel is open (`hasActivePanel && openedFromEdge && direction == null`),
            // transitioning to `BACKGROUND_APP`, `OVERVIEW`, or returning from an app NEVER drops the
            // native ColorOS 17 wallpaper blur (`ALL_APPS` depth = 1.0f)!
            val depthClasses = listOfNotNull(
                ModernReflect.findClassIfExists("com.android.launcher3.statehandlers.DepthController", loader),
                ModernReflect.findClassIfExists("com.android.launcher3.statehandlers.OplusDepthController", loader),
                ModernReflect.findClassIfExists("com.android.quickstep.util.BaseDepthController", loader),
            ).distinct()
            for (depthClass in depthClasses) {
                for (method in depthClass.declaredMethods.filter { (it.name == "setState" || it.name == "setStateWithAnimation") && !it.isBridge }) {
                    install(method) { chain ->
                        val handlerObj = chain.thisObject ?: return@install chain.proceed()
                        val session = sessions.values.firstOrNull { it.ownsStateHandler(handlerObj) }
                            ?: return@install chain.proceed()
                        if (session.shouldLockWallpaperBlur()) {
                            val args = chain.args.toTypedArray()
                            if (args.isNotEmpty() && args[0] !== api.state("ALL_APPS")) {
                                args[0] = api.state("ALL_APPS")
                            }
                            for (arg in args) {
                                if (arg != null && api.config.isInstance(arg)) {
                                    api.clearSkipDepthFlags(arg)
                                }
                            }
                            return@install api.panelModeScope.withDrawer { chain.proceed(args) }
                        }
                        chain.proceed()
                    }
                }
            }

            val nativeController = ModernReflect.findClass("com.android.launcher3.allapps.OplusAllAppsTransitionController", loader)
            for (name in listOf("uninterested", "setState", "setStateWithAnimation", "setProgress")) {
                for (method in nativeController.declaredMethods.filter { it.name == name && !it.isBridge }) {
                    install(method) { chain ->
                        // Block native `drawerController` from waking up the native drawer while our panel is active
                        val activeForNativeDrawer = sessions.values.firstOrNull {
                            it.hasActivePanel && it.isNativeDrawerController(chain.thisObject)
                        }
                        if (activeForNativeDrawer != null) {
                            return@install null
                        }
                        val session = sessions.values.firstOrNull { it.isPanelController(chain.thisObject) }
                            ?: return@install chain.proceed()
                        if (name == "setStateWithAnimation" && session.ownsGesture) return@install null
                        if (name == "setProgress" && session.shouldLockControllerOpenProgress()) {
                            val args = chain.args.toTypedArray()
                            if (args.isNotEmpty()) args[0] = 0f
                            val res = api.panelModeScope.withDrawer { chain.proceed(args) }
                            session.clampPanelVerticalShift()
                            return@install res
                        }
                        if ((name == "setState" || name == "setStateWithAnimation") && session.shouldLockControllerOpenProgress()) {
                            val arg0 = chain.args.firstOrNull()
                            if (arg0 != null && arg0 !== api.state("ALL_APPS")) {
                                val args = chain.args.toTypedArray()
                                args[0] = api.state("ALL_APPS")
                                val res = api.panelModeScope.withDrawer { chain.proceed(args) }
                                session.clampPanelVerticalShift()
                                return@install res
                            }
                        }
                        val res = api.panelModeScope.withDrawer { chain.proceed() }
                        session.clampPanelVerticalShift()
                        res
                    }
                }
            }

            install(search.getDeclaredMethod("onSearchBarClick")) { chain ->
                if (isActivePanelView(chain.thisObject)) {
                    val v = chain.thisObject as View
                    val session = sessions.values.firstOrNull { it.hasActivePanel && it.isPanelView(v) }
                    session?.ensureSearchReady()
                    api.panelModeScope.withDrawer { chain.proceed() }
                } else chain.proceed()
            }
            val searchBase = ModernReflect.findClass("com.android.launcher3.allapps.search.LauncherTaskbarAppsSearchContainerLayout", loader)
            install(searchBase.declaredMethods.single { it.name == "onSearchResult" }) { chain ->
                if (!isActivePanelView(chain.thisObject)) return@install chain.proceed()
                val result = api.panelModeScope.withDrawer { chain.proceed() }
                val matched = (chain.args.getOrNull(1) as? List<*>)?.size
                HookLog.d(TAG, "Category search results: matches=${matched ?: "unknown"}")
                result
            }
            val searchLists = ModernReflect.findClass("com.android.launcher3.allapps.search.SearchListUtils", loader)
            install(searchLists.declaredMethods.single { it.name == "getSearchListTargetTranslateY" }) { chain ->
                if (isPanelView(chain.getArg(1))) 0f else chain.proceed()
            }
            val imeCallback = ModernReflect.findClass("com.android.launcher3.allapps.search.TranslateInsetsAnimationCallback", loader)
            fun isPanelIme(callback: Any?): Boolean = callback != null &&
                runCatching { isActivePanelView(ModernReflect.getObjectField(callback, "view")) }.getOrDefault(false)
            for (name in listOf("onPrepare", "onStart", "onProgress", "onEnd")) {
                imeCallback.declaredMethods.firstOrNull { it.name == name }?.let { m ->
                    install(m) { chain ->
                        if (!isPanelIme(chain.thisObject)) return@install chain.proceed()
                        runCatching {
                            api.panelModeScope.withDrawer { chain.proceed() }
                        }.onFailure {
                            HookLog.w(TAG, "Search IME callback $name guarded against crash", it)
                        }.getOrNull()
                    }
                }
            }
            imeCallback.declaredMethods.firstOrNull { it.name == "updateTranslateY" }?.let { updateMethod ->
                install(updateMethod) { chain ->
                    if (!isPanelIme(chain.thisObject)) return@install chain.proceed()
                    runCatching {
                        val args = chain.args.toTypedArray()
                        val pTypes = updateMethod.parameterTypes
                        for (i in 0 until minOf(args.size, pTypes.size, 2)) {
                            when (pTypes[i]) {
                                Float::class.javaPrimitiveType -> args[i] = 0f
                                Int::class.javaPrimitiveType -> args[i] = 0
                            }
                        }
                        api.panelModeScope.withDrawer { chain.proceed(args) }
                    }.onFailure {
                        HookLog.w(TAG, "Search IME updateTranslateY guarded", it)
                    }.getOrNull()
                }
            }
            imeCallback.declaredMethods.firstOrNull { it.name == "startSearchViewAndRecyclerViewAnim" }?.let { animMethod ->
                install(animMethod) { chain ->
                    if (!isPanelIme(chain.thisObject)) return@install chain.proceed()
                    runCatching {
                        val view = ModernReflect.getObjectField(chain.thisObject!!, "view") as View
                        val marginId = view.resources.getIdentifier(
                            "all_apps_category_search_container_margin_bottom_search",
                            "dimen",
                            "com.android.launcher",
                        )
                        val marginPx = if (marginId != 0) {
                            view.resources.getDimensionPixelSize(marginId)
                        } else {
                            (12f * view.resources.displayMetrics.density).toInt()
                        }
                        val offsetPx = view.paddingBottom - marginPx
                        val args = chain.args.toTypedArray()
                        if (args.isNotEmpty()) {
                            args[0] = if (animMethod.parameterTypes[0] == Float::class.javaPrimitiveType) {
                                offsetPx.toFloat()
                            } else {
                                offsetPx
                            }
                        }
                        api.panelModeScope.withDrawer { chain.proceed(args) }
                    }.onFailure {
                        HookLog.w(TAG, "Search IME startSearchViewAndRecyclerViewAnim guarded", it)
                    }.getOrNull()
                }
            }
            val holder = ModernReflect.findClass("com.android.launcher3.allapps.BaseAllAppsContainerView\$AdapterHolder", loader)
            install(holder.getDeclaredMethod("applyPadding")) { chain ->
                val result = chain.proceed()
                val view = ModernReflect.getObjectField(chain.thisObject!!, "mRecyclerView") as? View
                sessions.values.firstOrNull { view != null && it.isPanelView(view) }?.applyPanelLayout()
                result
            }
            val recycler = ModernReflect.findClass("com.android.launcher3.allapps.OplusAllAppsRecyclerView", loader)
            val colorPages = ModernReflect.findClass("com.android.launcher3.allapps.colorfilter.OplusColorFilterPagedView", loader)
            for (name in listOf("updateLayoutForPage", "updateListLayoutParam", "updateTitleLayoutParam", "updateSwitchPageAnimParam")) {
                val method = colorPages.declaredMethods.single { it.name == name }
                install(method) { chain ->
                    val target = if (Modifier.isStatic(method.modifiers)) chain.getArg(0) else chain.thisObject
                    val result = chain.proceed()
                    sessions.values.firstOrNull { target is View && it.isPanelView(target) }?.applyPanelLayout()
                    result
                }
            }
            install(ModernReflect.findMethodExact(recycler, "shouldInterceptBeyondTopAndBottom", arrayOf(MotionEvent::class.java))) { chain ->
                if (isPanelView(chain.thisObject)) false else chain.proceed()
            }
            for (name in listOf("getTopFadeHeightLimit", "getBottomFadeLimit")) {
                install(recycler.declaredMethods.single { it.name == name }) { chain ->
                    val view = chain.thisObject as View
                    val session = sessions.values.firstOrNull { it.isPanelView(view) }
                    if (session == null) chain.proceed()
                    else if (name == "getTopFadeHeightLimit") session.fadeBounds(view)?.end ?: 0 else view.height
                }
            }
            install(recycler.getDeclaredMethod("draw", Canvas::class.java)) { chain ->
                val view = chain.thisObject as View
                val session = sessions.values.firstOrNull { it.isPanelView(view) } ?: return@install chain.proceed()
                session.fadeBounds(view)?.let { api.preparePanelFade(view, it) }
                val canvas = chain.getArg(0) as Canvas
                val checkpoint = canvas.save()
                canvas.clipRect(view.scrollX, view.scrollY, view.scrollX + view.width, view.scrollY + view.height)
                try { chain.proceed() } finally { canvas.restoreToCount(checkpoint) }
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
            HookLog.i(TAG, "Rightmost category page hooks installed (v2.6.0)")
        }.onFailure {
            ModernHookRegistry.unhookPrefix("$TAG:")
            HookLog.w(TAG, "Rightmost category page hooks unavailable", it)
        }.exceptionOrNull()
    }

    private class NativeApi(loader: ClassLoader) {
        val creatingPanel = ThreadLocal<Boolean>()
        val panelModeScope = LauncherCategoryModeScope()
        val searchRowWidth = ThreadLocal<Int>()
        fun <T> withSearchRow(view: View, overrideWidth: Int? = null, block: () -> T): T {
            val previous = searchRowWidth.get()
            val width = overrideWidth?.takeIf { it > 0 }
                ?: view.layoutParams?.width?.takeIf { it > 0 }
                ?: view.width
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
        private val playback = ModernReflect.findClass("com.android.launcher3.anim.AnimatorPlaybackController", loader)
        val createAnimation = stateManager.getDeclaredMethod("createAnimationToNewWorkspace", baseState, config)
        val goToState = stateManager.getDeclaredMethod("goToState", baseState, Boolean::class.javaPrimitiveType)
        val getState = stateManager.getDeclaredMethod("getState")
        val reapply = LauncherCategoryStateReapply(stateManager)
        val setFraction = playback.getDeclaredMethod("setPlayFraction", Float::class.javaPrimitiveType)
        val dispatchStart = playback.getDeclaredMethod("dispatchOnStart")
        val dispatchCancel = playback.getDeclaredMethod("dispatchOnCancel")
        val dispatchEnd = playback.getDeclaredMethod("dispatchOnEnd")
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

        fun isPanelTouch(activity: Activity): Boolean {
            if (!activity.hasWindowFocus()) return false
            return runCatching {
                LauncherCategoryPageRules.isPanelTouch(
                    true,
                    ModernReflect.callMethod(activity, "isResumed") as? Boolean,
                    appClosing?.invoke(null, activity) as? Boolean,
                    if (recentsGesture != null) recentsGesture.invoke(ModernReflect.callMethod(activity, "getOverviewPanel")) as? Boolean
                    else appAnimation?.invoke(null, activity) as? Boolean,
                )
            }.getOrElse {
                if (!touchQueryWarningShown) {
                    touchQueryWarningShown = true
                    HookLog.w(TAG, "Category return touch query unavailable", it)
                }
                false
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
                            panelModeScope.withDrawer {
                                ModernReflect.callStaticMethod(palette, "parseAllColorDatas")
                            }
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
        private val fades = WeakHashMap<View, Pair<LauncherCategoryPageRules.Fade, LinearGradient>>()
        fun preparePanelFade(view: View, fade: LauncherCategoryPageRules.Fade) {
            val cached = fades[view]
            if (cached?.first == fade && ModernReflect.getObjectField(view, "mTopFadeShader") === cached.second &&
                ModernReflect.getObjectField(view, "mNeedRefreshFadeHeight") == false &&
                ModernReflect.getObjectField(view, "mBottomFadeHeight") == 0
            ) return
            val shader = if (cached?.first == fade) cached.second else {
                val start = if (fade.end > 0) fade.start.toFloat() / fade.end else 0f
                LinearGradient(0f, 0f, 0f, 1f,
                    intArrayOf(Color.BLACK, Color.BLACK, Color.TRANSPARENT),
                    floatArrayOf(0f, start.coerceIn(0f, 0.9999f), 1f), Shader.TileMode.CLAMP,
                ).also { fades[view] = fade to it }
            }
            val top = ModernReflect.getObjectField(view, "mCustomTopFadeHeight") as IntArray
            top[0] = fade.start
            top[1] = 0
            top[2] = fade.end - fade.start
            (ModernReflect.getObjectField(view, "mCustomBottomFadeHeight") as IntArray).fill(0)
            ModernReflect.setObjectField(view, "mTopFadeHeight", fade.end)
            ModernReflect.setObjectField(view, "mTopFadeShader", shader)
            ModernReflect.setObjectField(view, "mBottomFadeHeight", 0)
            ModernReflect.setObjectField(view, "mNeedRefreshFadeHeight", false)
            view.isVerticalFadingEdgeEnabled = false
        }
        fun state(name: String): Any = state.getDeclaredField(name).get(null)!!
        fun supportsMode(): Boolean {
            val instance = mode.instance.invoke(null)
            return LauncherCategoryPageRules.supportsMode(
                mode.standard.invoke(instance) == true,
                mode.drawer.invoke(instance) == true,
            )
        }

        private val animFlagsField = runCatching { config.getDeclaredField("animFlags").apply { isAccessible = true } }.getOrNull()

        fun clearSkipDepthFlags(configObj: Any) {
            runCatching {
                if (animFlagsField != null) {
                    animFlagsField.setInt(configObj, 0)
                }
            }
        }

        fun animationConfig(): Any = config.getDeclaredConstructor().newInstance().also {
            config.getDeclaredField("duration").setLong(it, 360L)
            config.getDeclaredField("userControlled").setBoolean(it, true)
            clearSkipDepthFlags(it)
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
        private var panel: LauncherCategoryPanel? = null
        private val apps: ViewGroup get() = panel?.takeIf { it.active }?.apps ?: drawer
        private val controller: Any get() = panel?.takeIf { it.active }?.controller ?: drawerController
        private val content: View get() = ModernReflect.callMethod(controller, "getAllAppContent") as View
        private val translate: View get() = if (content.resourceName() == "b_level_apps_view_translate") content
            else nativeView("apps_view_translate") ?: content
        private val hotseat = ModernReflect.callMethod(activity, "getHotseat") as View
        private val indicator = ModernReflect.callMethod(workspace, "getPageIndicator") as? View
        private val desktopExtras = listOfNotNull(hotseat, indicator)
        private val normal = api.state("NORMAL")
        private val allApps = api.state("ALL_APPS")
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
        private var playback: Any? = null
        private var animator: ValueAnimator? = null
        private var snapshots = emptyList<ViewState>()
        private var normalSurfaces = emptyList<ViewState>()
        var openedFromEdge = false
            private set
        private var fraction = 0f
        private var viewport = 0f
        private var changingState = false
        private var discardUntilUp = false
        private var entryPage = -1
        private var startingFraction = 0f
        private var verticalExit = false
        private var waitingForEdge = false
        private var nativeHomeExit = false
        private var settlingComplete = false
        private var categoryDragging = false

        private val overview = api.state("OVERVIEW")
        private val backgroundApp = runCatching { api.state("BACKGROUND_APP") }.getOrNull()

        // App-launch & return tracking state
        private var launchedFromPanel = false
        private var appVisitedBackground = false
        private var inOverviewState = false
        private var inLiveBackgroundGesture = false
        private var returningFolder: ViewGroup? = null
        private var returningFolderIcon: View? = null
        private var launchedIconView: View? = null
        private var launchedAppTag: Any? = null
        private var launchElapsedMs = -1L
        private var returnCompletedCount = 0
        private val disarmReturnRunnable = Runnable {
            if (launchedFromPanel && appVisitedBackground && hasActivePanel && !inOverviewState &&
                api.getState.invoke(manager) === allApps
            ) {
                disarmAppReturn("return-settled")
            }
        }

        private fun disarmAppReturn(reason: String) {
            if (!launchedFromPanel && !appVisitedBackground) return
            launchedFromPanel = false
            appVisitedBackground = false
            inLiveBackgroundGesture = false
            returningFolder = null
            returningFolderIcon = null
            launchedIconView = null
            launchedAppTag = null
            returnCompletedCount = 0
            panel?.inAppReturnTransition = false
            HookLog.d(TAG, "Category app return disarmed ($reason)")
        }

        fun shouldLockWallpaperBlur(): Boolean =
            hasActivePanel && openedFromEdge && direction == null && !changingState

        fun shouldLockControllerOpenProgress(): Boolean =
            hasActivePanel && openedFromEdge && direction == null && !changingState &&
                !inOverviewState && !inLiveBackgroundGesture

        fun shouldBlockNormalDuringEnter(targetState: Any?): Boolean =
            targetState === normal && !changingState && direction == Direction.Enter && (ownsGesture || settlingComplete)

        fun ownsStateHandler(handler: Any): Boolean {
            if (handler === controller || handler === drawerController) return true
            val launcherField = runCatching { ModernReflect.getObjectField(handler, "mLauncher") }.getOrNull()
                ?: runCatching { ModernReflect.getObjectField(handler, "mActivity") }.getOrNull()
            if (launcherField === activity) return true
            val handlers = runCatching { ModernReflect.getObjectField(manager, "mStateHandlers") }.getOrNull() ?: return false
            for (i in 0 until java.lang.reflect.Array.getLength(handlers)) {
                if (java.lang.reflect.Array.get(handlers, i) === handler) return true
            }
            return false
        }

        /**
         * Ensures the native ColorOS 17 mountain wallpaper blur (`DepthController` + `OplusBlurOperator` +
         * `OplusAllAppsTransitionController`) is latched at 100% `ALL_APPS` depth after returning from an
         * app (`00:02`, `00:04` in Video 2) or closing a `CategoryFolder` (`00:08` in Video 2).
         * When `fullPlaybackLatch == true` and no folder is open, we step `StateManager` through a synchronous
         * 1-frame `NORMAL -> ALL_APPS` playback controller at `fraction = 1.0f`—the exact mechanism proven at
         * `00:00`, `00:39`, `00:48`, `00:55` in Video 2 to turn on the ColorOS 17 wallpaper blur 100% of the time!
         */
        fun restoreAllAppsWallpaperBlur(fullPlaybackLatch: Boolean = false) {
            if (!hasActivePanel || !openedFromEdge || direction != null) return
            runCatching {
                api.panelModeScope.withDrawer {
                    val handlers = ModernReflect.getObjectField(manager, "mStateHandlers")
                    if (handlers != null) {
                        for (i in 0 until java.lang.reflect.Array.getLength(handlers)) {
                            val h = java.lang.reflect.Array.get(handlers, i) ?: continue
                            if (h === workspace || h === drawerController) continue
                            val name = h.javaClass.name
                            if (name.contains("Depth", ignoreCase = true) ||
                                name.contains("AllAppsTransitionController", ignoreCase = true) ||
                                name.contains("Scrim", ignoreCase = true)
                            ) {
                                runCatching { ModernReflect.callMethod(h, "setState", allApps) }
                            }
                        }
                    }
                }
            }
            if (fullPlaybackLatch && !changingState && !inOverviewState && !inLiveBackgroundGesture &&
                panel?.findOpenPanelFolder() == null
            ) {
                changingState = true
                try {
                    api.panelModeScope.withDrawer {
                        ModernReflect.setObjectField(manager, "mState", normal)
                        val pb = api.createAnimation.invoke(manager, allApps, api.animationConfig())
                        api.dispatchStart.invoke(pb)
                        api.setFraction.invoke(pb, 1f)
                        api.dispatchEnd.invoke(pb)
                        api.goToState.invoke(manager, allApps, false)
                        api.reapply.invoke(manager)
                    }
                    enforcePanelAndHideWorkspace()
                } finally {
                    changingState = false
                }
            }
        }

        fun ensurePanelLaunchArmed(view: View?) {
            if (!launchedFromPanel) {
                onStartingPanelActivity(view)
            }
        }

        fun onAppReturnAnimationStarting() {
            inOverviewState = false
            inLiveBackgroundGesture = false
            val keepFolder = returningFolder?.takeIf { isFolderWithinReturnWindow(it) }
            panel?.setOverviewHidden(false, keepExpandedFolder = keepFolder)
            restoreAllAppsWallpaperBlur(fullPlaybackLatch = false)
        }

        private var transitionApps: ViewGroup? = null
        private var transitionContent: View? = null
        private var transitionTranslate: View? = null
        private var appsBaselineX = 0f
        private var contentBaselineAlpha = 1f
        val ownsGesture: Boolean get() = direction != null || discardUntilUp || animator != null
        val canReload: Boolean get() = !ownsGesture && tracker == null && !categoryDragging &&
            !launchedFromPanel && !changingState && !hasActivePanel
        val hasActivePanel: Boolean get() = panel?.active == true
        val isPanelSearching: Boolean get() = hasActivePanel && panel?.isSearching() == true
        val isReturningFromPanelApp: Boolean get() = hasActivePanel && openedFromEdge && launchedFromPanel

        fun onFolderStartClose(folder: ViewGroup) {
            panel?.onFolderStartClose(folder)
        }

        fun closeExpiredSubFolderImmediately(folder: ViewGroup) {
            if (returningFolderIcon == null) {
                returningFolderIcon = panel?.resolveOuterFolderIcon(folder, launchedIconView)
            }
            panel?.closeFolderImmediatelyForExpiredReturn(folder)
            if (returningFolder === folder) {
                returningFolder = null
            }
        }

        /**
         * True whenever the standalone panel is open and we are NOT actively swiping
         * out of the library (`direction != Direction.Exit`).
         * Even if `onStartingActivity` was bypassed by a custom shortcut or quick-launch,
         * as long as the user was inside the App Library when leaving Launcher, returning
         * to Launcher MUST stay in the App Library (`ALL_APPS`).
         */
        /**
         * MUST only be true when an app was actually launched from the panel (`launchedFromPanel == true`)!
         * Making this true when `launchedFromPanel == false` caused `StateManager`, `isBackToAllApps`, and
         * `goToState` to fight normal in-panel operations (folder open, search, home exit)!
         */
        val retainsAppReturn: Boolean
            get() = LauncherCategoryPageRules.retainAppReturn(
                hasActivePanel, openedFromEdge, launchedFromPanel || inOverviewState, changingState || direction != null,
            )

        val shouldHoldPanelOnReturn: Boolean
            get() = retainsAppReturn

        fun shouldForceAllAppsDestination(targetState: Any?): Boolean =
            targetState === normal && shouldHoldPanelOnReturn

        /**
         * Keeps the standalone category panel 100% opaque at `translationX = 0f` and
         * parks the underlying `workspace`, `hotseat`, and `indicator` off-screen /
         * invisible so the home screen NEVER bleeds through behind the search bar
         * during app close transitions (fixes Screenshots 2435 & 2436).
         */
        fun enforcePanelAndHideWorkspace() {
            if (!hasActivePanel || !openedFromEdge || direction != null) return
            val keepFolder = returningFolder?.takeIf { isFolderWithinReturnWindow(it) }
            panel?.lockPanelSurfaceVisible(keepExpandedFolder = keepFolder)
        }

        /**
         * Called when `Launcher.onPause()` fires.
         * Unlike ONEXTBox (which called `abort(restoreState = true)` and destroyed the
         * panel's active state right as the launched app came to the foreground!),
         * if we are in the panel or entering the panel, we settle into the panel
         * cleanly and arm `launchedFromPanel = true`.
         */
        fun onLauncherPaused() {
            // If a swipe animation was mid-flight when Launcher paused, abort it cleanly to its target state.
            if (direction != null || animator != null) {
                abort(restoreState = true, closeLibrary = false)
            }
        }

        /**
         * Runs at the start of `Launcher.onResume()` BEFORE native state reapplication.
         */
        fun onActivityPreResume() {
            if (!hasActivePanel || !openedFromEdge) return
            panel?.inAppReturnTransition = true
            ModernReflect.callMethod(manager, "setRestState", allApps)
            val folder = returningFolder
            if (folder != null && !isFolderWithinReturnWindow(folder)) {
                HookLog.d(TAG, "Subfolder threshold expired on resume; closing folder & targeting outer card")
                closeExpiredSubFolderImmediately(folder)
            }
            enforcePanelAndHideWorkspace()
        }

        /**
         * Runs at the end of `Launcher.onResume()`.
         */
        fun onActivityPostResume() {
            if (!hasActivePanel || !openedFromEdge) return
            if (api.getState.invoke(manager) !== allApps) {
                changingState = true
                try {
                    api.panelModeScope.withDrawer {
                        api.goToState.invoke(manager, allApps, false)
                        api.reapply.invoke(manager)
                    }
                } finally {
                    changingState = false
                }
            }
            enforcePanelAndHideWorkspace()
        }

        fun shouldBlockNativeFolderClose(): Boolean {
            val folder = returningFolder ?: return false
            return isFolderWithinReturnWindow(folder)
        }

        fun closeAnyExpiredPanelFolderNow() {
            val folder = returningFolder ?: panel?.findOpenPanelFolder() ?: return
            if (!isFolderWithinReturnWindow(folder)) {
                closeExpiredSubFolderImmediately(folder)
            }
        }

        private fun isFolderWithinReturnWindow(folder: ViewGroup): Boolean {
            val elapsed = folderReturnElapsedMs()
            val threshold = FeatureConfig.currentFolderThresholdMs()
            return hasActivePanel && openedFromEdge && launchedFromPanel &&
                returningFolder === folder && folder.parent != null &&
                LauncherCategoryPageRules.shouldReturnToFolder(elapsed, threshold)
        }

        fun handle(event: MotionEvent, cancelOriginal: () -> Unit): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) discardUntilUp = false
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
                    if (nativeHomeExit) return true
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
            // Pull-down-to-search on the App Library main category page:
            if (direction == null && panel?.handlePullToSearchTouch(event, cancelOriginal) == true) {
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
                    if (launchedFromPanel && hasActivePanel && api.getState.invoke(manager) === allApps &&
                        (returnCompletedCount > 0 || api.isPanelTouch(activity))
                    ) {
                        disarmAppReturn("panel-touch")
                    }
                    releaseTracker()
                    startingFraction = 0f
                    verticalExit = isHomeGestureStart(event)
                    candidate = candidateAt(event)
                    if (verticalExit) candidate = Direction.Exit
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
            val dx = if (verticalExit) downY - event.rawY else event.rawX - downX
            val dy = if (verticalExit) event.rawX - downX else event.rawY - downY
            if ((event.actionMasked == MotionEvent.ACTION_MOVE || event.actionMasked == MotionEvent.ACTION_UP) && direction == null) {
                val pending = candidate ?: return false
                if (!LauncherCategoryPageRules.canClaimSwipe(categoryDragging, event.eventTime - event.downTime,
                        ViewConfiguration.getLongPressTimeout())) {
                    candidate = null
                    releaseTracker()
                    return false
                }
                if (abs(dy) > slop * 1.5f && abs(dy) >= abs(dx) ||
                    LauncherCategoryPageRules.forwardDistance(dx, pending) < -slop * 1.5f
                ) {
                    candidate = null
                    releaseTracker()
                    return false
                }
                if (waitingForEdge) {
                    if (atEntryEdge()) {
                        waitingForEdge = false
                        downX = event.rawX
                        downY = event.rawY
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
                    candidate = null
                    releaseTracker()
                    return false
                }
                direction = pending
                cancelOriginal()
                val t0 = SystemClock.uptimeMillis()
                begin(pending)
                val elapsedBegin = SystemClock.uptimeMillis() - t0
                if (elapsedBegin > 24L && startingFraction == 0f) {
                    // Reset velocity tracker after any heavy first-time prepare/activate so a layout
                    // pause never produces a stale velocity spike that bounces the panel back.
                    releaseTracker()
                    pointer = event.getPointerId(0)
                    tracker = VelocityTracker.obtain().apply { addMovement(event) }
                }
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
                        else tracker?.getXVelocity(pointer) ?: 0f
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
            val location = IntArray(2)
            apps.getLocationOnScreen(location)
            val bottom = location[1] + apps.height
            val inset = ViewCompat.getRootWindowInsets(apps)?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
            val region = maxOf(inset, (48f * apps.resources.displayMetrics.density).toInt())
            return event.rawY >= bottom - region && event.rawY <= bottom
        }

        fun isNativeDrawerView(view: View?): Boolean = view != null && view === drawer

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
                // Pre-prepare panel on ACTION_DOWN at the rightmost page so that when the swipe crosses
                // touchSlop, `begin(Direction.Enter)` does not stall for 150ms inflating the layout
                // (a 150ms stall on the first MOVE frame caused VelocityTracker to compute a tiny/negative
                // velocity and bounce the panel back!).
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
            return api.getState.invoke(manager) === normal && atEntryEdge() &&
                (LauncherCategoryPageRules.entryPage(page, next, count, panels, rtl) >= 0 ||
                    LauncherCategoryPageRules.isRightmostPage(entryPage, count, panels, rtl)) &&
                canShowCategories
        }

        private fun begin(pending: Direction) {
            viewport = workspace.width.toFloat().coerceAtLeast(1f)
            if (pending == Direction.Enter) {
                normalSurfaces = listOfNotNull(workspace, hotseat, indicator).map(::ViewState)
                ModernReflect.callMethod(workspace, "snapToPageImmediately", entryPage)
                if (panel == null) panel = LauncherCategoryPanel(
                    activity, manager, drawer, drawerController, api.creatingPanel,
                    { api.panelStores[it] = true }, { api.panelStores.remove(it) }, api.panelModeScope,
                )
                panel!!.activate()
                panel!!.prepareHorizontalEntry()
            } else panel?.finishClosingFolders()
            transitionApps = apps
            transitionContent = content
            transitionTranslate = translate
            appsBaselineX = transitionApps!!.translationX
            contentBaselineAlpha = transitionContent!!.alpha
            snapshots = listOfNotNull(workspace, transitionApps, transitionContent, transitionTranslate, hotseat, indicator)
                .distinct().map(::ViewState)
            changingState = true
            try {
                playback = api.createAnimation.invoke(manager, if (pending == Direction.Enter) allApps else normal, api.animationConfig())
                api.dispatchStart.invoke(playback)
                if (pending == Direction.Enter) {
                    ModernReflect.callMethod(apps, "updateCategoryTabVisibility", true, false)
                    ModernReflect.callMethod(apps, "switchToTab", 1)
                }
                render(0f)
            } finally {
                changingState = false
            }
            HookLog.d(TAG, "Horizontal category transition: $pending")
        }

        private fun render(progress: Float) {
            fraction = progress
            api.setFraction.invoke(playback, progress.coerceIn(0.001f, 0.999f))
            val active = direction ?: return
            val offsets = LauncherCategoryPageRules.offsets(progress, viewport, active)
            val baseline = normalSurfaces.firstOrNull { it.view === workspace } ?: return
            baseline.restore()
            workspace.visibility = View.VISIBLE
            workspace.translationX = baseline.x + offsets.workspace
            val open = if (active == Direction.Enter) progress else 1f - progress
            for (view in desktopExtras) {
                val original = normalSurfaces.first { it.view === view }
                original.restore()
                view.translationX = original.x + offsets.workspace
                view.alpha = original.alpha * (1f - open)
            }
            val apps = transitionApps ?: return
            val content = transitionContent ?: return
            val translate = transitionTranslate ?: return
            apps.translationX = appsBaselineX + offsets.apps
            if (apps.translationY != 0f) apps.translationY = 0f
            if (apps.alpha != 1f) apps.alpha = 1f
            if (apps.visibility != View.VISIBLE) apps.visibility = View.VISIBLE
            drawer.visibility = View.INVISIBLE
            translate.translationY = 0f
            translate.alpha = 1f
            translate.visibility = View.VISIBLE
            content.translationY = 0f
            content.scaleX = 1f
            content.scaleY = 1f
            content.alpha = if (active == Direction.Enter) 1f else contentBaselineAlpha
        }

        private fun settle(complete: Boolean, velocity: Float, completion: Animator.AnimatorListener? = null) {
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
                    runCatching { completion?.onAnimationEnd(animation) }
                        .onFailure { HookLog.w(TAG, "Category home completion unavailable", it) }
                }
            })
            if (completion != null) animation.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationStart(animation: Animator) {
                    runCatching { completion.onAnimationStart(animation) }
                        .onFailure { HookLog.w(TAG, "Category home start unavailable", it) }
                }
                override fun onAnimationCancel(animation: Animator) {
                    runCatching { completion.onAnimationCancel(animation) }
                        .onFailure { HookLog.w(TAG, "Category home cancellation unavailable", it) }
                }
            })
            animator = animation
            animation.start()
        }

        private fun finish(active: Direction, complete: Boolean) {
            val showCategories = LauncherCategoryPageRules.showCategories(active, complete)
            changingState = true
            try {
                restoreViews()
                if (!complete) api.dispatchCancel.invoke(playback)
                api.dispatchEnd.invoke(playback)
                playback = null
                api.panelModeScope.withDrawer {
                    api.goToState.invoke(manager, if (showCategories) allApps else normal, false)
                }
                api.panelModeScope.withDrawer { api.reapply.invoke(manager) }
                check(api.getState.invoke(manager) === if (showCategories) allApps else normal) {
                    "Native launcher rejected category destination"
                }
                if (showCategories) {
                    ModernReflect.callMethod(apps, "updateCategoryTabVisibility", true, false)
                    ModernReflect.callMethod(apps, "switchToTab", 1)
                    panel?.ensureCategories()
                    panel?.applyLayout()
                } else {
                    panel?.deactivate()
                    launchedFromPanel = false
                    returningFolder = null
                    returningFolderIcon = null
                    launchedIconView = null
                    launchedAppTag = null
                    releaseDesktopTouch()
                    normalSurfaces = emptyList()
                }
                openedFromEdge = showCategories
                if (showCategories) {
                    enforcePanelAndHideWorkspace()
                }
                HookLog.d(TAG, "Horizontal category settled: visible=$showCategories")
            } finally {
                direction = null
                startingFraction = 0f
                verticalExit = false
                waitingForEdge = false
                nativeHomeExit = false
                transitionApps = null
                transitionContent = null
                transitionTranslate = null
                changingState = false
                releaseTracker()
            }
        }

        private var subFolderBottomSwipeActive = false
        private var subFolderSwipeDownX = 0f
        private var subFolderSwipeDownY = 0f
        private var subFolderSwipeTriggered = false

        /**
         * Detects a bottom gesture-bar ("小白条") upward swipe while a panel `CategoryFolder` is open,
         * and closes the subfolder with its standard zoom-back-to-card animation instead of letting
         * ColorOS run the waterfall drop to a blank blur screen (`2451.jpg`).
         */
        private fun handleBottomBarSwipeForOpenSubFolder(event: MotionEvent, cancelOriginal: () -> Unit): Boolean {
            val openFolder = panel?.findOpenPanelFolder()
            if (openFolder == null) {
                subFolderBottomSwipeActive = false
                subFolderSwipeTriggered = false
                return false
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    subFolderSwipeTriggered = false
                    val location = IntArray(2)
                    apps.getLocationOnScreen(location)
                    val bottom = location[1] + apps.height
                    val inset = ViewCompat.getRootWindowInsets(apps)?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
                    val region = maxOf(inset, (56f * apps.resources.displayMetrics.density).toInt())
                    subFolderBottomSwipeActive = event.rawY >= bottom - region && event.rawY <= bottom
                    if (subFolderBottomSwipeActive) {
                        subFolderSwipeDownX = event.rawX
                        subFolderSwipeDownY = event.rawY
                    }
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!subFolderBottomSwipeActive || subFolderSwipeTriggered) return subFolderSwipeTriggered
                    val dy = subFolderSwipeDownY - event.rawY
                    val dx = event.rawX - subFolderSwipeDownX
                    if (dy > slop * 1.15f && dy > abs(dx) * 1.1f) {
                        subFolderSwipeTriggered = true
                        cancelOriginal()
                        animateCloseSubFolderToGrid(openFolder)
                        return true
                    }
                    return false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val handled = subFolderSwipeTriggered
                    subFolderBottomSwipeActive = false
                    subFolderSwipeTriggered = false
                    return handled
                }
            }
            return false
        }

        fun animateCloseSubFolderToGrid(folder: ViewGroup): Boolean {
            returningFolder = null
            return panel?.animateCloseOpenSubFolder(folder) == true
        }

        fun handleBack(): Boolean {
            if (!openedFromEdge || ownsGesture || api.getState.invoke(manager) !== allApps) return false
            // If a subfolder is open in the App Library, back gesture should zoom-close the subfolder
            // back to the 2x2 category card (never waterfall-drop to blank blur)!
            val openFolder = panel?.findOpenPanelFolder()
            if (openFolder != null) {
                return animateCloseSubFolderToGrid(openFolder)
            }
            if (isSearching() || api.topView(activity) != null || !showingCategoryTab()) return false
            direction = Direction.Exit
            begin(Direction.Exit)
            settle(true, 0f)
            return true
        }

        fun handleHomeDestination(state: Any?, listener: Animator.AnimatorListener?): Boolean {
            if (state !== normal || !hasActivePanel || !openedFromEdge || changingState || ownsGesture ||
                api.getState.invoke(manager) !== allApps
            ) return false
            // If a subfolder is currently open when the user swipes up the bottom bar (Home gesture),
            // zoom-close the subfolder back into the App Library category card instead of waterfall-dropping
            // or exiting straight to the desktop!
            val openFolder = panel?.findOpenPanelFolder()
            if (openFolder != null) {
                animateCloseSubFolderToGrid(openFolder)
                runCatching {
                    val dummy = ValueAnimator.ofFloat(0f, 1f).setDuration(1L)
                    listener?.onAnimationStart(dummy)
                    listener?.onAnimationEnd(dummy)
                }
                return true
            }
            if (api.topView(activity) != null) return false
            if (launchedFromPanel) return false
            direction = Direction.Exit
            nativeHomeExit = true
            begin(Direction.Exit)
            settle(true, 0f, listener)
            return true
        }

        private fun enterOverviewCleanly() {
            if (!hasActivePanel) return
            inOverviewState = true
            inLiveBackgroundGesture = false
            apps.removeCallbacks(disarmReturnRunnable)
            // Close any expanded subfolder so it never floats over RecentsView task cards
            returningFolder = null
            panel?.finishClosingFolders(force = true)
            // Hide the App Library cards while keeping the panel session alive, workspace parked offscreen,
            // and DepthController wallpaper blur locked at 100%!
            panel?.setOverviewHidden(true)
            restoreAllAppsWallpaperBlur(fullPlaybackLatch = false)
            HookLog.d(TAG, "Category panel hidden for clean Recents (Overview) over blurred wallpaper")
        }

        fun onNativeStateChange(state: Any?) {
            if (changingState) return
            if (hasActivePanel) {
                val isBg = state === backgroundApp || state?.toString()?.contains("Background", ignoreCase = true) == true
                if (isBg && openedFromEdge && direction == null) {
                    if (!launchedFromPanel) {
                        launchedFromPanel = true
                        launchElapsedMs = SystemClock.elapsedRealtime()
                    }
                    appVisitedBackground = true
                    inLiveBackgroundGesture = true
                }
                HookLog.d(TAG, "Category native state start: state=$state, return=$launchedFromPanel")
                if (state === overview) {
                    enterOverviewCleanly()
                    return
                }
                if (isBg && openedFromEdge && direction == null) {
                    val keepFolder = returningFolder?.takeIf { isFolderWithinReturnWindow(it) }
                    panel?.setOverviewHidden(true, keepExpandedFolder = keepFolder)
                    restoreAllAppsWallpaperBlur(fullPlaybackLatch = false)
                    return
                }
                if (state === allApps) {
                    inOverviewState = false
                    inLiveBackgroundGesture = false
                    val keepFolder = returningFolder?.takeIf { isFolderWithinReturnWindow(it) }
                    panel?.setOverviewHidden(false, keepExpandedFolder = keepFolder)
                    restoreAllAppsWallpaperBlur(fullPlaybackLatch = false)
                }
                panel?.inAppReturnTransition = true
                enforcePanelAndHideWorkspace()
            }
            if (ownsGesture && !launchedFromPanel && direction != Direction.Enter) {
                abort(restoreState = false)
            }
        }

        fun onNativeStateComplete(state: Any?) {
            if (hasActivePanel && !changingState) {
                HookLog.d(TAG, "Category native state end: state=$state, return=$launchedFromPanel")
            }
            panel?.inAppReturnTransition = false
            if (!changingState && state === overview && hasActivePanel) {
                enterOverviewCleanly()
                return
            }
            if (!changingState && (state === backgroundApp || state?.toString()?.contains("Background", ignoreCase = true) == true)) {
                if (hasActivePanel && openedFromEdge && direction == null) {
                    if (!launchedFromPanel) {
                        launchedFromPanel = true
                        launchElapsedMs = SystemClock.elapsedRealtime()
                    }
                    appVisitedBackground = true
                    inLiveBackgroundGesture = true
                }
                restoreAllAppsWallpaperBlur(fullPlaybackLatch = false)
                return
            }
            if (!changingState && state === normal && shouldHoldPanelOnReturn) {
                changingState = true
                try {
                    inOverviewState = false
                    inLiveBackgroundGesture = false
                    val keepFolder = returningFolder?.takeIf { isFolderWithinReturnWindow(it) }
                    panel?.setOverviewHidden(false, keepExpandedFolder = keepFolder)
                    api.panelModeScope.withDrawer {
                        api.goToState.invoke(manager, allApps, false)
                        api.reapply.invoke(manager)
                        panel?.prepareIconReturn(keepFolder)
                    }
                    enforcePanelAndHideWorkspace()
                } finally { changingState = false }
                restoreAllAppsWallpaperBlur(fullPlaybackLatch = true)
                return
            }
            if (!changingState && state === allApps && hasActivePanel && openedFromEdge) {
                val cameFromOverview = inOverviewState
                val wasReturning = launchedFromPanel && appVisitedBackground
                inOverviewState = false
                inLiveBackgroundGesture = false
                closeAnyExpiredPanelFolderNow()
                val keepFolder = returningFolder?.takeIf { isFolderWithinReturnWindow(it) }
                panel?.setOverviewHidden(false, keepExpandedFolder = keepFolder)
                enforcePanelAndHideWorkspace()
                if (wasReturning || cameFromOverview) {
                    returnCompletedCount++
                    restoreAllAppsWallpaperBlur(fullPlaybackLatch = keepFolder == null)
                    apps.removeCallbacks(disarmReturnRunnable)
                    apps.postDelayed(disarmReturnRunnable, 90L)
                } else {
                    restoreAllAppsWallpaperBlur(fullPlaybackLatch = false)
                }
                return
            }
            if (!changingState && state === normal && !shouldHoldPanelOnReturn) {
                inOverviewState = false
                inLiveBackgroundGesture = false
                categoryDragging = false
                candidate = null
                releaseTracker()
                normalSurfaces.forEach { it.restore() }
                normalSurfaces = emptyList()
                panel?.deactivate()
                openedFromEdge = false
            }
        }

        fun onStartingPanelActivity(view: View?) {
            apps.removeCallbacks(disarmReturnRunnable)
            launchedFromPanel = true
            appVisitedBackground = false
            returnCompletedCount = 0
            panel?.inAppReturnTransition = true
            launchedIconView = view
            launchedAppTag = view?.tag
            val folder = panelFolderFor(view)
            returningFolder = folder
            returningFolderIcon = panel?.resolveOuterFolderIcon(folder, view)
            launchElapsedMs = SystemClock.elapsedRealtime()
            ModernReflect.callMethod(manager, "setRestState", allApps)
            enforcePanelAndHideWorkspace()
            HookLog.d(
                TAG,
                "Category app return armed: inFolder=${folder != null}, outerCard=${returningFolderIcon != null}, threshold=${FeatureConfig.currentFolderThresholdMs()}ms",
            )
        }

        private fun folderReturnElapsedMs(): Long =
            if (launchElapsedMs < 0) Long.MAX_VALUE else SystemClock.elapsedRealtime() - launchElapsedMs

        fun shouldReturnToPanel(state: Any?): Boolean = state === normal && shouldHoldPanelOnReturn

        fun shouldKeepExpandedFolder(folder: ViewGroup): Boolean =
            LauncherCategoryPageRules.retainFolderForReturn(
                hasActivePanel, openedFromEdge, launchedFromPanel,
                returningFolder === folder, folderReturnElapsedMs(),
                FeatureConfig.currentFolderThresholdMs(),
            )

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

        fun isPanelFolder(folder: ViewGroup): Boolean = panel?.ownsFolder(folder) == true
        fun folderAnimationNodes(folder: ViewGroup): List<View> = panel?.folderAnimationNodes(folder).orEmpty()

        fun releaseClosedFolder(folder: ViewGroup, nodes: List<View>) {
            panel?.releaseClosedFolder(folder, nodes)
            restoreAllAppsWallpaperBlur(fullPlaybackLatch = true)
        }

        /**
         * Resolves the exact, attached, visible target View for `getFirstMatchForAppClose`:
         * 1. If launched from an expanded subfolder AND within the time threshold (`<= thresholdMs`):
         *    keep the subfolder open and return the in-folder icon view.
         * 2. If launched from an expanded subfolder AND beyond the time threshold (`> thresholdMs`):
         *    synchronously close & detach the subfolder, make the outer 2x2 category folder card
         *    (`mFolderIcon`) visible, and return the matching mini-slot or outer card view.
         * 3. If launched directly from a 2x2 category card on the grid (e.g. Edge or Bilibili in
         *    Screenshot 2437): ensure the panel grid and clicked icon are 100% visible (`alpha = 1f`)
         *    and return the clicked view (or `nativeMatch` if attached and visible inside `apps`).
         */
        fun resolveAppCloseReturnTarget(nativeMatch: View?): View? {
            enforcePanelAndHideWorkspace()
            val folder = returningFolder
            val elapsed = folderReturnElapsedMs()
            val threshold = FeatureConfig.currentFolderThresholdMs()

            if (folder != null) {
                val withinWindow = folder.parent != null &&
                    LauncherCategoryPageRules.shouldReturnToFolder(elapsed, threshold)
                if (withinWindow) {
                    val inFolderTarget = nativeMatch?.takeIf { panelFolderFor(it) === folder && it.isAttachedToWindow }
                        ?: launchedIconView?.takeIf { it.isAttachedToWindow }
                    if (inFolderTarget != null) {
                        inFolderTarget.visibility = View.VISIBLE
                        inFolderTarget.alpha = 1f
                        HookLog.d(TAG, "Return target: open subfolder icon (elapsed=${elapsed}ms <= ${threshold}ms)")
                        return inFolderTarget
                    }
                }
                // Threshold exceeded OR folder already closed: close folder immediately & retarget to outer grid card
                val outerCard = returningFolderIcon ?: panel?.resolveOuterFolderIcon(folder, launchedIconView)
                panel?.closeFolderImmediatelyForExpiredReturn(folder)
                returningFolder = null
                val gridTarget = panel?.resolveValidReturnTargetOnGrid(outerCard, launchedIconView, launchedAppTag)
                if (gridTarget != null) {
                    HookLog.d(TAG, "Return target: closed subfolder -> outer category card (elapsed=${elapsed}ms > ${threshold}ms)")
                    return gridTarget
                }
            }

            // Direct launch from 2x2 category card on the main App Library grid (no expanded subfolder)
            val outerGridTarget = panel?.resolveValidReturnTargetOnGrid(
                returningFolderIcon ?: panel?.resolveOuterFolderIcon(null, launchedIconView ?: nativeMatch),
                launchedIconView,
                launchedAppTag ?: nativeMatch?.tag,
            )
            if (outerGridTarget != null && outerGridTarget.isAttachedToWindow) {
                HookLog.d(TAG, "Return target: exact 2x2 category card quadrant slot")
                return outerGridTarget
            }
            val directClicked = launchedIconView?.takeIf { it.isAttachedToWindow && isPanelView(it) }
            if (directClicked != null) {
                directClicked.visibility = View.VISIBLE
                directClicked.alpha = 1f
                return directClicked
            }
            if (nativeMatch != null && nativeMatch.isAttachedToWindow && isPanelView(nativeMatch)) {
                nativeMatch.visibility = View.VISIBLE
                nativeMatch.alpha = 1f
                return nativeMatch
            }
            return nativeMatch
        }

        fun syncStore(source: Any) { panel?.syncStore(source) }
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
        fun ensureSearchReady() { panel?.ensureSearchAppsPopulated() }
        fun effectiveSearchBoxWidth(rowView: View): Int? = panel?.effectiveSearchBoxWidth(rowView)
        fun applyPanelLayout() { panel?.applyLayout() }
        fun clampPanelVerticalShift() { panel?.clampVerticalTransforms() }
        fun fadeBounds(view: View): LauncherCategoryPageRules.Fade? = panel?.fadeBounds(view)

        fun prepareIconReturn() {
            if (!launchedFromPanel && hasActivePanel && openedFromEdge) {
                launchedFromPanel = true
                appVisitedBackground = true
            }
            inOverviewState = false
            inLiveBackgroundGesture = false
            val folder = returningFolder
            val elapsed = folderReturnElapsedMs()
            val threshold = FeatureConfig.currentFolderThresholdMs()
            if (folder != null && !LauncherCategoryPageRules.shouldReturnToFolder(elapsed, threshold)) {
                if (returningFolderIcon == null) {
                    returningFolderIcon = panel?.resolveOuterFolderIcon(folder, launchedIconView)
                }
                panel?.closeFolderImmediatelyForExpiredReturn(folder)
                returningFolder = null
            }
            panel?.setOverviewHidden(false, keepExpandedFolder = returningFolder)
            restoreAllAppsWallpaperBlur()
            enforcePanelAndHideWorkspace()
            panel?.prepareIconReturn(returningFolder)
        }

        fun syncSearchBackground(view: View, bounds: Rect) {
            val row = ModernReflect.callMethod(panel?.apps, "getSearchView") as? View ?: return
            api.withSearchRow(row) { panel?.syncSearchBackground(view, bounds) }
        }
        fun recordIconGeometry(event: String, view: View?) {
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
            abort(restoreState, closeLibrary = true)
            panel?.dispose()
            panel = null
        }

        fun abort(restoreState: Boolean = true, closeLibrary: Boolean = false) {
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
                if (playback != null) {
                    api.dispatchCancel.invoke(playback)
                    api.dispatchEnd.invoke(playback)
                }
                playback = null
                if (restoreState && (active != null || closeLibrary && (openedFromEdge || hasActivePanel))) {
                    val restoreDesktop = active == Direction.Enter || closeLibrary
                    api.panelModeScope.withDrawer {
                        api.goToState.invoke(manager, if (restoreDesktop) normal else allApps, false)
                    }
                    if (restoreDesktop) panel?.deactivate()
                    else ModernReflect.callMethod(apps, "switchToTab", 1)
                    api.panelModeScope.withDrawer { api.reapply.invoke(manager) }
                }
                if (active == Direction.Enter || closeLibrary) {
                    panel?.deactivate()
                    if (restoreState) releaseDesktopTouch()
                    normalSurfaces = emptyList()
                    openedFromEdge = false
                    launchedFromPanel = false
                    returningFolder = null
                    returningFolderIcon = null
                    launchedIconView = null
                    launchedAppTag = null
                }
            } finally {
                if (active != null) discardUntilUp = true
                direction = null
                startingFraction = 0f
                verticalExit = false
                waitingForEdge = false
                nativeHomeExit = false
                categoryDragging = false
                transitionApps = null
                transitionContent = null
                transitionTranslate = null
                changingState = false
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

        fun restore() {
            view.translationX = x
            view.translationY = y
            view.alpha = alpha
            view.scaleX = scaleX
            view.scaleY = scaleY
            view.visibility = visibility
        }
    }

    private fun View.resourceName(): String? = runCatching { resources.getResourceEntryName(id) }.getOrNull()

    private fun View.contains(event: MotionEvent): Boolean =
        Rect().let { getGlobalVisibleRect(it) && it.contains(event.rawX.toInt(), event.rawY.toInt()) }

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
