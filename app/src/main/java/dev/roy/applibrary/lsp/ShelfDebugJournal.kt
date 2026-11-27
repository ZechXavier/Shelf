package dev.roy.applibrary.lsp

/** Bounded, content-free event journal. Clocks and transport are supplied by the Android adapter. */
internal class ShelfDebugJournal(private val limit: Int = 512) {
    enum class Event {
        CAPTURE_STARTED, CAPTURE_STOPPED, CAPTURE_EXPIRED,
        R2_NATIVE_CONTENT, R2_NATIVE_CATEGORY_EVIDENCE, R2_PROBE_UNAVAILABLE,
        R2_LIBRARY_READY, R2_LIBRARY_BEGIN, R2_LIBRARY_END, R2_LIBRARY_GRID, R2_LIBRARY_REFUSED,
        SESSION_DISPOSED,
        ENTRY_NOT_READY, INPUT_DECLINED, INPUT_CLAIMED, INPUT_CANCELLED, EDGE_BEGIN, EDGE_FINISHED, EDGE_ABORTED,
        OWNER_ACQUIRED, OWNER_RELEASED, NATIVE_STATE_START, NATIVE_STATE_END,
        NATIVE_COMMIT_BEGIN, NATIVE_COMMIT_END, NATIVE_EXIT,
        LAUNCH_BEGIN, LAUNCH_RESULT, LAUNCH_PAUSED, RETURN_PREPARED, RETURN_RESUMED,
        RETURN_FINISHED, RETURN_TIMEOUT, RETURN_TARGET, RETURN_PROBE, RETURN_MATCH_ENTRY, RETURN_MATCH_SKIPPED,
        HOME_OBSERVED, FOLDER_CLOSE_REQUEST, FOLDER_CLOSE_RESULT, FOLDER_CLOSE_COMPLETE, FOLDER_CLOSE_TIMEOUT,
        SEARCH_REQUEST, SEARCH_RESULT, OEM_SEARCH_ENTER, OEM_SEARCH_RESULTS, NATIVE_EXIT_CALLER, FOLDER_EXIT_CALLER, MODEL_BOUND, LAYOUT_APPLIED, HOST_ERROR, SNAPSHOT, SURFACE_SNAPSHOT,
    }

    data class Entry(
        val sequence: Long, val elapsedMs: Long, val event: Event,
        val session: Long, val transaction: Long, val value: Long, val aux: Long, val flags: Int,
    )

    private val entries = ArrayDeque<Entry>()
    private var sequence = 0L
    private var overwritten = 0L
    private var capture = 0L
    private var startedAt = 0L
    private var deadline = 0L
    private var active = false

    @Synchronized
    fun configure(id: Long, nowMs: Long, durationMs: Long) {
        if (id <= 0) {
            if (activeAt(nowMs)) append(nowMs, Event.CAPTURE_STOPPED)
            active = false
            return
        }
        if (id == capture) return // Preference replays must not extend an existing capture.
        capture = id
        entries.clear()
        sequence = 0
        overwritten = 0
        startedAt = nowMs
        deadline = nowMs + durationMs.coerceIn(1, 300_000)
        active = true
        append(nowMs, Event.CAPTURE_STARTED)
    }

    @Synchronized
    fun record(nowMs: Long, event: Event, session: Long = 0, transaction: Long = 0,
               value: Long = 0, aux: Long = 0, flags: Int = 0, expectedCapture: Long? = null) {
        if (expectedCapture != null && (expectedCapture == 0L || expectedCapture != capture)) return
        if (!activeAt(nowMs)) return
        append(nowMs, event, session, transaction, value, aux, flags)
    }

    private fun activeAt(nowMs: Long): Boolean {
        if (active && nowMs >= deadline) {
            append(deadline, Event.CAPTURE_EXPIRED)
            active = false
        }
        return active
    }

    private fun append(nowMs: Long, event: Event, session: Long = 0, transaction: Long = 0,
                       value: Long = 0, aux: Long = 0, flags: Int = 0) {
        if (entries.size >= limit) {
            entries.removeFirst()
            overwritten++
        }
        entries.addLast(Entry(++sequence, (nowMs - startedAt).coerceAtLeast(0), event, session, transaction, value, aux, flags))
    }

    @Synchronized
    fun snapshot(nowMs: Long): String {
        activeAt(nowMs)
        return buildString {
            appendLine("capture=$capture active=$active events=${entries.size} overwritten=$overwritten")
            appendLine("seq elapsed_ms event session transaction value aux flags")
            entries.forEach { e ->
                appendLine("${e.sequence} ${e.elapsedMs} ${e.event} ${e.session} ${e.transaction} ${e.value} ${e.aux} ${e.flags}")
            }
        }
    }
}
