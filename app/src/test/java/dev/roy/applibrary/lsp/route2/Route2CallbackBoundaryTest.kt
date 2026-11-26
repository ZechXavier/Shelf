package dev.roy.applibrary.lsp.route2

import org.junit.Assert.*
import org.junit.Test

class Route2CallbackBoundaryTest {
    @Test fun optionalCallbackAndLoggerFailureNeverThrowIntoNative() {
        val trace = mutableListOf<String>()
        Route2CallbackBoundary.sideEffect({ trace += "logged"; error("logger unavailable") }) {
            trace += "observe"
            throw NoSuchMethodError("OEM changed")
        }
        trace += "native continues"
        assertEquals(listOf("observe", "logged", "native continues"), trace)
    }

    @Test fun fatalProcessErrorIsNotSwallowed() {
        val failure = InternalError("native abort")
        assertSame(failure, runCatching {
            Route2CallbackBoundary.sideEffect({ fail("fatal not reportable") }) { throw failure }
        }.exceptionOrNull())
    }
}
