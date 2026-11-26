package dev.roy.applibrary.lsp.route2

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import dev.roy.applibrary.lsp.LauncherCategoryPageRules.Direction
import dev.roy.applibrary.lsp.route2.Route2PlaybackProof.Companion.near

/** Single-window experimental adapter for OplusLauncher 17.3.12. Input axis belongs to the caller;
 * the visual channels, blur and child animations belong exclusively to the host's playback.
 * Caller verifies mode/content eligibility and owns BEFORE/AFTER page selection separately.
 * No method changes desktop mode, the container, its store, handlers, or StateManager fields.
 */
internal class Route2NativeDriver private constructor(private val a: Activity, private val api: Api) {
    enum class Outcome { Committed, Cancelled, Uncertain }
    interface Handle {
        fun preview(travel: Float): Boolean
        fun settle(commit: Boolean)
        fun abort()
        /** Use only when OEM has already taken over. Never finish/cancel an unowned animation. */
        fun abandon()
    }

    private val ui = Handler(Looper.getMainLooper())
    private val manager = requireNotNull(api.manager.invoke(a))
    private val container = api.apps.invoke(a) as View
    private val controller = requireNotNull(api.controller.invoke(a))
    private val store = requireNotNull(api.store.invoke(container))
    private val config = requireNotNull(api.config.get(manager))
    // Oplus 17.3.12 exposes no transactional rollback for a partially failing factory, and
    // dispatchOnStart()/AnimatorPlaybackController.start() are separate host calls.
    // Keep this unavailable until both guarantees exist in the native adapter contract.
    private val playbackCreationGate = Route2PlaybackCreationGate(
        factoryFailureRollbackVerified = false,
        dispatchAndStartAtomic = false,
    )
    private var tx: Tx? = null
    private var unusable = false

    private fun sameSurface(): Boolean = !a.isDestroyed && !a.isFinishing && container.isAttachedToWindow &&
        api.manager.invoke(a) === manager && api.apps.invoke(a) === container && api.controller.invoke(a) === controller &&
        api.store.invoke(container) === store && api.boundApps.get(controller) === container && api.config.get(manager) === config

    private fun idle(): Boolean = api.current.get(config) == null && api.playback.get(config) == null &&
        api.multi.get(config) == null && api.noReset.getBoolean(config).not()

    private fun stable(state: Any): Boolean = sameSurface() && idle() && api.isStable.invoke(manager, state) == true

    /** Requested [Direction] selects a new playback with source -> destination holders. Its 0..1
     * travel is NOT AllAppsTransitionController.getProgress(): OEM builds that property from the
     * controller's current value to destination.getVerticalProgress(launcher), for either direction.
     * Null before allocation means pass native input through. Failure AFTER allocation calls onEnd.
     */
    fun begin(direction: Direction, beforeCommit: () -> Unit = {}, onEnd: (Outcome) -> Unit): Handle? {
        check(Looper.myLooper() === Looper.getMainLooper())
        if (unusable || tx != null || !playbackCreationGate.available) return null
        val entering = direction == Direction.Enter
        val source = if (entering) api.normal else api.allApps
        val dest = if (entering) api.allApps else api.normal
        val t = runCatching {
            val start = api.endpoint.invoke(source, a) as Float
            val end = api.endpoint.invoke(dest, a) as Float
            val proof = Route2PlaybackProof.of(start, end) ?: return null
            if (!stable(source) || !near(api.progress.invoke(controller) as Float, proof.source)) return null
            val duration = (api.duration.invoke(api.allApps, a, entering) as Int).toLong()
            if (duration !in 1L..5_000L) return null
            Tx(source, dest, proof, duration, beforeCommit, onEnd)
        }.getOrNull() ?: return null
        tx = t // reserve before the OEM factory (handlers may synchronously call back)
        return try {
            t.open()
            if (tx === t) t else null
        } catch (_: Exception) {
            t.fail()
            null
        }
    }

