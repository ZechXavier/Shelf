package dev.roy.applibrary.lsp.route2

import org.junit.Assert.*
import org.junit.Test

class Route2PlaybackLeaseTest {
    private class FakeNativeHost {
        val lease = Route2PlaybackLease()
        var owns = true
        var dispatchCalls = 0
        var playerStartCalls = 0
        var resetCalls = 0
        var previewSeekCalls = 0
        var outcome = "none"

        fun preview(fraction: Float) {
            check(lease.stage == Route2PlaybackLease.Stage.Preview && owns)
            assertTrue(fraction in 0f..1f)
            previewSeekCalls++
        }
        fun commit(reenter: String? = null, dispatchThrows: Boolean = false, startThrows: Boolean = false) {
            check(lease.beginDispatch(owns))
            dispatchCalls++
            when (reenter) {
                "pause" -> interrupt()
                "nativeTakeover" -> { owns=false; interrupt() }
            }
            if (dispatchThrows) {
                lease.abandonWithoutRecovery()
                outcome="uncertain"
                return
            }
            val action=lease.dispatchReturned(owns)
            if(action!=Route2PlaybackLease.Action.ContinueCommitByStartingSamePlayer) {
                outcome="uncertain"
                return
            }
            playerStartCalls++
            if (startThrows) { lease.abandonWithoutRecovery(); outcome="uncertain"; return }
            if (reenter == "pauseDuringPlayerStart" || reenter == "takeoverDuringPlayerStart") {
                if (reenter == "takeoverDuringPlayerStart") owns = false
                interrupt()
            }
            lease.rootStarted()
            val finished=lease.startReturned(owns,true)
            if (finished!=Route2PlaybackLease.Action.None) outcome="uncertain"
            if(reenter=="pause") outcome="uncertain"
        }
        fun interrupt() {
            when(lease.interrupt(owns)) {
                Route2PlaybackLease.Action.ResetOwnedPreview -> { resetCalls++; outcome="cancelled" }
                Route2PlaybackLease.Action.None -> Unit // deferred through dispatch/player start
                Route2PlaybackLease.Action.PreserveNativeOwner -> outcome="uncertain"
                Route2PlaybackLease.Action.HostTookOver -> outcome="uncertain"
                else -> fail("unexpected lease action")
            }
        }
        fun abandon() {
            if (!owns) { lease.interrupt(false); outcome="uncertain"; return }
            when (lease.stage) {
                Route2PlaybackLease.Stage.Preview -> interrupt()
                Route2PlaybackLease.Stage.Dispatching, Route2PlaybackLease.Stage.Starting -> lease.interrupt(true)
                Route2PlaybackLease.Stage.Playing, Route2PlaybackLease.Stage.Done -> { lease.abandonWithoutRecovery(); outcome="uncertain" }
            }
        }
        fun watchdog() = interrupt()
    }

    @Test fun sourcePreviewCancellationResetsOnlyTheExactOwnedLeaseOnce() {
        val h=FakeNativeHost();h.preview(.42f);h.interrupt();h.interrupt()
        assertEquals(1,h.previewSeekCalls);assertEquals(1,h.resetCalls)
        assertEquals("cancelled",h.outcome);assertEquals(Route2PlaybackLease.Stage.Done,h.lease.stage)
    }

    @Test fun reentrantPauseDuringDispatchDefersCleanupAndStartsSamePlayer() {
        val h=FakeNativeHost();h.commit(reenter="pause")
        assertEquals(1,h.dispatchCalls);assertEquals(1,h.playerStartCalls);assertEquals(0,h.resetCalls)
        assertEquals("uncertain",h.outcome);assertEquals(Route2PlaybackLease.Stage.Done,h.lease.stage)
    }

        @Test
    fun reentrantPauseDuringPlayerStartPreservesTheNativeOwner() {
        val h=FakeNativeHost();h.commit(reenter="pauseDuringPlayerStart")
        assertEquals(1,h.playerStartCalls);assertEquals(0,h.resetCalls);assertEquals("uncertain",h.outcome)
    }

    @Test fun reentrantDisposeDuringDispatchCannotDropUnstartedNativeTarget() {
        val h=FakeNativeHost()
        assertTrue(h.lease.beginDispatch(true))
        h.interrupt() // Activity pause
        h.abandon() // Window disposal immediately follows pause
        assertEquals(Route2PlaybackLease.Stage.Dispatching,h.lease.stage)
        assertEquals(0,h.resetCalls)
        val action=h.lease.dispatchReturned(true)
        assertEquals(Route2PlaybackLease.Action.ContinueCommitByStartingSamePlayer,action)
        h.playerStartCalls++
        h.lease.rootStarted()
        assertEquals(Route2PlaybackLease.Action.PreserveNativeOwner,h.lease.startReturned(true,true))
        assertEquals(1,h.playerStartCalls); assertEquals(0,h.resetCalls)
    }

    @Test fun takeoverDuringDispatchNeverStartsOrResetsSupersedingPlayback() {
        val h=FakeNativeHost();h.commit(reenter="nativeTakeover")
        assertEquals(1,h.dispatchCalls);assertEquals(0,h.playerStartCalls);assertEquals(0,h.resetCalls)
        assertEquals("uncertain",h.outcome)
    }

    @Test fun pauseAfterNativePlayerStartAbandonsObservationWithoutCancellingHost() {
        val h=FakeNativeHost();h.commit();h.watchdog()
        assertEquals(1,h.playerStartCalls);assertEquals(0,h.resetCalls);assertEquals("uncertain",h.outcome)
    }

    @Test fun dispatchExceptionDoesNotGuessAtCurrentAnimator() {
        val h=FakeNativeHost();h.commit(dispatchThrows=true)
        assertEquals(1,h.dispatchCalls);assertEquals(0,h.playerStartCalls);assertEquals(0,h.resetCalls)
        assertEquals(Route2PlaybackLease.Stage.Done,h.lease.stage);assertEquals("uncertain",h.outcome)
    }

    @Test fun startExceptionDoesNotResetPublishedState() {
        val h=FakeNativeHost();h.commit(startThrows=true)
        assertEquals(1,h.playerStartCalls);assertEquals(0,h.resetCalls);assertEquals("uncertain",h.outcome)
    }

    @Test fun failedPreflightOrPartialFactoryDoesNotResetUnownedState() {
        val h=FakeNativeHost();h.owns=false;h.interrupt()
        assertEquals(0,h.dispatchCalls);assertEquals(0,h.playerStartCalls);assertEquals(0,h.resetCalls)
        assertEquals("uncertain",h.outcome)
    }

    @Test fun normalCommitOwnsExactlyOneDispatchAndOneStart() {
        val h=FakeNativeHost();h.preview(.7f);h.commit()
        assertEquals(1,h.dispatchCalls);assertEquals(1,h.playerStartCalls);assertEquals(0,h.resetCalls)
        assertEquals(Route2PlaybackLease.Stage.Playing,h.lease.stage)
    }
}
