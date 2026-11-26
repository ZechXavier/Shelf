package dev.roy.applibrary.lsp

import android.os.Trace

/** Named slices are opt-in via system tracing; no frame callbacks or persistent recording. */
internal inline fun <T> shelfTrace(name: String, block: () -> T): T {
    if (!Trace.isEnabled()) return block()
    Trace.beginSection(name)
    try { return block() } finally { Trace.endSection() }
}