    private inner class Tx(val source: Any, val dest: Any, val proof: Route2PlaybackProof,
                           val duration: Long, val beforeCommit: () -> Unit, val notify: (Outcome) -> Unit) : Handle {
        var playback: Any? = null
        var root: AnimatorSet? = null
        var phase = Phase.Preview
        var rootStarted = false
        var rootCancelled = false
        var rootEnded = false
        val lease = Route2PlaybackLease()
        val workspace = api.workspace.invoke(a) as View
        val hotseat = api.hotseat.invoke(a) as View
        val baseline = listOf(workspace, hotseat, container).map(::VisualSample)
        val watchdog = Runnable { if (live()) fail() }
        val verifyEnd = Runnable {
            if (!live()) return@Runnable
            val success = runCatching {
                phase == Phase.Committing && proof.committed(rootStarted, rootEnded, rootCancelled,
                    stable(dest), api.fraction.invoke(playback) as Float, api.progress.invoke(controller) as Float,
                    agreesWithDestinationVisibility())
            }.getOrDefault(false)
            finish(if (success) Outcome.Committed else Outcome.Uncertain)
        }
        val listener = object : AnimatorListenerAdapter() {
            override fun onAnimationStart(animation: Animator) {
                rootStarted = true
                lease.rootStarted()
            }
            override fun onAnimationCancel(animation: Animator) { rootCancelled = true }
            override fun onAnimationEnd(animation: Animator) {
                rootEnded = true
                lease.playerEnded()
                // Root listeners run before child end callbacks; verify after all OEM cleanup.
                if (live() && phase != Phase.Closing) ui.post(verifyEnd)
            }
        }

        fun open() {
            val cfg = api.cfgClass.getConstructor().newInstance()
            api.cfgDuration.setLong(cfg, duration)
            val p = requireNotNull(playbackCreationGate.create {
                requireNotNull(api.create.invoke(manager, dest, cfg))
            })
            playback = p
            root = api.target.invoke(p) as AnimatorSet
            check(owned() && near(api.fraction.invoke(p) as Float, 0f) && api.state.invoke(manager) === source)
            root!!.addListener(listener)
        }

        fun live() = tx === this && phase != Phase.Done
        fun owned(): Boolean = live() && playback != null && root != null && sameSurface() &&
            api.current.get(config) === root && api.playback.get(config) === playback &&
            api.targetState.get(config) === dest && api.multi.get(config) == null && !api.noReset.getBoolean(config)

        override fun preview(travel: Float): Boolean {
            check(Looper.myLooper() === Looper.getMainLooper())
            if (!live() || phase != Phase.Preview || !travel.isFinite()) return false
            return try {
                check(owned() && !rootStarted && !rootCancelled && !rootEnded && api.state.invoke(manager) === source)
                val fraction = travel.coerceIn(0f, 1f)
                api.seek.invoke(playback, fraction)
                check(owned() && !rootEnded && api.state.invoke(manager) === source && near(api.fraction.invoke(playback) as Float, fraction))
                true
            } catch (_: Exception) { fail(); false }
        }

        override fun settle(commit: Boolean) {
            check(Looper.myLooper() === Looper.getMainLooper())
            if (!live() || phase != Phase.Preview) return
            if (!commit) { abort(); return }
            try {
                check(owned() && !rootStarted && !rootEnded && api.state.invoke(manager) === source)
                // Run caller preparation before publishing the destination. It may trigger layout,
                // listeners, or a lifecycle callback, in which case the still-owned preview can
                // be safely reset to its source.
                beforeCommit()
                if (!live()) return
                check(owned() && !rootCancelled && !rootEnded && api.state.invoke(manager) === source)
                phase = Phase.Committing
                check(lease.beginDispatch(owned()))
                // Dispatch publishes StateManager.mState synchronously. From this point no
                // interruption handler may reset this lease.
                api.dispatchStart.invoke(playback)
                val dispatchAction = lease.dispatchReturned(
                    owned() && api.state.invoke(manager) === dest && root != null && playback != null,
                )
                if (dispatchAction != Route2PlaybackLease.Action.ContinueCommitByStartingSamePlayer) {
                    finish(Outcome.Uncertain)
                    return
                }
                check(owned() && api.state.invoke(manager) === dest)
                ui.postDelayed(watchdog, 2_000L + (duration * ValueAnimator.getDurationScale()).toLong())
                // Must start this exact player even if a reentrant pause was reported from a
                // StateManager start listener, otherwise state=destination has no running player.
                api.start.invoke(playback)
                val startAction = if (rootEnded) {
                    lease.committedEnd(stable(dest))
                } else {
                    lease.startReturned(owned(), rootStarted)
                }
                if (startAction != Route2PlaybackLease.Action.None) {
                    finish(Outcome.Uncertain)
                    return
                }
                if (rootEnded && live()) ui.post(verifyEnd)
            } catch (_: Exception) {
                if (phase == Phase.Committing) {
                    lease.abandonWithoutRecovery()
                    finish(Outcome.Uncertain)
                } else fail()
            }
        }

        override fun abort() {
            check(Looper.myLooper() === Looper.getMainLooper())
            if (!live() || phase == Phase.Closing) return
            // Once native state start is dispatched, only the host's own transition owner may
            // cancel or replace this playback. Activity pause often means Quickstep is taking
            // over for Home/overview. Resetting here recursively emits StateManager end/cancel
            // callbacks and can strand the system Home gesture in the Launcher.
            val ownership = runCatching { owned() }.getOrDefault(false)
            when (lease.interrupt(ownership)) {
                Route2PlaybackLease.Action.ResetOwnedPreview -> Unit
                Route2PlaybackLease.Action.None -> return // dispatch/start is on this stack; settle owns the handoff.
                Route2PlaybackLease.Action.PreserveNativeOwner,
                Route2PlaybackLease.Action.HostTookOver,
                Route2PlaybackLease.Action.ContinueCommitByStartingSamePlayer -> { finish(Outcome.Uncertain); return }
                else -> { finish(Outcome.Uncertain); return }
            }
            val beforeStart = true
            phase = Phase.Closing
            val restored = runCatching {
                if (!owned() || rootEnded) return@runCatching false
                if (beforeStart && !rootCancelled && api.state.invoke(manager) === source) api.seek.invoke(playback, 0f)
                // Seek can reenter. Do not reset a superseding playback. Use a single reset:
                // StateManager.cancelAnimation() loops and may cancel a reentrantly created owner.
                if (!owned()) return@runCatching false
                api.reset.invoke(config) // clears this lease, then player.cancel/dispatchCancel/End
                proof.cancelled(beforeStart, rootEnded, rootCancelled, stable(source),
                    api.fraction.invoke(playback) as Float, api.progress.invoke(controller) as Float,
                    workspace === api.workspace.invoke(a) && hotseat === api.hotseat.invoke(a) && baseline.all { it.matches() })
            }.getOrDefault(false)
            finish(if (restored) Outcome.Cancelled else Outcome.Uncertain)
        }

        fun fail() {
            if (!live()) return
            if (phase == Phase.Closing) { finish(Outcome.Uncertain); return }
            val ownership = runCatching { owned() }.getOrDefault(false)
            when (lease.interrupt(ownership)) {
                Route2PlaybackLease.Action.ResetOwnedPreview -> Unit
                Route2PlaybackLease.Action.None -> return // reentrant while dispatch/start is active
                Route2PlaybackLease.Action.PreserveNativeOwner,
                Route2PlaybackLease.Action.HostTookOver,
                Route2PlaybackLease.Action.ContinueCommitByStartingSamePlayer -> { finish(Outcome.Uncertain); return }
            }
            if (phase != Phase.Preview) { finish(Outcome.Uncertain); return }
            phase = Phase.Closing
            runCatching {
                if (owned() && !rootEnded) {
                    api.seek.invoke(playback, 0f)
                    if (owned() && !rootEnded) api.reset.invoke(config)
                }
            }
            finish(Outcome.Uncertain)
        }

        override fun abandon() {
            check(Looper.myLooper() === Looper.getMainLooper())
            if (!live()) return
            val ownership = runCatching { owned() }.getOrDefault(false)
            if (!ownership) {
                lease.interrupt(false)
                finish(Outcome.Uncertain)
                return
            }
            when (lease.stage) {
                Route2PlaybackLease.Stage.Preview -> abort() // exact source preview has a verified reset path
                Route2PlaybackLease.Stage.Dispatching,
                Route2PlaybackLease.Stage.Starting -> lease.interrupt(true) // let the active stack finish handoff
                Route2PlaybackLease.Stage.Playing -> finish(Outcome.Uncertain) // host retains playback
                Route2PlaybackLease.Stage.Done -> finish(Outcome.Uncertain)
            }
        }

        private fun agreesWithDestinationVisibility(): Boolean =
            (container.isShown && container.alpha > 0f) == (dest === api.allApps)

        fun finish(outcome: Outcome) {
            if (!live()) return
            phase = Phase.Done
            tx = null
            if (outcome == Outcome.Uncertain) unusable = true
            ui.removeCallbacks(watchdog)
            ui.removeCallbacks(verifyEnd)
            root?.removeListener(listener)
            notify(outcome)
        }
    }

