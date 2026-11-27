package dev.roy.applibrary.lsp.route2

import dev.roy.applibrary.lsp.route2.Route2TerminalGesture.Action
import dev.roy.applibrary.lsp.route2.Route2TerminalGesture.Bounds
import dev.roy.applibrary.lsp.route2.Route2TerminalGesture.Eligibility
import dev.roy.applibrary.lsp.route2.Route2TerminalGesture.Sample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class Route2TerminalGestureTest {
    private data class EqualReference(val value: Int)

    private class Fixture(rtl: Boolean = false) {
        val gesture = Route2TerminalGesture(slopPx = 10f, flingThresholdPxPerSecond = 500f)
        val eligible = Eligibility(EqualReference(1), EqualReference(2), 800L,
            Bounds(10f, 20f, 1010f, 1000f), rtl, 0L, Any())
        val down = Sample(Action.Down, 100L, 100L, 4, 4098, 7, 1, 500f, 500f)
        val move = down.copy(action = Action.Move, eventTime = 110L, x = if (rtl) 680f else 320f)
        val up = move.copy(action = Action.Up, eventTime = 120L, x = if (rtl) 760f else 240f)

        fun observe(sample: Sample, stamp: Eligibility? = null) = gesture.observeAfterDispatch(sample, stamp)

        fun arm() {
            assertNull(observe(down, eligible))
            assertNull(observe(move))
        }
    }

    @Test fun pagerAndItsScrollMustBothBeAtTheSettledEdge() {
        assertEquals(true, Route2TerminalGesture.isSettledEdge(3, 3, 4, 1, false, 1200, 1200))
        assertEquals(true, Route2TerminalGesture.isSettledEdge(0, 0, 4, 1, true, 0, 0))
        assertEquals(false, Route2TerminalGesture.isSettledEdge(2, 3, 4, 1, false, 1200, 1200))
        assertEquals(false, Route2TerminalGesture.isSettledEdge(3, 3, 4, 1, false, 1230, 1200))
        assertEquals(false, Route2TerminalGesture.isSettledEdge(0, 0, 1, 2, true, 0, 0))
    }

    @Test fun invalidScreenIdentifiersNeverArm() {
        val f = Fixture()
        val invalid = f.eligible.copy(settledEdgeId = -201)
        assertNull(f.observe(f.down, invalid))
        assertNull(f.observe(f.move))
        assertNull(f.observe(f.up, invalid))
    }

    @Test fun restoredModeWithNewNativeIdentityDoesNotInheritGesture() {
        val f = Fixture()
        f.arm()
        assertNull(f.observe(f.up, f.eligible.copy(modeIdentity = Any())))
    }

    @Test fun onlyTheTerminalEventYieldsOneCandidate() {
        for (rtl in listOf(false, true)) {
            val f = Fixture(rtl)
            f.arm()
            val terminal = f.eligible.copy()
            val result = f.observe(f.up, terminal)
            assertNotNull(result)
            assertSame(terminal, result!!.eligibility)
            assertEquals(f.down.downTime, result.downTime)
            assertNull(f.observe(f.up, terminal))
            f.arm() // Replay of the same DOWN cannot rearm the sequence.
            assertNull(f.observe(f.up, terminal))
        }
    }

    @Test fun laterStreamMayQualifyAfterCancellation() {
        val f = Fixture()
        f.arm()
        assertNull(f.observe(f.move.copy(action = Action.Cancel)))
        val downTime = 200L
        assertNull(f.observe(f.down.copy(downTime = downTime, eventTime = downTime), f.eligible))
        assertNull(f.observe(f.move.copy(downTime = downTime, eventTime = 210L)))
        assertNotNull(f.observe(f.up.copy(downTime = downTime, eventTime = 220L), f.eligible))
    }

    @Test fun velocityCannotTurnAJitterOrMissingMoveIntoAnEntry() {
        val f = Fixture()
        f.observe(f.down, f.eligible)
        f.observe(f.move.copy(x = 497f))
        assertNull(f.observe(f.up.copy(x = 493f, velocityX = -8000f), f.eligible))

        val other = Fixture()
        other.observe(other.down, other.eligible)
        assertNull(other.observe(other.up.copy(velocityX = -8000f), other.eligible))
    }

    @Test fun actualHorizontalMovementCanMeetTheExistingFlingThreshold() {
        for (velocity in listOf(-800f, 0f, 800f, Float.NaN)) {
            val f = Fixture()
            f.observe(f.down, f.eligible)
            f.observe(f.move.copy(x = 475f))
            val observed = f.observe(f.up.copy(x = 470f, velocityX = velocity), f.eligible)
            if (velocity == -800f) assertNotNull(observed) else assertNull(observed)
        }
    }

    @Test fun missingEligibilityAtEitherBoundaryRefusesEntry() {
        val f = Fixture()
        f.observe(f.down)
        f.observe(f.move)
        assertNull(f.observe(f.up, f.eligible))

        val other = Fixture()
        other.arm()
        assertNull(other.observe(other.up))
        assertNull(other.observe(other.up, other.eligible))
    }

    @Test fun formerlyEqualHostWindowOrEdgeIsInsufficient() {
        val f = Fixture()
        val stale = listOf(
            f.eligible.copy(window = EqualReference(1)),
            f.eligible.copy(host = EqualReference(2)),
            f.eligible.copy(settledEdgeId = f.eligible.settledEdgeId + 1),
            f.eligible.copy(rtl = true),
            f.eligible.copy(bounds = f.eligible.bounds.copy(right = 1000f)),
        )
        for (shape in stale) {
            val g = Fixture()
            g.observe(g.down, f.eligible)
            g.observe(g.move)
            assertNull(g.observe(g.up, shape))
        }
    }

    @Test fun verticalFirstAndReverseMotionCannotRecoverWithinSameStream() {
        val f = Fixture()
        val rejectedMoves = listOf(f.move.copy(x = 495f, y = 460f), f.move.copy(x = 530f))
        for (badMove in rejectedMoves) {
            val g = Fixture()
            g.observe(g.down, g.eligible)
            g.observe(badMove)
            g.observe(g.move)
            assertNull(g.observe(g.up, g.eligible))
        }
        f.arm()
        // Still past the slow-drag threshold, but farther back than touch slop.
        f.observe(f.move.copy(eventTime = 112L, x = 170f))
        assertNull(f.observe(f.up, f.eligible))
    }

    @Test fun terminalMustRemainPredominantlyHorizontal() {
        val f = Fixture()
        f.arm()
        assertNull(f.observe(f.up.copy(y = 870f), f.eligible))
    }

    @Test fun unrelatedDeviceOrSourceCannotQualifyOrCancelTheTrackedStream() {
        val f = Fixture()
        f.arm()
        assertNull(f.observe(f.up.copy(deviceId = 5), f.eligible))
        assertNull(f.observe(f.up.copy(source = 8194), f.eligible))
        assertNotNull(f.observe(f.up, f.eligible))
    }

    @Test fun wrongPointerAndMultiplePointersInvalidateTheStream() {
        val f = Fixture()
        val rejectedMoves = listOf(
            f.move.copy(pointerId = 8),
            f.move.copy(pointerCount = 2),
            f.move.copy(action = Action.PointerChange, pointerCount = 2),
        )
        for (sample in rejectedMoves) {
            val g = Fixture()
            g.observe(g.down, g.eligible)
            g.observe(sample)
            g.observe(g.move)
            assertNull(g.observe(g.up, g.eligible))
        }
    }

    @Test fun reservedOutOfBoundsZeroAndNonFiniteCoordinatesAreRejected() {
        val f = Fixture()
        for ((x, y) in listOf(0f to 500f, 500f to 0f, Float.NaN to 500f,
            500f to Float.POSITIVE_INFINITY, 500f to 1000f, 5f to 500f)) {
            val down = Fixture()
            down.observe(down.down.copy(x = x, y = y), down.eligible)
            down.observe(down.move)
            assertNull(down.observe(down.up, down.eligible))

            val terminal = Fixture()
            terminal.arm()
            assertNull(terminal.observe(terminal.up.copy(x = x, y = y), terminal.eligible))
        }
        f.observe(f.down, f.eligible)
        f.observe(f.move.copy(y = 5f))
        f.observe(f.move)
        assertNull(f.observe(f.up, f.eligible))
    }

    @Test fun duplicateDownAndOutOfOrderSamplesDoNotRestartRecognition() {
        val f = Fixture()
        f.observe(f.down, f.eligible)
        f.observe(f.down, f.eligible)
        f.observe(f.move)
        assertNull(f.observe(f.up, f.eligible))

        val older = Fixture()
        older.arm()
        older.observe(older.move.copy(eventTime = 109L))
        assertNull(older.observe(older.up, older.eligible))
    }

    @Test fun dispatchFailureResetAndMismatchedDownTimeDiscardPendingGesture() {
        val reset = Fixture()
        reset.arm()
        reset.gesture.reset()
        assertNull(reset.observe(reset.up, reset.eligible))

        val mismatch = Fixture()
        mismatch.arm()
        assertNull(mismatch.observe(mismatch.up.copy(downTime = 101L), mismatch.eligible))
        assertNull(mismatch.observe(mismatch.up, mismatch.eligible))
    }
}
