package dev.roy.applibrary.lsp.route2

import dev.roy.applibrary.lsp.route2.Route2HomeRequests.Completion
import dev.roy.applibrary.lsp.route2.Route2HomeRequests.NativeTarget
import dev.roy.applibrary.lsp.route2.Route2HomeRequests.Route
import dev.roy.applibrary.lsp.route2.Route2HomeRequests.Source
import org.junit.Assert.*
import org.junit.Test

class Route2HomeRequestsTest {
    @Test fun fourObservedDelaysRouteOnlyTheCapturedRequest() {
        for (delayMs in listOf(3, 6, 6, 5)) {
            val adapter = FakeNativeAdapter()
            val request = Any()
            val token = adapter.home.beginHome(request, adapter.window, 7, Source.VerifiedHome)!!
            assertTrue(adapter.home.onAccepted(token, true))
            val delayed = adapter.deferNormal(request, 7, delayMs)
            assertEquals(Route.AllApps, delayed.run())
            assertEquals(delayMs, delayed.delayForReplayMs)
            assertEquals(Route2HomeRequests.Snapshot(true, false, true), adapter.home.snapshot)
            assertTrue(adapter.home.onCompleted(token, Completion.Natural))
            assertEquals(Route2HomeRequests.Snapshot(true, true, true), adapter.home.snapshot)
        }
    }

    @Test fun naturalCompletionCanPrecedeAcceptanceAndDelayedRouting() {
        val window = Any()
        val home = Route2HomeRequests(window)
        val request = Any()
        val token = home.beginHome(request, window, 1, Source.VerifiedHome)!!
        assertTrue(home.onCompleted(token, Completion.Natural))
        assertEquals(Route2HomeRequests.Snapshot(false, true, false), home.snapshot)
        assertTrue(home.onAccepted(token, true))
        assertEquals(Route.AllApps, home.route(request, window, 1, Source.VerifiedHome, NativeTarget.Normal))
        assertEquals(Route2HomeRequests.Snapshot(true, true, true), home.snapshot)
    }

    @Test fun aRouteBeforeAcceptanceKeepsNativeAndRevokesTheDecision() {
        val window = Any()
        val home = Route2HomeRequests(window)
        val request = Any()
        val token = home.beginHome(request, window, 1, Source.VerifiedHome)!!
        assertEquals(Route.Native, home.route(request, window, 1, Source.VerifiedHome, NativeTarget.Normal))
        assertFalse(home.onAccepted(token, true))
        assertFalse(home.onCompleted(token, Completion.Natural))
        assertNull(home.snapshot)
    }

    @Test fun nestedOverloadsAndDeferredCommitAreIdempotentForOneRequest() {
        val adapter = FakeNativeAdapter()
        val request = Any()
        val token = adapter.home.beginHome(request, adapter.window, 1, Source.VerifiedHome)!!
        adapter.home.onAccepted(token, true)
        repeat(3) {
            assertEquals(Route.AllApps, adapter.deferNormal(request, 1, 0).run())
        }
        adapter.home.onCompleted(token, Completion.Natural)
        assertEquals(Route.AllApps, adapter.deferNormal(request, 1, 100).run())
        assertEquals(Route2HomeRequests.Snapshot(true, true, true), adapter.home.snapshot)
    }

    @Test fun differentRequestWithinTheSameReplayDelayRemainsNative() {
        val adapter = FakeNativeAdapter()
        val original = Any()
        val token = adapter.home.beginHome(original, adapter.window, 1, Source.VerifiedHome)!!
        adapter.home.onAccepted(token, true)
        assertEquals(Route.Native, adapter.deferNormal(Any(), 1, 3).run())
        assertEquals(Route.Native, adapter.deferNormal(original, 1, 3).run())
        assertFalse(adapter.home.onCompleted(token, Completion.Natural))
    }

    @Test fun equalRequestAndWindowObjectsCannotImpersonateTheirIdentities() {
        data class Identity(val value: Int)
        for (replaceRequest in listOf(false, true)) {
            val window = Identity(1)
            val home = Route2HomeRequests(window)
            val request = Identity(2)
            val token = home.beginHome(request, window, 1, Source.VerifiedHome)!!
            home.onAccepted(token, true)
            val actualRequest = if (replaceRequest) Identity(2) else request
            val actualWindow = if (replaceRequest) window else Identity(1)
            assertEquals(Route.Native, home.route(actualRequest, actualWindow, 1, Source.VerifiedHome, NativeTarget.Normal))
            assertNull(home.snapshot)
        }
    }

