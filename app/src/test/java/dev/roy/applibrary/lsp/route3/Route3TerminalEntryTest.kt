package dev.roy.applibrary.lsp.route3

import dev.roy.applibrary.lsp.common.TerminalGesture
import dev.roy.applibrary.lsp.common.TerminalGesture.Action
import dev.roy.applibrary.lsp.route3.Route3TerminalHandoff.Observation
import dev.roy.applibrary.lsp.route3.Route3TerminalHandoff.Outcome
import org.junit.Assert.*
import org.junit.Test

class Route3TerminalEntryTest {
    private class Fixture {
        val events = mutableListOf<String>()
        val window = Any()
        val hostId = Any()
        var stamp: TerminalGesture.Eligibility? = TerminalGesture.Eligibility(
            window, hostId, 5L, TerminalGesture.Bounds(0f, 0f, 400f, 600f), false, 9L, Any(),
        )
        var prepareExtra: () -> Unit = {}
        var previewExtra: () -> Unit = {}
        var commitExtra: () -> Unit = {}
        private val host = object : Route3Session.Host {
            override fun prepare(token: Route3Session.Token) = afterPrepare(token)
            override fun preview(token: Route3Session.Token, progress: Float) {
                assertEquals(1f, progress, 0f)
                events += "preview"; previewExtra()
            }
            override fun commit(token: Route3Session.Token) = afterCommit(token)
            override fun cancel(token: Route3Session.Token) { events += "cancel" }
            override fun release(token: Route3Session.Token, reason: Route3Session.ReleaseReason) { events += "release:$reason" }
            override fun handleBack(token: Route3Session.Token) = Route3Session.Navigation.Native
        }
        val session = Route3Session(window, host).also { it.setEnabled(true) }
        var now = 1_000L
        var alarm: (() -> Unit)? = null
        var deadline: Long? = null
        var refuseAlarm = false
        var synchronousAlarm = false
        var cancellations = 0
        val entry = Route3TerminalEntry(TerminalGesture(10f, 800f), session, { now }, Route3TerminalEntry.Alarms { at, expire ->
            deadline = at
            if (refuseAlarm) null else {
                alarm = expire
                if (synchronousAlarm) expire()
                Route3TerminalEntry.CancelAlarm { cancellations++; alarm = null }
            }
        })

        private fun afterPrepare(token: Route3Session.Token) {
            events += "prepare"
            prepareExtra()
            session.onPrepared(token, true)
        }
        private fun afterCommit(token: Route3Session.Token) {
            events += "commit"
            session.onCommitted(token, true)
            commitExtra()
        }

        fun event(action: Action, down: Long = 100L, original: () -> Boolean = { false }): Boolean {
            val (offset, x) = when (action) {
                Action.Down -> 0L to 340f
                Action.Move -> 10L to 200f
                else -> 20L to 80f
            }
            val sample = TerminalGesture.Sample(action, down, down + offset, 3, 4098, 0, 1, x, 250f)
            return entry.dispatch(sample, { stamp }) { events += "native:$action"; original() }
        }
        fun swipe(down: Long = 100L) = listOf(event(Action.Down, down), event(Action.Move, down), event(Action.Up, down))
        fun evidence(request: Route3TerminalHandoff, outcome: Outcome = Outcome.ReleasedToWorkspace) =
            Observation(request, request.terminal, request.eligibility, outcome)
        fun confirm(request: Route3TerminalHandoff, outcome: Outcome = Outcome.ReleasedToWorkspace) =
            entry.commitPrepared(evidence(request, outcome)) { stamp }
        fun home() = assertTrue(session.onFirstHomePresented(window))
    }

    @Test fun noHomeProofNoPreparationAndNoInputConsumption() {
        val f = Fixture()
        assertEquals(listOf(false, false, false), f.swipe())
        assertNull(f.entry.pendingToken)
        assertEquals(listOf("native:Down", "native:Move", "native:Up"), f.events)
    }

    @Test fun originalUpPrecedesPreparationAndCommitNeedsSeparateHandoffProof() {
        val f = Fixture(); f.home()
        f.event(Action.Down); f.event(Action.Move)
        assertTrue(f.event(Action.Up) { true })
        val request = requireNotNull(f.entry.pendingHandoff)
        assertEquals(listOf("native:Down", "native:Move", "native:Up", "prepare"), f.events)
        assertFalse(f.confirm(request, Outcome.Unknown))
        assertEquals(Route3Session.Phase.Preview, f.session.phase)
        assertTrue(f.confirm(request))
        assertEquals(Route3Session.Phase.Visible, f.session.phase)
        assertNull(f.entry.pendingToken)
        assertFalse(f.confirm(request))
    }

