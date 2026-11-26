package dev.roy.applibrary.lsp.route2

import dev.roy.applibrary.lsp.route2.Route2Coordinator.Phase
import org.junit.Assert.*
import org.junit.Test

class Route2CoordinatorTest {
    @Test fun bothOriginsUseTheSameNativeSurfaceAndNeedCommitCompletion() {
        val host = FakeHost()
        val original = host.currentSurface
        val core = host.coordinator()

        for (origin in EntryOrigin.entries) {
            val token = core.begin(origin)!!
            assertEquals(Phase.Preparing, core.phase)
            assertEquals(origin, core.origin)
            assertFalse(core.preview(token, 0.5f))
            assertFalse(core.commit(token))
            assertTrue(core.onPrepared(token, true))
            assertEquals(Phase.Preview, core.phase)
            assertTrue(core.preview(token, 0.5f))
            assertTrue(core.commit(token))
            assertEquals(Phase.Committing, core.phase)
            assertTrue(core.onCommitted(token, true))
            assertEquals(Phase.Visible, core.phase)
            assertTrue(original.hasSameIdentity(host.currentSurface))
            core.release(ReleaseReason.NativeExit)
            assertEquals(Phase.Idle, core.phase)
            assertNull(core.origin)
        }

        assertEquals(2, host.events.count { it == "prepare" })
        assertEquals(2, host.events.count { it == "commit" })
        assertEquals(2, host.events.count { it == "release" })
        assertFalse(host.events.contains("cancel"))
        assertEquals(listOf(EntryOrigin.NativeDrawer, EntryOrigin.Library), host.origins)
    }

    @Test fun preparationFailureCancelsAndReleasesPartialAcquisitionExactlyOnce() {
        val host = FakeHost()
        val core = host.coordinator()
        val token = core.begin(EntryOrigin.Library)!!
        assertTrue(core.onPrepared(token, false))
        assertFalse(core.onPrepared(token, false))
        assertFalse(core.cancel(token))
        assertFalse(core.onCommitted(token, true))
        assertEquals(listOf("prepare", "cancel", "release"), host.events)
        assertEquals(listOf(ReleaseReason.PreparationFailed), host.reasons)
        assertNull(host.owner)
        assertEquals(Phase.Idle, core.phase)
    }

    @Test fun preparationExceptionStillReleasesItsPartialAcquisition() {
        val host = FakeHost()
        val failure = IllegalStateException("prepare")
        host.duringPrepare = { throw failure }
        val core = host.coordinator()
        assertNull(core.begin(EntryOrigin.Library))
        assertSame(failure, core.lastHostFailure)
        assertEquals(listOf("prepare", "cancel", "release"), host.events)
        assertEquals(listOf(ReleaseReason.HostOperationFailed), host.reasons)
        assertNull(host.owner)
        assertEquals(Phase.Idle, core.phase)
    }

    @Test fun synchronousPreparationRejectionDoesNotReturnALiveToken() {
        val host = FakeHost()
        val core = host.coordinator()
        host.duringPrepare = { assertTrue(core.onPrepared(it, false)) }
        assertNull(core.begin(EntryOrigin.Library))
        assertEquals(listOf("prepare", "cancel", "release"), host.events)
        assertNull(host.owner)
    }

    @Test fun commitFailureCallbackAndExceptionNeverPublishVisible() {
        for (throwFailure in listOf(false, true)) {
            val host = FakeHost()
            val core = host.coordinator()
            val token = core.begin(EntryOrigin.Library)!!
            core.onPrepared(token, true)
            host.duringCommit = {
                if (throwFailure) error("commit") else assertTrue(core.onCommitted(it, false))
            }
            assertEquals(!throwFailure, core.commit(token))
            assertEquals(Phase.Idle, core.phase)
            assertFalse(core.onCommitted(token, true))
            assertEquals(listOf("prepare", "commit", "cancel", "release"), host.events)
            assertNull(host.owner)
        }
    }

