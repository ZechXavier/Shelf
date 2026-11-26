package dev.roy.applibrary

import org.junit.Assert.assertEquals
import org.junit.Test

class SystemHomeActionTest {
    @Test
    fun successfulCallMeansOnlyThatRequestWasSent() {
        var calls = 0
        val result = SystemHomeAction.send { calls++ }
        assertEquals(SystemHomeAction.Result.REQUEST_SENT, result)
        assertEquals(1, calls)
    }

    @Test
    fun launchFailureIsReportedWithoutRetrying() {
        var calls = 0
        val result = SystemHomeAction.send {
            calls++
            error("activity launch failed")
        }
        assertEquals(SystemHomeAction.Result.LAUNCH_FAILED, result)
        assertEquals(1, calls)
    }
}