    @Test fun unrelatedTerminalOrOwnerCannotConfirmOrRevokeTheCurrentRequest() {
        val f = Fixture(); f.home(); f.swipe()
        val request = requireNotNull(f.entry.pendingHandoff)
        val other = Route3TerminalHandoff(request.token, request.eligibility, request.terminal)
        val terminal = request.terminal
        val owner = request.eligibility
        val invalid = listOf(
            f.evidence(other),
            Observation(request, terminal.copy(upAt = terminal.upAt + 1), owner, Outcome.ReleasedToWorkspace),
            Observation(request, terminal.copy(device = terminal.device + 1), owner, Outcome.NativeTakeover),
            Observation(request, terminal.copy(source = terminal.source + 1), owner, Outcome.ReleasedToWorkspace),
            Observation(request, terminal.copy(pointer = terminal.pointer + 1), owner, Outcome.ReleasedToWorkspace),
            Observation(request, terminal, owner.copy(window = Any()), Outcome.ReleasedToWorkspace),
            Observation(request, terminal, owner.copy(host = Any()), Outcome.ReleasedToWorkspace),
            Observation(request, terminal, owner.copy(sequence = owner.sequence + 1), Outcome.ReleasedToWorkspace),
        )
        for (observation in invalid) {
            assertFalse(f.entry.commitPrepared(observation, { error("unrelated layout read") }) { error("unrelated host read") })
            assertSame(request, f.entry.pendingHandoff)
        }
        assertTrue(f.confirm(request))
        assertFalse(f.confirm(request))
    }

    @Test fun matchingNativeCancelOrTakeoverRevokesWithoutWaitingForLayout() {
        for (outcome in listOf(Outcome.NativeTakeover, Outcome.Cancelled)) {
            val f = Fixture(); f.home(); f.swipe()
            val request = requireNotNull(f.entry.pendingHandoff)
            assertFalse(f.entry.commitPrepared(f.evidence(request, outcome), { error("layout read on refusal") }) { f.stamp })
            assertNull(f.entry.pendingHandoff)
            assertNull(f.alarm)
            assertEquals(listOf("cancel", "release:Cancelled"), f.events.takeLast(2))
        }
    }

    @Test fun nativeCancelAndWindowReplacementCannotIssueARequest() {
        val f = Fixture(); f.home()
        f.event(Action.Down); f.event(Action.Move); f.event(Action.Cancel); f.event(Action.Up)
        f.event(Action.Down, 200L); f.event(Action.Move, 200L)
        f.event(Action.Up, 200L) { f.stamp = f.stamp?.copy(window = Any()); false }
        assertFalse("prepare" in f.events)
    }

    @Test fun supersededNativeNavigationAfterTerminalCannotCommitOldPreview() {
        val f = Fixture(); f.home(); f.swipe()
        val request = requireNotNull(f.entry.pendingHandoff)
        f.stamp = f.stamp?.copy(sequence = 10L)
        assertFalse(f.confirm(request))
        assertFalse("preview" in f.events)
        assertFalse("commit" in f.events)
        assertEquals(listOf("cancel", "release:Cancelled"), f.events.takeLast(2))
    }

    @Test fun hostChangeDuringPreviewIsRecheckedBeforeCommit() {
        val f = Fixture(); f.home(); f.swipe()
        val request = requireNotNull(f.entry.pendingHandoff)
        f.previewExtra = { f.stamp = null }
        assertFalse(f.confirm(request))
        assertTrue("preview" in f.events)
        assertFalse("commit" in f.events)
        assertNull(f.session.token)
    }

    @Test fun reentrantNativeDeliveryDuringPreparationWithdrawsToken() {
        val f = Fixture(); f.home()
        f.prepareExtra = { f.event(Action.Down, 200L) { true } }
        f.swipe()
        assertNull(f.entry.pendingToken)
        assertEquals(listOf("prepare", "native:Down", "cancel", "release:Cancelled"), f.events.takeLast(4))
        f.swipe(300L)
        assertEquals(1, f.events.count { it == "prepare" })
    }

