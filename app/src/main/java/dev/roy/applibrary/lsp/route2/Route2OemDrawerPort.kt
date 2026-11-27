package dev.roy.applibrary.lsp.route2

import android.animation.Animator
import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import dev.roy.applibrary.lsp.screenVisibleRect

/** Uninstalled laboratory adapter. It can request the original default drawer page only, and
 * never creates playback, rewrites mode, owns touch, selects a tab, or resets OEM state. */
internal class Route2OemDrawerPort private constructor(
    private val activity: Activity,
    private val api: Api,
    /** Supplied by a future explicit same-window lab harness; no BuildConfig/setting defaults. */
    private val authorized: () -> Boolean,
) : Route2DrawerCommit.Host {
    private val manager = requireNotNull(api.getManager.invoke(activity))
    private val decor = activity.window.decorView
    private val windowToken = requireNotNull(decor.windowToken)
    private val ui = Handler(Looper.getMainLooper())
    private var watch: Watch? = null
    private var registering = false

    override fun evidence(): Route2DrawerCommit.Evidence {
        checkMain()
        val initialSequence = sequence()
        val currentManager = requireNotNull(api.getManager.invoke(activity))
        val container = api.getDrawer.invoke(activity) as View
        val controller = requireNotNull(api.getController.invoke(activity))
        val store = requireNotNull(api.getStore.invoke(container))
        val modeManager = requireNotNull(api.getModeManager.invoke(null))
        val modeId = requireNotNull(api.modeImplementation.get(modeManager))
        val modeValue = requireNotNull(api.currentMode.invoke(modeManager))
        val mode = when {
            api.changingMode.invoke(modeManager) != false -> Route2DrawerCommit.Mode.Changing
            api.drawerMode.invoke(modeManager) == true && api.standardMode.invoke(modeManager) == false &&
                api.simpleMode.invoke(modeManager) == false -> Route2DrawerCommit.Mode.Drawer
            api.standardMode.invoke(modeManager) == true -> Route2DrawerCommit.Mode.Standard
            else -> Route2DrawerCommit.Mode.Unknown
        }
        val rawState = api.getState.invoke(currentManager)
        val state = when {
            rawState === api.normal -> Route2DrawerCommit.NativeState.Normal
            rawState === api.allApps -> Route2DrawerCommit.NativeState.AllApps
            else -> Route2DrawerCommit.NativeState.Other
        }
        val active = authorized() && !activity.isFinishing && !activity.isDestroyed &&
            activity.window.decorView === decor && decor.isAttachedToWindow && decor.windowToken === windowToken &&
            decor.windowVisibility == View.VISIBLE && activity.hasWindowFocus() && currentManager === manager &&
            container.isAttachedToWindow && container.windowToken === windowToken
        val insets = decor.rootWindowInsets
        val noOverlay = active && insets != null && !insets.isVisible(WindowInsets.Type.ime()) &&
            api.loading.invoke(activity) == false && api.selecting.invoke(activity) == false &&
            api.dragging.invoke(api.getDrag.invoke(activity)) == false &&
            api.topOpen.invoke(null, activity) == null && api.attachedCategory.invoke(null, activity) == null &&
            api.searching.invoke(container) == false && api.colorMode.invoke(container) == false &&
            api.searchAnimating.invoke(container) == false && api.colorAnimating.invoke(container) == false
        val result = Route2DrawerCommit.Evidence(
            window = windowToken, surface = NativeSurface(container, controller, store), modeIdentity = modeId,
            mode = mode, state = state,
            stable = state != Route2DrawerCommit.NativeState.Other && api.isStable.invoke(currentManager, rawState) == true,
            idle = noOverlay && api.inTransition.invoke(currentManager) == false && api.userControlled.invoke(currentManager) == false,
            activeWindow = active,
            actualViewVisible = active && state == Route2DrawerCommit.NativeState.AllApps &&
                api.expanded.invoke(controller) == true && container.isShown && container.alpha > 0f &&
                container.screenVisibleRect() != null,
            sequence = initialSequence,
        )
        check(api.getManager.invoke(activity) === currentManager && api.getDrawer.invoke(activity) === container &&
            api.getController.invoke(activity) === controller && api.getStore.invoke(container) === store &&
            api.modeImplementation.get(modeManager) === modeId && api.currentMode.invoke(modeManager) === modeValue &&
            api.getState.invoke(currentManager) === rawState && api.changingMode.invoke(modeManager) == false &&
            sequence() == initialSequence)
        return result
    }

    override fun observe(request: Route2DrawerCommit.Request, listener: Route2DrawerCommit.Listener): Route2DrawerCommit.Registration {
        checkMain()
        check(watch == null && !registering)
        registering = true
        try {
            val observation = Watch(request, listener, evidence())
            check(watch == null)
            watch = observation
            return Route2DrawerCommit.Registration { observation.close() }
        } finally {
            registering = false
        }
    }

    override fun requestEnter(request: Route2DrawerCommit.Request) {
        checkMain()
        val observing = checkNotNull(watch?.takeIf { it.request === request && it.expectedSequence == null })
        val now = evidence()
        check(watch === observing && now.activeWindow && now.mode == Route2DrawerCommit.Mode.Drawer &&
            now.state == Route2DrawerCommit.NativeState.Normal && now.stable && now.idle &&
            now.modeIdentity === observing.source.modeIdentity && now.surface.hasSameIdentity(observing.source.surface))
        // The no-animation branch sends onAnimationEnd(null), with no request-owned animator.
        check(ValueAnimator.areAnimatorsEnabled())
        check(now.sequence == observing.source.sequence && now.sequence != Long.MAX_VALUE && sequence() == now.sequence)
        observing.expectedSequence = now.sequence + 1
        api.goToState.invoke(manager, api.allApps, true, 0L, observing.callbacks)
    }

    private fun checkMain() = check(Looper.myLooper() === Looper.getMainLooper())
    private fun sequence() = api.sequence.invoke(manager) as Long

    private inner class Watch(
        val request: Route2DrawerCommit.Request,
        private val listener: Route2DrawerCommit.Listener,
        val source: Route2DrawerCommit.Evidence,
    ) {
        var expectedSequence: Long? = null
        private var animator: AnimatorSet? = null
        private var endProbe: Runnable? = null

        val callbacks = Route2NullableAnimatorCallbacks(::started, ::cancelled, ::ended)

        private fun started(animation: Animator?) = guarded {
            if (animation !is AnimatorSet || animator != null || expectedSequence != sequence()) {
                ambiguous()
            } else {
                animator = animation
                listener.started(Route2DrawerCommit.Event(request, animation, evidence()))
            }
        }

        private fun cancelled(animation: Animator?) = guarded {
            listener.completed(
                Route2DrawerCommit.Event(request, animation ?: request, source), Route2DrawerCommit.Completion.Cancelled,
            )
        }

        private fun ended(animation: Animator?) = guarded {
            val exact = animator
            if (exact == null || animation !== exact || endProbe != null) {
                ambiguous()
            } else {
                // StateManager can clear its current animation after listener callbacks unwind.
                val checkEnd = Runnable { guarded {
                    if (expectedSequence != sequence()) ambiguous() else listener.completed(
                        Route2DrawerCommit.Event(request, exact, evidence()), Route2DrawerCommit.Completion.VerifiedSuccess,
                    )
                } }
                endProbe = checkEnd
                if (!ui.post(checkEnd)) ambiguous()
            }
        }

        private fun ambiguous() {
            listener.completed(Route2DrawerCommit.Event(request, animator ?: request, source), Route2DrawerCommit.Completion.Ambiguous)
        }

        private fun guarded(action: () -> Unit) {
            if (Looper.myLooper() !== Looper.getMainLooper()) {
                // An unexpected thread cannot own UI state or prove a result.
                ui.post { if (watch === this) ambiguous() }
                return
            }
            if (watch !== this) return
            Route2CallbackBoundary.sideEffect({ if (watch === this) ambiguous() }, action)
        }

        fun close() {
            checkMain()
            if (watch !== this) return
            watch = null
            endProbe?.let(ui::removeCallbacks)
            endProbe = null
            val ownedCallback = callbacks
            animator?.let { exact -> ui.post { exact.removeListener(ownedCallback) } }
            animator = null
        }
    }

    private class Api(loader: ClassLoader, launcher: Class<*>) {
        private val stateManager = loader.loadClass("com.android.launcher3.statemanager.StateManager")
        private val state = loader.loadClass("com.android.launcher3.LauncherState")
        private val baseState = loader.loadClass("com.android.launcher3.statemanager.BaseState")
        private val modes = loader.loadClass("com.android.launcher.mode.LauncherModeManager")
        private val container = loader.loadClass("com.android.launcher3.allapps.OplusLauncherAllAppsContainerView")
        private val controller = loader.loadClass("com.android.launcher3.allapps.OplusAllAppsTransitionController")
        private val floating = loader.loadClass("com.android.launcher3.AbstractFloatingView")
        private val activityContext = loader.loadClass("com.android.launcher3.views.ActivityContext")
        val normal = requireNotNull(state.getField("NORMAL").get(null))
        val allApps = requireNotNull(state.getField("ALL_APPS").get(null))
        val getManager = launcher.getMethod("getStateManager")
        val getDrawer = launcher.getMethod("getAppsView")
        val getController = launcher.getMethod("getAllAppsController")
        val getStore = container.getMethod("getAppsStore")
        val getDrag = launcher.getMethod("getDragController")
        val dragging = getDrag.returnType.getMethod("isDragging")
        val loading = launcher.getMethod("isWorkspaceLoading")
        val selecting = launcher.getMethod("isAllAppsViewInSelectState")
        val topOpen = floating.getMethod("getTopOpenView", activityContext)
        val attachedCategory = floating.getMethod("getAnyCategory", activityContext)
        val searching = container.getMethod("hasEnterSearchMode")
        val colorMode = container.getMethod("hasEnterColorMode")
        val searchAnimating = container.getMethod("searchBackgroundAnimationsRunning")
        val colorAnimating = container.getMethod("isEnterColorModeAnimationRunning")
        val expanded = controller.getMethod("isAllAppsExpanded")
        val modeImplementation = modes.getDeclaredField("mAbsLauncherMode").apply { isAccessible = true }
        val getModeManager = modes.getMethod("getInstance")
        val currentMode = modes.getMethod("getCurLauncherMode")
        val changingMode = modes.getMethod("isChangingMode")
        val drawerMode = modes.getMethod("isInDrawerMode")
        val standardMode = modes.getMethod("isStandardMode")
        val simpleMode = modes.getMethod("isInSimpleMode")
        val getState = stateManager.getMethod("getState")
        val isStable = stateManager.getMethod("isInStableState", baseState)
        val inTransition = stateManager.getMethod("isInTransition")
        val userControlled = stateManager.getMethod("isUserControlledAnimationActive")
        val sequence = stateManager.getMethod("getSequenceId")
        val goToState = stateManager.getMethod("goToState", baseState, Boolean::class.javaPrimitiveType,
            Long::class.javaPrimitiveType, Animator.AnimatorListener::class.java)
    }

    companion object {
        fun bindForLab(activity: Activity, authorized: () -> Boolean): Route2OemDrawerPort? {
            if (Looper.myLooper() !== Looper.getMainLooper() || activity.isDestroyed || activity.isFinishing) return null
            return runCatching {
                check(authorized() && activity.packageName == "com.android.launcher" &&
                    activity.packageManager.getPackageInfo(activity.packageName, 0).longVersionCode == 170030012L)
                val loader = requireNotNull(activity.javaClass.classLoader)
                val launcher = loader.loadClass("com.android.launcher.Launcher")
                check(launcher.isInstance(activity))
                Route2OemDrawerPort(activity, Api(loader, launcher), authorized)
            }.getOrNull()
        }
    }
}
