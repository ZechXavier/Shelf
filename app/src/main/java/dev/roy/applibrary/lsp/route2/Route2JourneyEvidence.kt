package dev.roy.applibrary.lsp.route2

/** Correlates evidence produced by OEM actions that are already happening. Never requests launch,
 * target lookup, scrolling, folder collapse, window presentation, or a navigation state change.
 * Keep this data within one bounded diagnostic session. Export verdicts, not app/task identities. */
internal class Route2JourneyEvidence {
    data class App(val packageName: String, val className: String, val user: Int) {
        internal fun valid() = packageName.isNotBlank() && className.isNotBlank() && user >= 0
    }

    /** Must refer to a verified route-two content episode and the exact current window generation. */
    class Owner(val window: Any, val episode: Any, val surface: NativeSurface) {
        internal fun matches(other: Owner) = window === other.window && episode === other.episode && surface.hasSameIdentity(other.surface)
    }

    class Launch internal constructor()
    class Return internal constructor()
    enum class Phase { Idle, AwaitingForeground, ForegroundObserved, Returning, AwaitingPresentedFrame }
    enum class Verdict { MatchedNativeIcon, NativeFallback, Unproven }

    private sealed interface Step {
        data object Idle : Step
        data class Requested(val launch: Launch, val owner: Owner, val app: App, val cookie: Any) : Step
        data class Foreground(val launch: Requested, val task: Any) : Step
        data class Returning(val task: Foreground, val token: Return, val animation: Any) : Step
        data class Finished(val returnStep: Returning, val verdict: Verdict) : Step
    }
    private var step: Step = Step.Idle

    val phase: Phase get() = when (step) {
        Step.Idle -> Phase.Idle
        is Step.Requested -> Phase.AwaitingForeground
        is Step.Foreground -> Phase.ForegroundObserved
        is Step.Returning -> Phase.Returning
        is Step.Finished -> Phase.AwaitingPresentedFrame
    }

    /** A matching native click contributor, original launcher call returned, and a cookie from
     * that same real request; an accepted result alone never proves a task appeared. */
    fun launchAccepted(owner: Owner, app: App, nativeCookie: Any?): Launch? {
        invalidate()
        if (!app.valid() || nativeCookie == null) return null
        val launch = Launch()
        step = Step.Requested(launch, owner, app, nativeCookie)
        return launch
    }

    /** taskIdentity must include task instance/generation; do not pass a recyclable integer ID. */
    fun foreground(launch: Launch, app: App, cookie: Any?, taskIdentity: Any): Boolean {
        val requested = step as? Step.Requested ?: return false
        if (requested.launch !== launch || requested.app != app || requested.cookie !== cookie) return false
        step = Step.Foreground(requested, taskIdentity)
        return true
    }

    fun returnStarted(launch: Launch, taskIdentity: Any, owner: Owner, animation: Any): Return? {
        val task = step as? Step.Foreground ?: return null
        if (task.launch.launch !== launch || task.task !== taskIdentity || !task.launch.owner.matches(owner)) return null
        val returning = Return()
        step = Step.Returning(task, returning, animation)
        return returning
    }

    class Target private constructor(internal val verdict: Verdict, internal val identity: App?) {
        companion object {
            /** Only a target the OEM actually selected, with original attached View/tag/app+user
             * proof, not an arbitrary icon or a package-only match. */
            fun nativeIcon(app: App) = Target(Verdict.MatchedNativeIcon, app)
            /** Explicit original fallback branch, not inferred solely from null or lost callbacks. */
            fun nativeFallback() = Target(Verdict.NativeFallback, null)
            fun unknown() = Target(Verdict.Unproven, null)
        }
    }

    /** An end signal may be an OEM cancelled-end or an exact normal completion. Only the latter
     * may wait for presentation. A replacement animator cannot complete the previous request. */
    fun animationEnd(returning: Return, owner: Owner, animation: Any, cancelled: Boolean, target: Target): Boolean {
        val r = step as? Step.Returning ?: return false
        if (r.token !== returning || r.animation !== animation || !r.task.launch.owner.matches(owner)) return false
        if (cancelled) { invalidate(); return false }
        val verdict = if (target.identity != null && target.identity != r.task.launch.app) Verdict.Unproven else target.verdict
        step = Step.Finished(r, verdict)
        return true
    }

    /** Called only for independently witnessed foreground focus/resume and new presented frame
     * of this same window after OEM completion. A heartbeat or lookup is not this proof. */
    fun presented(returning: Return, owner: Owner): Verdict {
        val f = step as? Step.Finished ?: return Verdict.Unproven
        if (f.returnStep.token !== returning || !f.returnStep.task.launch.owner.matches(owner)) return Verdict.Unproven
        invalidate()
        return f.verdict
    }

    fun invalidate() { step = Step.Idle }
}