    @Test fun reentrantNativeDeliveryDuringSynchronousCommitCannotLeavePageVisible() {
        val f = Fixture(); f.home(); f.swipe()
        val request = requireNotNull(f.entry.pendingHandoff)
        f.commitExtra = { f.event(Action.Down, 200L) }
        assertFalse(f.confirm(request))
        assertNull(f.session.token)
        assertEquals("release:Cancelled", f.events.last())
    }

    @Test fun originalExceptionIsNeverReplayedOrReplacedByShelf() {
        val f = Fixture(); f.home(); f.swipe()
        val failure = IllegalStateException("native error")
        assertSame(failure, runCatching { f.event(Action.Down, 200L) { throw failure } }.exceptionOrNull())
        assertNull(f.session.token)
        f.swipe(300L)
        assertEquals(1, f.events.count { it == "prepare" })
    }

    @Test fun unconfirmedPreviewExpiresOnceWithoutRepeatingNativeInput() {
        val f = Fixture(); f.home(); f.swipe()
        val request = requireNotNull(f.entry.pendingHandoff)
        assertEquals(1_750L, f.deadline)
        val queued = requireNotNull(f.alarm)
        f.now = 1_750L
        queued(); queued()
        assertNull(f.entry.pendingToken)
        assertFalse(f.confirm(request))
        assertEquals(1, f.cancellations)
        assertEquals(3, f.events.count { it.startsWith("native:") })
        assertEquals(listOf("cancel", "release:Cancelled"), f.events.takeLast(2))
    }

    @Test fun delayedAlarmDoesNotExtendConfirmationAndLayoutCanWaitWithinDeadline() {
        val f = Fixture(); f.home(); f.swipe()
        val request = requireNotNull(f.entry.pendingHandoff)
        f.now = 1_749L
        assertFalse(f.entry.commitPrepared(f.evidence(request), { false }) { f.stamp })
        assertSame(request, f.entry.pendingHandoff)
        f.now++
        assertFalse(f.entry.commitPrepared(f.evidence(request), { error("expired layout read") }) { f.stamp })
        assertNull(f.session.token)
        assertNull(f.alarm)
        assertFalse("commit" in f.events)
    }

    @Test fun commitThatRunsPastTheDeadlineCannotLeavePageVisible() {
        val f = Fixture(); f.home(); f.swipe()
        val request = requireNotNull(f.entry.pendingHandoff)
        f.commitExtra = { f.now = 1_750L }
        assertFalse(f.confirm(request))
        assertNull(f.session.token)
        assertNull(f.alarm)
        assertEquals("release:Cancelled", f.events.last())
    }

    @Test fun successfulCommitClearsAlarmAndLateDeliveryDoesNotCloseIt() {
        val f = Fixture(); f.home(); f.swipe()
        val request = requireNotNull(f.entry.pendingHandoff)
        val oldCallback = requireNotNull(f.alarm)
        assertTrue(f.confirm(request))
        f.now = 1_751L
        oldCallback()
        assertSame(request.token, f.session.token)
        assertEquals(Route3Session.Phase.Visible, f.session.phase)
        assertEquals(1, f.cancellations)
    }

    @Test fun schedulingRefusalAndSynchronousAlarmFailClosed() {
        for (synchronous in listOf(false, true)) {
            val f = Fixture(); f.home()
            f.refuseAlarm = !synchronous
            f.synchronousAlarm = synchronous
            assertEquals(listOf(false, false, false), f.swipe())
            assertNull(f.entry.pendingToken)
            assertNull(f.session.token)
            assertNull(f.alarm)
            assertEquals(1, f.events.count { it == "release:Cancelled" })
        }
    }

    @Test fun nativeCancelRevokesWaitingPreviewEvenWithTimeRemaining() {
        val f = Fixture(); f.home(); f.swipe()
        assertNotNull(f.entry.pendingToken)
        assertTrue(f.event(Action.Cancel) { true })
        assertNull(f.entry.pendingToken)
        assertNull(f.alarm)
        assertEquals(listOf("native:Cancel", "cancel", "release:Cancelled"), f.events.takeLast(3))
    }

    @Test fun eligibilityFaultDoesNotBreakOriginalResult() {
        val f = Fixture(); f.home()
        val sample = TerminalGesture.Sample(Action.Down, 50L, 50L, 3, 4098, 0, 1, 300f, 250f)
        val failure = IllegalStateException("stamp unavailable")
        assertEquals(12, f.entry.dispatch(sample, { throw failure }) { 12 })
        assertSame(failure, f.entry.lastFailure)
        f.swipe()
        assertFalse("prepare" in f.events)
    }
}