    @Test fun duplicateAndOutOfOrderCompletionsCannotAdvanceTransaction() {
        val host = FakeHost()
        val core = host.coordinator()
        val token = core.begin(EntryOrigin.Library)!!
        assertFalse(core.onCommitted(token, true))
        assertTrue(core.onPrepared(token, true))
        assertFalse(core.onPrepared(token, true))
        assertTrue(core.commit(token))
        assertFalse(core.commit(token))
        assertTrue(core.onCommitted(token, true))
        assertFalse(core.onCommitted(token, true))
        assertEquals(Phase.Visible, core.phase)
        assertEquals(listOf("prepare", "commit"), host.events)
    }

    @Test fun previewHasFiniteClampedAndDeduplicatedProgress() {
        val host = FakeHost()
        val core = host.coordinator()
        val token = core.begin(EntryOrigin.Library)!!
        core.onPrepared(token, true)
        assertFalse(core.preview(token, Float.NaN))
        assertFalse(core.preview(token, Float.POSITIVE_INFINITY))
        assertTrue(core.preview(token, -1f))
        assertTrue(core.preview(token, 0.4f))
        assertTrue(core.preview(token, 0.4f))
        assertTrue(core.preview(token, 2f))
        assertEquals(listOf(0.4f, 1f), host.progress)
    }

    @Test fun newOriginWaitsForPreviousOwnershipToEnd() {
        val host = FakeHost()
        val core = host.coordinator()
        val first = core.begin(EntryOrigin.NativeDrawer)!!
        assertNull(core.begin(EntryOrigin.Library))
        core.onPrepared(first, true)
        core.commit(first)
        core.onCommitted(first, true)
        assertNull(core.begin(EntryOrigin.Library))
        core.release(ReleaseReason.NativeExit)
        val second = core.begin(EntryOrigin.Library)!!
        assertFalse(core.onPrepared(first, true))
        assertFalse(core.onCommitted(first, true))
        assertFalse(core.cancel(first))
        assertSame(second, core.currentToken)
        assertEquals(EntryOrigin.Library, core.origin)
    }

    @Test fun disablingDuringPrepareDefersCleanupUntilOemReturns() {
        val host = FakeHost()
        val core = host.coordinator()
        var old: TransitionToken? = null
        host.duringPrepare = { token ->
            old = token
            core.setEnabled(false)
            assertNull(core.begin(EntryOrigin.NativeDrawer))
            assertFalse(core.onPrepared(token, true))
            host.events.add("prepare-tail")
            host.owner = token // Simulates a final acquisition after a synchronous callback.
        }
        assertNull(core.begin(EntryOrigin.Library))
        assertEquals(listOf("prepare", "prepare-tail", "cancel", "release"), host.events)
        assertEquals(listOf(ReleaseReason.Disabled), host.reasons)
        assertNull(host.owner)
        assertFalse(core.onPrepared(old!!, true))
        assertNull(core.begin(EntryOrigin.Library))
        host.duringPrepare = null
        core.setEnabled(true)
        assertNotNull(core.begin(EntryOrigin.Library))
    }

    @Test fun synchronousCommitCompletionAndReentryAreSafe() {
        val host = FakeHost()
        val core = host.coordinator()
        val token = core.begin(EntryOrigin.Library)!!
        core.onPrepared(token, true)
        host.duringCommit = {
            assertFalse(core.commit(it))
            assertTrue(core.onCommitted(it, true))
            core.release(ReleaseReason.Overview)
            assertNull(core.begin(EntryOrigin.Library))
            host.events.add("commit-tail")
        }
        assertTrue(core.commit(token))
        assertEquals(listOf("prepare", "commit", "commit-tail", "release"), host.events)
        assertEquals(Phase.Idle, core.phase)
        assertNull(host.owner)
    }

