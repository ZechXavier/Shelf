package dev.roy.applibrary

/** Sends a normal navigation request without taking ownership of the target process lifecycle. */
internal object SystemHomeAction {
    enum class Result { REQUEST_SENT, LAUNCH_FAILED }

    fun send(startActivity: () -> Unit): Result = try {
        startActivity()
        Result.REQUEST_SENT
    } catch (_: Exception) {
        Result.LAUNCH_FAILED
    }
}
