package dev.roy.applibrary.lsp

import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong

/** Calls from transition boundaries only. No logcat, disk writes, or IPC on capture events. */
internal object ShelfDebugCapture {
    private val journal = ShelfDebugJournal()
    private val identities = AtomicLong()
    private class Recording(val id: Long, val deadline: Long)
    @Volatile private var recording: Recording? = null

    @Volatile var onStarted: (() -> Unit)? = null

    fun nextIdentity(): Long = identities.incrementAndGet()

    @Synchronized
    fun start() {
        val now = SystemClock.elapsedRealtime()
        val id = nextIdentity()
        journal.configure(id, now, LIMIT_MS)
        recording = Recording(id, now + LIMIT_MS)
        onStarted?.invoke()
    }

    @Synchronized
    fun stopAndSnapshot(): String {
        val now = SystemClock.elapsedRealtime()
        recording = null
        journal.configure(0, now, 0)
        return journal.snapshot(now)
    }

    inline fun whileRecording(block: () -> Unit) {
        if (isRecording()) block()
    }

    fun currentRecordingId(): Long {
        val active = recording ?: return 0L
        return if (SystemClock.elapsedRealtime() < active.deadline) active.id else 0L
    }

    fun isRecording(): Boolean = currentRecordingId() != 0L

    fun record(event: ShelfDebugJournal.Event, session: Long = 0, transaction: Long = 0,
               value: Long = 0, aux: Long = 0, flags: Int = 0) {
        val capture = currentRecordingId()
        if (capture != 0L) recordForCapture(capture, event, session, transaction, value, aux, flags)
    }

    fun recordForCapture(capture: Long, event: ShelfDebugJournal.Event, session: Long = 0, transaction: Long = 0,
                         value: Long = 0, aux: Long = 0, flags: Int = 0) {
        journal.record(SystemClock.elapsedRealtime(), event, session, transaction, value, aux, flags,
            expectedCapture = capture)
    }

    private const val LIMIT_MS = 5 * 60_000L
}