    @Test fun overviewReleasesAndLateCallbacksCannotAffectNextEntry() {
        val host = FakeHost()
        val core = host.coordinator()
        val old = core.begin(EntryOrigin.Library)!!
        core.onPrepared(old, true)
        core.commit(old)
        core.release(ReleaseReason.Overview)
        val next = core.begin(EntryOrigin.NativeDrawer)!!
        assertFalse(core.onCommitted(old, true))
        assertSame(next, host.owner)
        assertSame(next, core.currentToken)
        assertEquals(listOf(ReleaseReason.Overview), host.reasons)
    }

    @Test fun configurationAndDestroyEndThisWindowSession() {
        for (reason in listOf(ReleaseReason.ConfigurationChanged, ReleaseReason.Destroyed)) {
            val host = FakeHost()
            val core = host.coordinator()
            val old = core.begin(EntryOrigin.Library)!!
            core.release(reason)
            core.release(reason)
            assertEquals(Phase.Unavailable, core.phase)
            assertNull(core.begin(EntryOrigin.NativeDrawer))
            assertFalse(core.onPrepared(old, true))
            assertEquals(listOf(reason), host.reasons)
        }
    }

    @Test fun anyReplacedNativeInstanceInvalidatesAtEveryBoundary() {
        val replacements = listOf<(NativeSurface) -> NativeSurface>(
            { NativeSurface(Any(), it.controller, it.store) },
            { NativeSurface(it.container, Any(), it.store) },
            { NativeSurface(it.container, it.controller, Any()) },
        )
        for (replace in replacements) {
            for (boundary in listOf("begin", "prepared", "preview", "commit", "committed")) {
                val host = FakeHost()
                val core = host.coordinator()
                var token: TransitionToken? = null
                if (boundary != "begin") token = core.begin(EntryOrigin.Library)!!
                if (boundary in listOf("preview", "commit", "committed")) core.onPrepared(token!!, true)
                if (boundary == "committed") core.commit(token!!)
                host.currentSurface = replace(host.currentSurface)
                when (boundary) {
                    "begin" -> assertNull(core.begin(EntryOrigin.Library))
                    "prepared" -> assertFalse(core.onPrepared(token!!, true))
                    "preview" -> assertFalse(core.preview(token!!, 0.5f))
                    "commit" -> assertFalse(core.commit(token!!))
                    "committed" -> assertFalse(core.onCommitted(token!!, true))
                }
                assertEquals(Phase.Unavailable, core.phase)
                assertNull(core.currentToken)
                assertEquals(if (token == null) 0 else 1, host.reasons.size)
                if (token != null) assertEquals(ReleaseReason.HostReplaced, host.reasons.single())
            }
        }
    }

    @Test fun sameDiagnosticNumberFromAnotherSessionIsNotAuthority() {
        val firstHost = FakeHost()
        val first = firstHost.coordinator()
        val firstToken = first.begin(EntryOrigin.Library)!!
        val secondHost = FakeHost()
        val second = secondHost.coordinator()
        val secondToken = second.begin(EntryOrigin.Library)!!
        assertEquals(firstToken.number, secondToken.number)
        assertFalse(second.onPrepared(firstToken, true))
        assertSame(secondToken, second.currentToken)
    }

    @Test fun cancelFailureStillReleasesAndReleaseFailureBlocksNewAcquisition() {
        for (failCancel in listOf(false, true)) {
            val host = FakeHost()
            val core = host.coordinator()
            val token = core.begin(EntryOrigin.Library)!!
            if (failCancel) host.duringCancel = { error("cancel") }
            else host.duringRelease = { error("release") }
            assertTrue(core.cancel(token))
            assertEquals(listOf("prepare", "cancel", "release"), host.events)
            assertEquals(Phase.Unavailable, core.phase)
            assertNotNull(core.lastHostFailure)
            assertNull(core.begin(EntryOrigin.Library))
            assertFalse(core.cancel(token))
        }
    }

    @Test fun synchronousPreparationSuccessIsReadyForPreviewWhenBeginReturns() {
        val host = FakeHost()
        val core = host.coordinator()
        host.duringPrepare = { core.onPrepared(it, true) }
        val token = core.begin(EntryOrigin.Library)!!
        assertEquals(Phase.Preview, core.phase)
        assertTrue(core.preview(token, 0.5f))
    }

