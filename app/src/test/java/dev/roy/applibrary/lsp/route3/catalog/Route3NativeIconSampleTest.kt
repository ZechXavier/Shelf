package dev.roy.applibrary.lsp.route3.catalog

import dev.roy.applibrary.lsp.route3.catalog.Route3NativeIconSample.MaterialKind
import dev.roy.applibrary.lsp.route3.catalog.Route3NativeIconSample.Observed
import dev.roy.applibrary.lsp.route3.catalog.Route3NativeIconSample.Scope
import org.junit.Assert.*
import org.junit.Test

class Route3NativeIconSampleTest {
    private data class Identity(val component: String, val profile: Int)
    private class PrivateIcon : Route3NativeIconSample.Owned<Any> {
        override val material = Any()
        var discarded = 0
        override fun discard() { discarded++ }
    }

    private val target = Identity("notes/.Main", 10)
    private val scope = Scope(2, 7, 8, 9, 0, 440)
    private val evidence = Observed(target, scope, 12, MaterialKind.Workspace)

    @Test fun samePackageDifferentActivityOrProfileCannotRequestMaterial() {
        for (key in listOf(target.copy(component = "notes/.Editor"), target.copy(profile = 0))) {
            val attempt = Route3NativeIconSample(target, scope)
            assertNull(attempt.acquire<Any>(evidence.copy(app = key), { scope }) { error("invalid app asked for native icon") })
        }
    }

    @Test fun drawerGenericIconAndPlaceholdersCannotCountAsNativeWorkspace() {
        for (kind in MaterialKind.entries - MaterialKind.Workspace) {
            val attempt = Route3NativeIconSample(target, scope)
            assertNull(attempt.acquire<Any>(evidence.copy(kind = kind), { scope }) { error("non-workspace icon") })
        }
        assertNull(Route3NativeIconSample(target, scope).acquire<Any>(evidence.copy(nativeBind = 0), { scope }) { error("missing bind") })
    }

    @Test fun reentryAndReplayCannotTakeTheSameIconTwice() {
        val result = PrivateIcon()
        val attempt = Route3NativeIconSample(target, scope)
        assertSame(result, attempt.acquire(evidence, { scope }) {
            assertNull(attempt.acquire<Any>(evidence, { scope }) { error("reentry") })
            result
        })
        assertNull(attempt.acquire<Any>(evidence, { scope }) { error("replay") })
        assertEquals(0, result.discarded)
    }

    @Test fun rejectAndReleaseOnlyTheNewIconIfAnyScopeHasChanged() {
        val changes = listOf(scope.copy(process = 3), scope.copy(window = 8), scope.copy(catalog = 9),
            scope.copy(appearance = 10), scope.copy(display = 1), scope.copy(densityDpi = 320))
        for (changed in changes) {
            val result = PrivateIcon()
            var current = scope
            val attempt = Route3NativeIconSample(target, scope)
            assertNull(attempt.acquire(evidence, { current }) { current = changed; result })
            assertEquals(1, result.discarded)
        }
    }

    @Test fun staleSourceAndSecondReadFaultNeverPublish() {
        val stale = Route3NativeIconSample(target, scope)
        assertNull(stale.acquire<Any>(evidence, { null }) { error("stale source") })
        val fault = Route3NativeIconSample(target, scope)
        var reads = 0
        val result = PrivateIcon()
        assertNull(fault.acquire(evidence, { if (++reads == 1) scope else throw NoSuchMethodError() }) { result })
        assertEquals(1, result.discarded)
    }
}
