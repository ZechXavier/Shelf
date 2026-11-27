package dev.roy.applibrary.lsp.route3

import dev.roy.applibrary.lsp.common.TerminalGesture
import dev.roy.applibrary.lsp.common.TerminalGesture.Action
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
        fun confirm(token: Route3Session.Token, ready: Boolean = true) = entry.commitPrepared(token, ready) { stamp }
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
        val token = requireNotNull(f.entry.pendingToken)
        assertEquals(listOf("native:Down", "native:Move", "native:Up", "prepare"), f.events)
        assertFalse(f.confirm(token, ready = false))
        assertEquals(Route3Session.Phase.Preview, f.session.phase)
        assertTrue(f.confirm(token))
        assertEquals(Route3Session.Phase.Visible, f.session.phase)
        assertNull(f.entry.pendingToken)
        assertFalse(f.confirm(token))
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
        val token = requireNotNull(f.entry.pendingToken)
        f.stamp = f.stamp?.copy(sequence = 10L)
        assertFalse(f.confirm(token))
        assertFalse("preview" in f.events)
        assertFalse("commit" in f.events)
        assertEquals(listOf("cancel", "release:Cancelled"), f.events.takeLast(2))
    }

    @Test fun hostChangeDuringPreviewIsRecheckedBeforeCommit() {
        val f = Fixture(); f.home(); f.swipe()
        val token = requireNotNull(f.entry.pendingToken)
        f.previewExtra = { f.stamp = null }
        assertFalse(f.confirm(token))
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
        val token = requireNotNull(f.entry.pendingToken)
        f.commitExtra = { f.event(Action.Down, 200L) }
        assertFalse(f.confirm(token))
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
        val token = requireNotNull(f.entry.pendingToken)
        assertEquals(1_750L, f.deadline)
        val queued = requireNotNull(f.alarm)
        f.now = 1_750L
        queued(); queued()
        assertNull(f.entry.pendingToken)
        assertFalse(f.confirm(token))
        assertEquals(1, f.cancellations)
        assertEquals(3, f.events.count { it.startsWith("native:") })
        assertEquals(listOf("cancel", "release:Cancelled"), f.events.takeLast(2))
    }

    @Test fun delayedAlarmDoesNotExtendConfirmationAndLayoutCanWaitWithinDeadline() {
        val f = Fixture(); f.home(); f.swipe()
        val token = requireNotNull(f.entry.pendingToken)
        f.now = 1_749L
        assertFalse(f.entry.commitPrepared(token, true, { false }) { f.stamp })
        assertSame(token, f.entry.pendingToken)
        f.now++
        assertFalse(f.entry.commitPrepared(token, true, { error("expired layout read") }) { f.stamp })
        assertNull(f.session.token)
        assertNull(f.alarm)
        assertFalse("commit" in f.events)
    }

    @Test fun commitThatRunsPastTheDeadlineCannotLeavePageVisible() {
        val f = Fixture(); f.home(); f.swipe()
        val token = requireNotNull(f.entry.pendingToken)
        f.commitExtra = { f.now = 1_750L }
        assertFalse(f.confirm(token))
        assertNull(f.session.token)
        assertNull(f.alarm)
        assertEquals("release:Cancelled", f.events.last())
    }

    @Test fun successfulCommitClearsAlarmAndLateDeliveryDoesNotCloseIt() {
        val f = Fixture(); f.home(); f.swipe()
        val token = requireNotNull(f.entry.pendingToken)
        val oldCallback = requireNotNull(f.alarm)
        assertTrue(f.confirm(token))
        f.now = 1_751L
        oldCallback()
        assertSame(token, f.session.token)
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
