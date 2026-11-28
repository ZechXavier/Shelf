package dev.roy.shelf.route3lab

internal object LabRequest {
    const val LAUNCHER = "com.android.launcher"
    const val ACTIVITY = "com.android.launcher.Launcher"
    const val VERSION = 170050004L
    const val RELEASE = "0.3.3"
    const val RESULT = "dev.roy.shelf.route3lab.RESULT"
    const val EXTRA = "dev.roy.shelf.route3lab.REQUEST"
    const val GROUP = "manual_mount_lab"
    const val NONCE = "nonce"
    const val ISSUED = "issued_uptime"
    const val WINDOW_MS = 6_000L
    const val EDGE = "edge_entry_enabled"

    fun isShelfCaller(pkg: String?, uid: Int, moduleUid: Int) =
        pkg == "dev.roy.shelf.route3lab" && uid > 0 && uid == moduleUid

    fun fresh(now: Long, issued: Long): Boolean = issued > 0 && now >= issued && now - issued < WINDOW_MS
}

/** Caller only supplies values from this module's authenticated remote preferences and the actual
 * intent. An unauthenticated intent never consumes the current request. UI thread only. */
internal class LabRequestGate {
    private var last = 0L

    fun claim(now: Long, issued: Long, expected: String?, sent: String?): Boolean {
        if (issued <= last || !LabRequest.fresh(now, issued) || expected == null || sent == null ||
            expected.length != 36 || sent.length != 36 || expected != sent) return false
        last = issued
        return true
    }
}