    @Test fun overviewAndOtherNativeTargetsRevokeEvenTheMatchingRequest() {
        for (target in listOf(NativeTarget.Overview, NativeTarget.Other)) {
            val adapter = FakeNativeAdapter()
            val request = Any()
            val token = adapter.home.beginHome(request, adapter.window, 1, Source.VerifiedHome)!!
            adapter.home.onAccepted(token, true)
            assertEquals(Route.Native, adapter.home.route(request, adapter.window, 1, Source.VerifiedHome, target))
            assertNull(adapter.home.snapshot)
            assertEquals(Route.Native, adapter.deferNormal(request, 1, 0).run())
        }
    }

    @Test fun unknownSourceIsNativeAtBothEntryAndRoute() {
        val adapter = FakeNativeAdapter()
        assertNull(adapter.home.beginHome(Any(), adapter.window, 1, Source.Unknown))
        val request = Any()
        val token = adapter.home.beginHome(request, adapter.window, 1, Source.VerifiedHome)!!
        adapter.home.onAccepted(token, true)
        assertEquals(Route.Native, adapter.home.route(request, adapter.window, 1, Source.Unknown, NativeTarget.Normal))
        assertNull(adapter.home.snapshot)
    }

    @Test fun independentHomeDuringCollapseRevokesTheOldRequestAndStaysNative() {
        val adapter = FakeNativeAdapter()
        val first = Any()
        val token = adapter.home.beginHome(first, adapter.window, 1, Source.VerifiedHome)!!
        adapter.home.onAccepted(token, true)
        assertNull(adapter.home.beginHome(Any(), adapter.window, 1, Source.VerifiedHome))
        assertNull(adapter.home.beginHome(Any(), adapter.window, 1, Source.VerifiedHome))
        assertEquals(Route.Native, adapter.deferNormal(first, 1, 5).run())
        assertFalse(adapter.home.onCompleted(token, Completion.Natural))
        assertNull(adapter.home.snapshot)
    }

    @Test fun repeatedOuterHomeEntryCannotRearmTheSameRequest() {
        val adapter = FakeNativeAdapter()
        val request = Any()
        val token = adapter.home.beginHome(request, adapter.window, 1, Source.VerifiedHome)!!
        adapter.home.onAccepted(token, true)
        assertNull(adapter.home.beginHome(request, adapter.window, 1, Source.VerifiedHome))
        assertNull(adapter.home.beginHome(request, adapter.window, 2, Source.VerifiedHome))
        assertFalse(adapter.home.onCompleted(token, Completion.Natural))
        assertEquals(Route.Native, adapter.deferNormal(request, 1, 6).run())
    }

    @Test fun aCompletedFolderGenerationCannotBeCollapsedByTheNextHomeAgain() {
        val adapter = FakeNativeAdapter()
        val token = adapter.home.beginHome(Any(), adapter.window, 1, Source.VerifiedHome)!!
        adapter.home.onAccepted(token, true)
        adapter.home.onCompleted(token, Completion.Natural)
        assertNull(adapter.home.beginHome(Any(), adapter.window, 1, Source.VerifiedHome))
        assertNull(adapter.home.snapshot)
    }

    @Test fun aNewlyOpenedFolderCanHaveItsOwnNewHomeRequest() {
        val adapter = FakeNativeAdapter()
        val first = Any()
        val token = adapter.home.beginHome(first, adapter.window, 1, Source.VerifiedHome)!!
        adapter.home.onAccepted(token, true)
        adapter.home.onCompleted(token, Completion.Natural)
        val second = Any()
        val next = adapter.home.beginHome(second, adapter.window, 2, Source.VerifiedHome)!!
        assertFalse(adapter.home.onCompleted(token, Completion.Forced))
        assertTrue(adapter.home.onAccepted(next, true))
        assertEquals(Route.AllApps, adapter.deferNormal(second, 2, 0).run())
        // A stale first request is never granted the second request's decision.
        assertEquals(Route.Native, adapter.deferNormal(first, 1, 0).run())
    }

    @Test fun failureOrForcedCleanupCannotBeRecordedAsNaturalSuccess() {
        for (completion in listOf(Completion.Forced, Completion.Cancelled)) {
            val adapter = FakeNativeAdapter()
            val request = Any()
            val token = adapter.home.beginHome(request, adapter.window, 1, Source.VerifiedHome)!!
            adapter.home.onAccepted(token, true)
            assertTrue(adapter.home.onCompleted(token, completion))
            assertNull(adapter.home.snapshot)
            assertFalse(adapter.home.onCompleted(token, Completion.Natural))
            assertEquals(Route.Native, adapter.deferNormal(request, 1, 0).run())
        }
    }

    @Test fun rejectedCollapseAndLateAcceptanceHaveNoRoutingAuthority() {
        val adapter = FakeNativeAdapter()
        val request = Any()
        val token = adapter.home.beginHome(request, adapter.window, 1, Source.VerifiedHome)!!
        assertTrue(adapter.home.onAccepted(token, false))
        assertFalse(adapter.home.onAccepted(token, true))
        assertEquals(Route.Native, adapter.deferNormal(request, 1, 0).run())
    }

