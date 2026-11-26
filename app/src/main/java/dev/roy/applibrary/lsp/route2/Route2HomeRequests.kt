package dev.roy.applibrary.lsp.route2

/**
 * A content-collapse decision for one proven native HOME request in one window.
 *
 * The adapter provides request identity from the actual OEM request, including when a deferred
 * runnable retains that request. It calls beginHome once at the outer HOME entry. Nested methods
 * only call route. A new gesture must never borrow the last request's identity.
 *
 * Folder generations are unique ownership epochs within this window, even after natural close
 * detaches the view. A retry after failed or cancelled collapse needs a renewed folder ownership
 * generation; repeated HOME cannot rearm a discarded generation. The adapter revokes this decision
 * when that ownership is replaced or independently navigated away. This class has no clock,
 * Launcher state mutation, or navigation permission check.
 */
internal class Route2HomeRequests(private val window: Any) {
    enum class Source {
        VerifiedHome,
        Unknown,
    }

    enum class NativeTarget {
        Normal,
        Overview,
        Other,
    }

    enum class Route {
        Native,
        AllApps,
    }

    enum class Completion {
        Natural,
        Forced,
        Cancelled,
    }

    internal class CollapseToken internal constructor()

    data class Snapshot(
        val accepted: Boolean,
        val naturallyCompleted: Boolean,
        val routed: Boolean,
    )

    private class Request(
        val token: CollapseToken,
        val identity: Any,
        val folderGeneration: Long,
        var accepted: Boolean = false,
        var naturallyCompleted: Boolean = false,
        var routed: Boolean = false,
    )

    private var current: Request? = null
    private var lastHomeIdentity: Any? = null
    private var lastCollapseGeneration: Long? = null
    private var windowValid = true

    val snapshot: Snapshot?
        get() = current?.let { Snapshot(it.accepted, it.naturallyCompleted, it.routed) }

    /**
     * A second HOME while the previous folder is closing goes to the host. A later reopened
     * folder may start a new collapse only with a new request identity and folder generation.
     * A missing folder or unknown source still revokes the previous decision.
     */
    fun beginHome(
        request: Any,
        requestWindow: Any,
        folderGeneration: Long?,
        source: Source,
    ): CollapseToken? {
        val previous = current
        val repeated = lastHomeIdentity === request
        current = null
        lastHomeIdentity = request
        if (!windowValid || requestWindow !== window || source != Source.VerifiedHome ||
            folderGeneration == null || repeated
        ) return null
        if (previous != null && !previous.naturallyCompleted) return null
        if (lastCollapseGeneration == folderGeneration) return null

        val next = Request(CollapseToken(), request, folderGeneration)
        lastCollapseGeneration = folderGeneration
        current = next
        return next.token
    }

    /** Acceptance and completion are separate because OEM close may complete synchronously. */
    fun onAccepted(token: CollapseToken, accepted: Boolean): Boolean {
        val request = current?.takeIf { it.token === token } ?: return false
        if (!accepted) {
            current = null
        } else {
            request.accepted = true
        }
        return true
    }

    fun onCompleted(token: CollapseToken, completion: Completion): Boolean {
        val request = current?.takeIf { it.token === token } ?: return false
        if (completion == Completion.Natural) {
            request.naturallyCompleted = true
        } else {
            current = null
        }
        return true
    }

    /**
     * Matching nested overloads see the same decision. Keep it until invalidation, including
     * after natural completion, so the same request's deferred state commit can finish.
     * Independent navigation revokes the old decision and retains its native destination.
     */
    fun route(
        request: Any,
        requestWindow: Any,
        folderGeneration: Long,
        source: Source,
        target: NativeTarget,
    ): Route {
        val owner = current ?: return Route.Native
        if (!windowValid || requestWindow !== window || owner.identity !== request ||
            owner.folderGeneration != folderGeneration || source != Source.VerifiedHome ||
            target != NativeTarget.Normal || !owner.accepted
        ) {
            current = null
            return Route.Native
        }
        owner.routed = true
        return Route.AllApps
    }

    /** New content ownership, disable, overview, or an independently cancelled request. */
    fun revoke() {
        current = null
    }

    /** Rotation/destroy ends this model's window. Construct another instance for the next one. */
    fun endWindow() {
        windowValid = false
        current = null
        lastHomeIdentity = null
    }
}
