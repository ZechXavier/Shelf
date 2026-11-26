package dev.roy.applibrary.lsp.route2

import dev.roy.applibrary.lsp.LauncherCategoryPageRules.Direction
import org.junit.Assert.*
import org.junit.Test

class Route2EdgeInputTest {
    private val enter = Route2EdgeInput.Candidate(Direction.Enter, false, 1000f, 10f, 600f)
    private val exit = enter.copy(direction = Direction.Exit)
    private class Fixture {
        val calls = mutableListOf<String>()
        val fractions = mutableListOf<Float>()
        var completion: Pair<Boolean, Float>? = null
        var allow = true
        var onBegin = {}
        var onPreview: () -> Boolean = { true }
        var onNativeCancel = {}
        val gesture = object : Route2EdgeInput.Gesture {
            override fun preview(progress: Float): Boolean {
                calls += "preview"
                fractions += progress
                return onPreview()
            }
            override fun finish(complete: Boolean, logicalVelocityXPxPerSecond: Float) {
                calls += "finish"
                completion = complete to logicalVelocityXPxPerSecond
            }
            override fun abort() { calls += "abort" }
        }
        val input = Route2EdgeInput {
            calls += "begin"
            onBegin()
            if (allow) gesture else null
        }
        fun down(candidate: Route2EdgeInput.Candidate?, system: Boolean = false) =
            input.onDown(7, 500f, 300f, candidate, system)
        fun move(x: Float, y: Float = 300f, pointer: Int = 7): Boolean = input.onMove(pointer, x, y) {
            calls += "cancelNative"
            onNativeCancel()
        }
        fun up(x: Float, vx: Float = 0f, pointer: Int = 7) = input.onUp(pointer, x, 300f, vx)
    }

    @Test fun edgeOfferRequiresSettledEligiblePageInTheActualLayoutDirection() {
        assertTrue(Route2EdgeInput.isSettledEntryPage(3, 3, 4, 1, false))
        assertTrue(Route2EdgeInput.isSettledEntryPage(2, -1, 4, 2, false))
        assertTrue(Route2EdgeInput.isSettledEntryPage(0, 0, 4, 1, true))
        assertFalse(Route2EdgeInput.isSettledEntryPage(3, 3, 4, 1, true))
        assertFalse(Route2EdgeInput.isSettledEntryPage(2, 3, 4, 1, false))
        assertFalse(Route2EdgeInput.isSettledEntryPage(3, 2, 4, 1, false))
        assertFalse(Route2EdgeInput.isSettledEntryPage(-1, -1, 4, 1, false))
        assertFalse(Route2EdgeInput.isSettledEntryPage(0, 0, 0, 1, true))
    }

    @Test fun nativeGetsDownAndSmallMovesUntilPreflightHasPassed() {
        val f = Fixture()
        assertFalse(f.down(enter))
        assertFalse(f.move(492f))
        assertTrue(f.calls.isEmpty())
        assertTrue(f.move(480f))
        assertTrue(f.move(470f))
        assertTrue(f.up(270f))
        assertEquals(listOf("begin", "cancelNative", "preview", "preview", "preview", "finish"), f.calls)
        assertEquals(listOf(.02f, .03f, .23f), f.fractions)
        assertEquals(true to 0f, f.completion)
        assertFalse(f.input.consuming)
    }

    @Test fun tapOrLargeUpWithoutMoveNeverClaimsAStream() {
        val f = Fixture()
        f.down(enter)
        assertFalse(f.up(0f, -2000f))
        assertTrue(f.calls.isEmpty())
    }

    @Test fun reverseAndVerticalIntentsStayNativeEvenIfTheyLaterTurn() {
        for ((x,y) in listOf(550f to 301f, 496f to 345f)) {
            val f = Fixture()
            f.down(enter)
            assertFalse(f.move(x,y))
            assertFalse(f.move(100f))
            assertFalse(f.up(100f))
            assertTrue(f.calls.isEmpty())
        }
    }

    @Test fun nativeOnlyContextsAndSystemNavigationStripsNeverPreflight() {
        for ((candidate, system) in listOf(null to false, enter to true, exit to true)) {
            val f = Fixture()
            f.down(candidate, system)
            assertFalse(f.move(if (candidate == exit) 900f else 100f))
            assertFalse(f.input.onCancel())
            assertTrue(f.calls.isEmpty())
        }
    }

    @Test fun invalidViewportCoordinatesOrThresholdDoNotStart() {
        for (c in listOf(enter.copy(widthPx = Float.NaN), enter.copy(widthPx = 0f),
            enter.copy(flingThresholdPxPerSecond = Float.POSITIVE_INFINITY), enter.copy(slopPx = -1f))) {
            val f = Fixture()
            f.down(c)
            assertFalse(f.move(100f))
            assertTrue(f.calls.isEmpty())
        }
        val f = Fixture()
        f.down(enter)
        assertFalse(f.move(Float.NaN))
        assertFalse(f.move(0f))
    }

    @Test fun rejectedPreflightLeavesMoveUpWithNativeAndIsNotRetried() {
        val f = Fixture()
        f.allow = false
        f.down(enter)
        assertFalse(f.move(450f))
        f.allow = true
        assertFalse(f.move(430f))
        assertFalse(f.up(405f))
        assertEquals(listOf("begin"), f.calls)
    }

    @Test fun failedPreflightDoesNotDispatchCancel() {
        val f = Fixture()
        f.onBegin = { throw NoSuchMethodError("OEM mismatch") }
        f.down(enter)
        assertFalse(f.move(420f))
        assertFalse(f.input.onCancel())
        assertTrue(f.input.lastFailure is NoSuchMethodError)
        assertEquals(listOf("begin"), f.calls)
    }

