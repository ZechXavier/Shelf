package dev.roy.applibrary.lsp

import java.util.concurrent.atomic.AtomicLong

/** Native model changes are retained even while the Shelf surface is animating. */
internal class ShelfModelRevisions {
    private val requested = AtomicLong(1)
    private var applied = 0L

    fun invalidate() { requested.incrementAndGet() }

    fun next(safeToBind: Boolean): Long? = if (safeToBind) requested.get().takeIf { it > applied } else null

    fun applied(revision: Long) { applied = maxOf(applied, revision) }
}

/** The first frame of a native state handoff has one publisher, even on a synchronous re-entry. */
internal class ShelfHostCommit<State : Any> {
    private var committing = false

    fun to(target: State, read: () -> State, change: (State) -> Unit): Boolean {
        if (committing) return false
        if (read() === target) return true
        committing = true
        try {
            change(target)
            return read() === target
        } finally { committing = false }
    }
}
