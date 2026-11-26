package dev.roy.applibrary.lsp

import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong

/** Calls from transition boundaries only. No logcat, disk writes, or IPC on capture events. */
internal object ShelfDebugCapture {
    private val journal = ShelfDebugJournal()
    private val identities = AtomicLong()
    @Volatile private var activeUntilMs = 0L

    @Volatile var onStarted: (() -> Unit)? = null

    fun nextIdentity(): Long = identities.incrementAndGet()

    @Synchronized
    fun start() {
        val now = SystemClock.elapsedRealtime()
        journal.configure(nextIdentity(), now, LIMIT_MS)
        activeUntilMs = now + LIMIT_MS
        onStarted?.invoke()
    }

    @Synchronized
    fun stopAndSnapshot(): String {
        val now = SystemClock.elapsedRealtime()
        activeUntilMs = 0L
        journal.configure(0, now, 0)
        return journal.snapshot(now)
    }

    inline fun whileRecording(block: () -> Unit) {
        if (isRecording()) block()
    }

    fun isRecording(): Boolean {
        val deadline = activeUntilMs
        return deadline != 0L && SystemClock.elapsedRealtime() < deadline
    }

    fun record(event: ShelfDebugJournal.Event, session: Long = 0, transaction: Long = 0,
               value: Long = 0, aux: Long = 0, flags: Int = 0) {
        if (!isRecording()) return
        journal.record(SystemClock.elapsedRealtime(), event, session, transaction, value, aux, flags)
    }

    private const val LIMIT_MS = 5 * 60_000L
}
