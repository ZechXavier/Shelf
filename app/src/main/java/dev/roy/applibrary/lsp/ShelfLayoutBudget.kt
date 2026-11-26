package dev.roy.applibrary.lsp

/** Bound layout feedback, including geometry alternating between two OEM states. */
internal class ShelfLayoutBudget<T>(private val maxPasses: Int = 2, private val quietMs: Long = 200) {
    private var last: T? = null
    private var lastAttemptAt: Long? = null
    private val passes = LinkedHashMap<T, Int>()

    fun take(inputs: T, correction: Boolean, nowMs: Long = 0): Boolean {
        val previousTime = lastAttemptAt
        if (previousTime != null && nowMs - previousTime >= quietMs) reset()
        // Activity, not successful passes, defines the feedback burst. Rejected traversals don't reset it.
        lastAttemptAt = nowMs
        val same = last == inputs
        last = inputs
        if (same && !correction) return false
        val count = passes[inputs] ?: 0
        if (count >= maxPasses || count == 0 && passes.size >= 12) return false
        passes[inputs] = count + 1
        return true
    }

    fun reset() {
        last = null
        lastAttemptAt = null
        passes.clear()
    }
}