    @Test fun synchronouslyInvalidatedPreflightAbortsItsTokenWithoutCancellingNative() {
        val f = Fixture()
        f.onBegin = { f.input.invalidate() }
        f.down(enter)
        assertFalse(f.move(430f))
        assertFalse(f.up(405f))
        assertEquals(listOf("begin", "abort"), f.calls)
    }

    @Test fun rtlMirrorsDirectionAndPhysicalFlingButNotProgress() {
        for ((c,dx,vx) in listOf(Triple(enter, -30f, -700f), Triple(enter.copy(rtl=true), 30f, 700f),
            Triple(exit, 30f, 700f), Triple(exit.copy(rtl=true), -30f, -700f))) {
            val f = Fixture()
            f.down(c)
            assertTrue(f.move(500f+dx))
            assertTrue(f.up(500f+dx,vx))
            assertEquals(listOf(.03f), f.fractions)
            assertEquals(true to (if (c.rtl) -vx else vx), f.completion)
        }
    }

    @Test fun shortDragOrHardReversalSettlesBackWithoutNativeHandoff() {
        for ((end,vx) in listOf(420f to -90f, 200f to 610f)) {
            val f = Fixture()
            f.down(enter)
            f.move(end)
            assertTrue(f.up(end,vx))
            assertEquals(false to vx, f.completion)
            assertEquals(1, f.calls.count { it == "cancelNative" })
            assertFalse(f.calls.contains("abort"))
        }
    }

    @Test fun progressIsClampedAndNotDuplicatedAtStationaryUp() {
        val f = Fixture()
        f.down(exit)
        f.move(520f)
        f.move(1600f)
        f.move(400f)
        f.up(400f)
        assertEquals(listOf(.02f, 1f, 0f), f.fractions)
    }

    @Test fun pointerChangeBeforeClaimOrWrongPointerNeverCancelsNative() {
        for (change in listOf<(Fixture) -> Boolean>({ it.input.onPointerChange() },{ it.move(425f, pointer=9) })) {
            val f = Fixture()
            f.down(enter)
            assertFalse(change(f))
            assertFalse(f.move(425f))
            assertFalse(f.up(400f))
            assertTrue(f.calls.isEmpty())
        }
    }

    @Test fun pointerChangeAfterClaimAbortsOnceAndDrainsEveryEventUntilTerminal() {
        val f = Fixture()
        f.down(enter)
        f.move(420f)
        assertTrue(f.input.onPointerChange())
        assertTrue(f.input.onPointerChange())
        assertTrue(f.input.consuming)
        assertTrue(f.move(380f, pointer=9))
        assertTrue(f.up(340f, pointer=9))
        assertFalse(f.input.consuming)
        assertEquals(listOf("begin", "cancelNative", "preview", "abort"), f.calls)
    }

    @Test fun invalidationBeforeAndAfterClaimHaveDifferentInputOwnership() {
        val f = Fixture()
        f.down(enter)
        f.input.invalidate()
        assertFalse(f.move(300f))
        assertFalse(f.up(250f))
        f.down(enter)
        f.move(430f)
        f.input.invalidate()
        f.input.invalidate()
        assertTrue(f.input.consuming)
        assertTrue(f.input.onCancel())
        assertFalse(f.input.onCancel())
        assertEquals(1, f.calls.count { it == "abort" })
    }

    @Test fun synchronousTeardownFromSyntheticCancelSkipsPreviewAndDrains() {
        val f = Fixture()
        f.onNativeCancel = {
            assertTrue(f.input.consuming)
            f.input.invalidate()
            f.calls += "cancelReturned"
        }
        f.down(enter)
        assertTrue(f.move(400f))
        assertEquals(listOf("begin", "cancelNative", "cancelReturned", "abort"), f.calls)
        assertTrue(f.move(350f))
        assertTrue(f.input.onCancel())
    }

    @Test fun nativeCancelFailureDrainsBecauseItsEffectsAreUnknown() {
        val f = Fixture()
        f.onNativeCancel = { error("unknown cancel delivery") }
        f.down(exit)
        assertTrue(f.move(550f))
        assertTrue(f.up(600f))
        assertEquals(listOf("begin", "cancelNative", "abort"), f.calls)
        assertNotNull(f.input.lastFailure)
    }

    @Test fun previewReentrancyDefersTokenAbortUntilLastHostWriteReturns() {
        val f = Fixture()
        f.onPreview = { f.input.invalidate(); f.calls += "previewReturned"; true }
        f.down(exit)
        assertTrue(f.move(550f))
        assertTrue(f.up(600f))
        assertEquals(listOf("begin", "cancelNative", "preview", "previewReturned", "abort"), f.calls)
    }

    @Test fun stalePreviewLostPointerOrInvalidVelocityDoesNotComplete() {
        for (kind in 0..2) {
            val f = Fixture()
            f.down(enter)
            f.move(400f)
            if (kind == 0) f.onPreview = { false }
            assertTrue(f.up(200f, if (kind == 2) Float.NaN else -900f, if (kind == 1) 9 else 7))
            assertNull(f.completion)
            assertEquals("abort", f.calls.last())
            assertFalse(f.input.consuming)
        }
    }

    @Test fun nextDownCutsOffOrphanedStreamAndGoesToNative() {
        val f = Fixture()
        f.down(enter)
        f.move(430f)
        assertFalse(f.down(null))
        assertFalse(f.input.consuming)
        assertFalse(f.up(200f))
        assertEquals(listOf("begin", "cancelNative", "preview", "abort"), f.calls)
    }
}
