package dev.roy.applibrary.lsp.route3

/** Single tap on a committed Shelf page. UI thread only; no retry, task inference or fallback
 * intent. Obtaining the platform service must precede the port's final authorization check. */
internal class Route3AppLaunch<K : Any>(
    private val session: Route3Session,
    private val visible: (Route3Session.Token) -> Boolean,
    private val port: Port<K>,
) {
    enum class Result { NotRequested, Refused, RequestReturned, Unknown }

    class Tap<K : Any>(val key: K, current: () -> Boolean) {
        private var authority: (() -> Boolean)? = current
        internal fun takeAuthority(): (() -> Boolean)? = authority.also { authority = null }
    }

    fun interface Port<K> {
        /** If [confirm] denies, do not call the platform. Return only the direct request result. */
        fun request(key: K, confirm: () -> Boolean): Result
    }

    private var dispatching = false

    fun request(token: Route3Session.Token, tap: Tap<K>): Result {
        val current = tap.takeAuthority() ?: return Result.NotRequested
        if (dispatching) return Result.NotRequested
        dispatching = true
        return try { requestWhileOwned(token, tap.key, current) } finally { dispatching = false }
    }

    private fun requestWhileOwned(token: Route3Session.Token, key: K, current: () -> Boolean): Result {
        if (!safe { visible(token) && current() } || !session.onOemLaunchRequested(token)) return Result.NotRequested
        var confirmed = false
        var checking = false
        var open = true
        val result = try {
            port.request(key) {
                if (!open || confirmed || checking || !session.isDispatchingLaunch(token)) false else {
                    checking = true
                    try {
                        (visible(token) && current() && session.isDispatchingLaunch(token)).also { confirmed = it }
                    } finally { checking = false }
                }
            }
        } catch (_: Exception) {
            if (confirmed) Result.Unknown else Result.NotRequested
        } catch (_: LinkageError) {
            if (confirmed) Result.Unknown else Result.NotRequested
        } finally { open = false }
        // An absent confirmation can never be evidence of a call. Treat disagreement as uncertain.
        val verified = when {
            confirmed && result == Result.NotRequested -> Result.Unknown
            !confirmed && result == Result.RequestReturned -> Result.Unknown
            else -> result
        }
        when (verified) {
            Result.Unknown -> session.onLaunchUncertain(token)
            else -> session.onOemLaunchResult(token, accepted = verified == Result.RequestReturned)
        }
        return verified
    }

    private inline fun safe(check: () -> Boolean): Boolean = try { check() } catch (_: Exception) { false } catch (_: LinkageError) { false }
}