    @Test fun folderOwnershipChangeRevokesTheRequest() {
        val adapter = FakeNativeAdapter()
        val request = Any()
        val token = adapter.home.beginHome(request, adapter.window, 1, Source.VerifiedHome)!!
        adapter.home.onAccepted(token, true)
        assertEquals(Route.Native, adapter.deferNormal(request, 2, 0).run())
        assertEquals(Route.Native, adapter.deferNormal(request, 1, 0).run())
        assertFalse(adapter.home.onCompleted(token, Completion.Natural))
    }

    @Test fun windowEndInvalidatesCallbacksAndDisallowsNewRequests() {
        val adapter = FakeNativeAdapter()
        val request = Any()
        val token = adapter.home.beginHome(request, adapter.window, 1, Source.VerifiedHome)!!
        adapter.home.onAccepted(token, true)
        adapter.home.endWindow()
        assertFalse(adapter.home.onCompleted(token, Completion.Natural))
        assertEquals(Route.Native, adapter.deferNormal(request, 1, 0).run())
        assertNull(adapter.home.beginHome(Any(), adapter.window, 2, Source.VerifiedHome))
    }

    @Test fun explicitRevocationCoversDisableAndCancelledNavigation() {
        val adapter = FakeNativeAdapter()
        val request = Any()
        val token = adapter.home.beginHome(request, adapter.window, 1, Source.VerifiedHome)!!
        adapter.home.onAccepted(token, true)
        adapter.home.revoke()
        adapter.home.revoke()
        assertNull(adapter.home.snapshot)
        assertFalse(adapter.home.onAccepted(token, true))
        assertEquals(Route.Native, adapter.deferNormal(request, 1, 0).run())
    }

    @Test fun missingFolderAndUnknownNewRequestAlsoRevokeOldAuthority() {
        for (unknown in listOf(false, true)) {
            val adapter = FakeNativeAdapter()
            val first = Any()
            val token = adapter.home.beginHome(first, adapter.window, 1, Source.VerifiedHome)!!
            adapter.home.onAccepted(token, true)
            assertNull(adapter.home.beginHome(
                Any(), adapter.window, if (unknown) 2 else null,
                if (unknown) Source.Unknown else Source.VerifiedHome,
            ))
            assertFalse(adapter.home.onCompleted(token, Completion.Natural))
            assertEquals(Route.Native, adapter.deferNormal(first, 1, 0).run())
        }
    }

    @Test fun anotherModelsTokenCannotAcceptOrCompleteThisRequest() {
        val first = FakeNativeAdapter()
        val firstToken = first.home.beginHome(Any(), first.window, 1, Source.VerifiedHome)!!
        val second = FakeNativeAdapter()
        second.home.beginHome(Any(), second.window, 1, Source.VerifiedHome)!!
        assertFalse(second.home.onAccepted(firstToken, true))
        assertFalse(second.home.onCompleted(firstToken, Completion.Natural))
        assertEquals(Route2HomeRequests.Snapshot(false, false, false), second.home.snapshot)
    }

    @Test fun anotherWindowsRequestRevokesTheOldDecision() {
        val adapter = FakeNativeAdapter()
        val request = Any()
        val token = adapter.home.beginHome(request, adapter.window, 1, Source.VerifiedHome)!!
        adapter.home.onAccepted(token, true)
        assertNull(adapter.home.beginHome(Any(), Any(), 2, Source.VerifiedHome))
        assertFalse(adapter.home.onCompleted(token, Completion.Natural))
        assertEquals(Route.Native, adapter.deferNormal(request, 1, 0).run())
    }

    @Test fun cancelledGenerationCannotBeRearmedWithoutNewOwnership() {
        val adapter = FakeNativeAdapter()
        val token = adapter.home.beginHome(Any(), adapter.window, 1, Source.VerifiedHome)!!
        adapter.home.onAccepted(token, false)
        assertNull(adapter.home.beginHome(Any(), adapter.window, 1, Source.VerifiedHome))
        assertNotNull(adapter.home.beginHome(Any(), adapter.window, 2, Source.VerifiedHome))
    }

    private class FakeNativeAdapter {
        val window = Any()
        val home = Route2HomeRequests(window)

        fun deferNormal(request: Any, folderGeneration: Long, delayForReplayMs: Int) =
            DeferredNormal(request, folderGeneration, delayForReplayMs)

        inner class DeferredNormal(
            private val capturedRequest: Any,
            private val capturedFolderGeneration: Long,
            val delayForReplayMs: Int,
        ) {
            // The replay delay is test metadata. Identity supplies the routing evidence.
            fun run(): Route = home.route(
                capturedRequest, window, capturedFolderGeneration,
                Source.VerifiedHome, NativeTarget.Normal,
            )
        }
    }
}