    /** OEM cancel listeners also change alpha/scale, independently of getState(). Only compare
     * the exterior views we sampled; the content adapter must validate its tab/holder separately. */
    private class VisualSample(private val view: View) {
        private val shown = view.isShown && view.alpha > 0f
        private val token = view.windowToken
        private val alpha = view.alpha
        private val x = view.translationX
        private val y = view.translationY
        private val sx = view.scaleX
        private val sy = view.scaleY
        fun matches(): Boolean = view.isAttachedToWindow && view.windowToken === token &&
            (view.isShown && view.alpha > 0f) == shown && (!shown || (near(view.alpha, alpha) &&
                near(view.translationX, x) && near(view.translationY, y) && near(view.scaleX, sx) && near(view.scaleY, sy)))
    }
    private enum class Phase { Preview, Committing, Closing, Done }
    private class Api(loader: ClassLoader) {
        val launcher = loader.loadClass("com.android.launcher3.Launcher")
        val sm = loader.loadClass("com.android.launcher3.statemanager.StateManager")
        val base = loader.loadClass("com.android.launcher3.statemanager.BaseState")
        val ls = loader.loadClass("com.android.launcher3.LauncherState")
        val cfgClass = loader.loadClass("com.android.launcher3.states.StateAnimationConfig")
        val animState = loader.loadClass("com.android.launcher3.statemanager.StateManager\$AnimationState")
        val pc = loader.loadClass("com.android.launcher3.anim.AnimatorPlaybackController")
        val ctrl = loader.loadClass("com.android.launcher3.allapps.AllAppsTransitionController")
        val av = loader.loadClass("com.android.launcher3.allapps.OplusLauncherAllAppsContainerView")
        val apps = launcher.getMethod("getAppsView")
        val workspace = launcher.getMethod("getWorkspace")
        val hotseat = launcher.getMethod("getHotseat")
        val controller = launcher.getMethod("getAllAppsController")
        val manager = launcher.getMethod("getStateManager")
        val store = av.getMethod("getAppsStore")
        val boundApps = ctrl.getField("mAppsView")
        val normal = requireNotNull(ls.getField("NORMAL").get(null))
        val allApps = requireNotNull(ls.getField("ALL_APPS").get(null))
        val endpoint = ls.getMethod("getVerticalProgress", launcher)
        val duration = ls.getMethod("getTransitionDuration", Context::class.java, Boolean::class.javaPrimitiveType)
        val progress = ctrl.getMethod("getProgress")
        val cfgDuration = cfgClass.getField("duration")
        val config = sm.getField("mConfig")
        val current = animState.getField("currentAnimation")
        val playback = animState.getField("playbackController")
        val targetState = animState.getField("targetState")
        val multi = animState.getField("multiAnimatorSet")
        val noReset = animState.getField("mDisallowReset")
        val create = sm.getMethod("createAnimationToNewWorkspace", base, cfgClass)
        val isStable = sm.getMethod("isInStableState", base)
        val state = sm.getMethod("getState")
        val target = pc.getMethod("getTarget")
        val seek = pc.getMethod("setPlayFraction", Float::class.javaPrimitiveType)
        val fraction = pc.getMethod("getProgressFraction")
        val start = pc.getMethod("start")
        val dispatchStart = pc.getMethod("dispatchOnStart")
        val reset = animState.getMethod("reset")
    }
    companion object {
        fun bind(activity: Activity): Route2NativeDriver? {
            if (Looper.myLooper() !== Looper.getMainLooper() || activity.isDestroyed || activity.isFinishing) return null
            return runCatching {
                check(activity.packageName == "com.android.launcher" &&
                    activity.packageManager.getPackageInfo(activity.packageName, 0).longVersionCode == 170030012L)
                Route2NativeDriver(activity, Api(requireNotNull(activity.javaClass.classLoader))).takeIf { it.sameSurface() }
            }.getOrNull()
        }
    }
}
