package dev.roy.applibrary.lsp.route3

/** Passive, one-episode observer. This class cannot read or modify Launcher and cannot restore
 * a page. IDs are collector-assigned value identities for live records, not raw PID/task IDs,
 * object hashes, package-only matches, or guessed timestamps. No Activity/View is retained. */
internal class Route3ReturnEvidence(private val elapsedMs: () -> Long, private val maxAgeMs: Long = 30_000) {
    init { require(maxAgeMs > 0) }

    data class App(val packageName: String, val className: String, val user: Int) {
        internal fun valid() = packageName.isNotBlank() && className.isNotBlank() && user >= 0
    }
    data class Window(val processGeneration: Long, val windowGeneration: Long, val display: Int) {
        internal fun valid() = processGeneration > 0 && windowGeneration > 0 && display == 0
    }
    class Launch internal constructor()
    class Return internal constructor()
    enum class Verdict { NativeIcon, ExplicitNativeFallback }
    enum class Phase { Idle, AwaitingForeground, ForegroundObserved, Returning, AwaitingPresentation }

    sealed interface Target {
        data class Icon(val app: App) : Target
        data object Fallback : Target
        data object Unknown : Target
    }

    /** All provenance comes from an external collector that witnessed the original native calls.
     * `requestGeneration` must identify the native launch transaction in subsequent task evidence. */
    private data class Journey(
        val launch: Launch, val app: App, val origin: Window, val requestGeneration: Long, val startedAt: Long,
        var originReleased: Boolean = false,
    )
    private sealed interface Step {
        val journey: Journey
        data class Requested(override val journey: Journey) : Step
        data class Foreground(override val journey: Journey, val task: Long) : Step
        data class Returning(val foreground: Foreground, val token: Return, val window: Window, val animation: Long) : Step {
            override val journey get() = foreground.journey
        }
        data class Finished(val returning: Returning, val baseline: Long, val verdict: Verdict) : Step {
            override val journey get() = returning.journey
        }
    }
    private var step: Step? = null

    val phase: Phase get() = when (active()) {
        null -> Phase.Idle
        is Step.Requested -> Phase.AwaitingForeground
        is Step.Foreground -> Phase.ForegroundObserved
        is Step.Returning -> Phase.Returning
        is Step.Finished -> Phase.AwaitingPresentation
    }

    /** Starts a new observation episode; another native launch invalidates the earlier one. A
     * plain API return, Shelf tap, launch intent, or pause is not native request provenance. */
    fun launchObserved(app: App, origin: Window, requestGeneration: Long): Launch? {
        invalidate()
        val at = elapsedMs()
        if (!app.valid() || !origin.valid() || requestGeneration <= 0 || at < 0) return null
        return Launch().also { step = Step.Requested(Journey(it, app, origin, requestGeneration, at)) }
    }

    /** Lifecycle and actual foreground can arrive in either order. This only confirms the old
     * Shelf view/session has been disposed, not that a launch brought the target to foreground. */
    fun originReleased(launch: Launch, origin: Window): Boolean {
        val journey = active()?.journey ?: return false
        if (journey.launch !== launch || journey.origin != origin || journey.originReleased) return false
        journey.originReleased = true
        return true
    }

    fun foreground(launch: Launch, requestGeneration: Long, app: App, taskGeneration: Long): Boolean {
        val requested = active() as? Step.Requested ?: return false
        val j = requested.journey
        if (j.launch !== launch || j.requestGeneration != requestGeneration || j.app != app || taskGeneration <= 0) return false
        step = Step.Foreground(j, taskGeneration)
        return true
    }

    /** A new Shelf window session is not implied. The original Launcher surface can regain
     * focus or be recreated in the same process; either way the native destination is explicit. */
    fun returnStarted(launch: Launch, taskGeneration: Long, destination: Window, animationGeneration: Long): Return? {
        val fg = active() as? Step.Foreground ?: return null
        val j = fg.journey
        if (j.launch !== launch || fg.task != taskGeneration || !j.originReleased || !destination.valid() ||
            destination.processGeneration != j.origin.processGeneration || animationGeneration <= 0) return null
        return Return().also { step = Step.Returning(fg, it, destination, animationGeneration) }
    }

    /** Baseline is the destination window's known presentation ordinal at native animation end.
     * Unknown target (including null lookup) and cancelled animation terminate without a verdict. */
    fun animationEnded(token: Return, destination: Window, animationGeneration: Long, cancelled: Boolean,
                       baseline: Long, target: Target): Boolean {
        val r = active() as? Step.Returning ?: return false
        if (r.token !== token || r.window != destination || r.animation != animationGeneration) return false
        invalidate()
        if (cancelled || baseline <= 0) return false
        val verdict = when (target) {
            is Target.Icon -> if (target.app == r.journey.app) Verdict.NativeIcon else return false
            Target.Fallback -> Verdict.ExplicitNativeFallback
            Target.Unknown -> return false
        }
        step = Step.Finished(r, baseline, verdict)
        return true
    }

    /** Independent presented frame plus focus and resumed, all on the exact destination. This
     * result is for diagnostics only and cannot be exchanged for first-Home arming evidence. */
    fun presented(token: Return, focused: Window, resumed: Window, buffer: Window, frame: Long): Verdict? {
        val finished = active() as? Step.Finished ?: return null
        val r = finished.returning
        if (r.token !== token || r.window != focused || r.window != resumed || r.window != buffer || frame <= finished.baseline) return null
        invalidate()
        return finished.verdict
    }

    /** Call on external navigation takeover, profile lock/removal, process loss, or opt-out.
     * No return verdict is a permitted outcome. Do not retain this collector beyond a lab run. */
    fun invalidate() { step = null }

    private fun active(): Step? {
        val current = step ?: return null
        val at = elapsedMs()
        if (at < current.journey.startedAt || at - current.journey.startedAt >= maxAgeMs) {
            invalidate()
            return null
        }
        return current
    }
}