    @Test fun previewExceptionReleasesItsLease() {
        val host = FakeHost()
        val core = host.coordinator()
        val token = core.begin(EntryOrigin.Library)!!
        core.onPrepared(token, true)
        host.duringPreview = { error("preview") }
        assertFalse(core.preview(token, 0.5f))
        assertEquals(listOf("prepare", "preview", "cancel", "release"), host.events)
        assertEquals(Phase.Idle, core.phase)
        assertNull(host.owner)
    }

    @Test fun identityReplacementInsideOemCallIsDetectedBeforeReturning() {
        val host = FakeHost()
        val core = host.coordinator()
        host.duringPrepare = {
            host.currentSurface = NativeSurface(Any(), host.currentSurface.controller, host.currentSurface.store)
        }
        assertNull(core.begin(EntryOrigin.Library))
        assertEquals(Phase.Unavailable, core.phase)
        assertEquals(listOf(ReleaseReason.HostReplaced), host.reasons)
        assertNull(host.owner)
    }

    @Test fun newIdentityWrapperWithSameNativeInstancesIsAccepted() {
        val host = FakeHost()
        val core = host.coordinator()
        val token = core.begin(EntryOrigin.Library)!!
        val previous = host.currentSurface
        host.currentSurface = NativeSurface(previous.container, previous.controller, previous.store)
        assertTrue(core.onPrepared(token, true))
        assertEquals(Phase.Preview, core.phase)
    }

    @Test fun callbacksAndAcquisitionDuringCleanupHaveNoAuthority() {
        val host = FakeHost()
        val core = host.coordinator()
        val token = core.begin(EntryOrigin.Library)!!
        host.duringCancel = {
            assertFalse(core.onPrepared(it, true))
            core.release(ReleaseReason.NativeExit)
            assertNull(core.begin(EntryOrigin.NativeDrawer))
        }
        host.duringRelease = {
            assertFalse(core.onCommitted(it, true))
            assertFalse(core.cancel(it))
            assertNull(core.begin(EntryOrigin.NativeDrawer))
        }
        core.cancel(token)
        assertEquals(listOf("prepare", "cancel", "release"), host.events)
        assertEquals(Phase.Idle, core.phase)
        assertNotNull(core.begin(EntryOrigin.NativeDrawer))
    }

    private class FakeHost : Route2Host {
        override var currentSurface = NativeSurface(Any(), Any(), Any())
        val events = mutableListOf<String>()
        val origins = mutableListOf<EntryOrigin>()
        val progress = mutableListOf<Float>()
        val reasons = mutableListOf<ReleaseReason>()
        var owner: TransitionToken? = null
        var duringPrepare: ((TransitionToken) -> Unit)? = null
        var duringPreview: ((TransitionToken) -> Unit)? = null
        var duringCommit: ((TransitionToken) -> Unit)? = null
        var duringCancel: ((TransitionToken) -> Unit)? = null
        var duringRelease: ((TransitionToken) -> Unit)? = null

        fun coordinator() = Route2Coordinator(this, currentSurface)

        override fun prepare(token: TransitionToken, origin: EntryOrigin) {
            check(owner == null)
            events.add("prepare")
            origins.add(origin)
            owner = token
            duringPrepare?.invoke(token)
        }

        override fun preview(token: TransitionToken, progress: Float) {
            check(owner === token)
            events.add("preview")
            this.progress.add(progress)
            duringPreview?.invoke(token)
        }

        override fun commit(token: TransitionToken) {
            check(owner === token)
            events.add("commit")
            duringCommit?.invoke(token)
        }

        override fun cancel(token: TransitionToken) {
            events.add("cancel")
            duringCancel?.invoke(token)
        }

        override fun release(token: TransitionToken, reason: ReleaseReason) {
            events.add("release")
            reasons.add(reason)
            duringRelease?.invoke(token)
            if (owner === token) owner = null
        }
    }
}
