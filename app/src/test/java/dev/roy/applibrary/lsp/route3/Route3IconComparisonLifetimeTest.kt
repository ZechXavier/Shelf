package dev.roy.applibrary.lsp.route3

import org.junit.Assert.*
import org.junit.Test

class Route3IconComparisonLifetimeTest {
    private class Fixture {
        var time = 100L
        var valid = true
        var post: (Long, () -> Unit) -> (() -> Unit)? = { at, task ->
            expires = at; alarm = task; { cancelled++ }
        }
        var alarm: (() -> Unit)? = null
        var expires = 0L
        var released = 0
        var cancelled = 0
        val run = Route3IconComparisonLifetime({ time }, { valid }, { at, task -> post(at, task) }, { released++ })
    }

    @Test fun mountIsNeverPermissionToDrawUntilVerifiedAndDeadlineDoesNotWaitForHandler() {
        val f = Fixture()
        assertFalse(f.run.canDraw())
        assertTrue(f.run.start { assertTrue(f.run.canUse()); assertFalse(f.run.canDraw()); true })
        assertTrue(f.run.canDraw())
        assertEquals(3100L, f.expires)
        f.time = 3100L
        assertFalse(f.run.canDraw())
        f.alarm?.invoke(); f.alarm?.invoke(); f.run.close()
        assertEquals(1, f.released)
        assertEquals(1, f.cancelled)
        assertFalse(f.run.start { error("one use") })
    }

    @Test fun failedSchedulingOrClockNeverMountsAndReleases() {
        val refused = Fixture(); refused.post = { _, _ -> null }
        val overflow = Fixture(); overflow.time = Long.MAX_VALUE
        val invalid = Fixture(); invalid.valid = false
        for (fixture in listOf(refused, overflow, invalid)) {
            assertFalse(fixture.run.start { error("no mounting on invalid lifetime") })
            assertEquals(1, fixture.released)
        }
    }

    @Test fun synchronousDeadlineBeforeHandleReturnCannotMount() {
        val f = Fixture()
        f.post = { _, task -> task(); { f.cancelled++ } }
        assertFalse(f.run.start { error("late mount") })
        assertEquals(1, f.cancelled)
        assertEquals(1, f.released)
    }

    @Test fun windowRevokingDuringMountNeverPublishesAndCancelsQueuedWork() {
        val f = Fixture()
        assertFalse(f.run.start { f.valid = false; true })
        assertFalse(f.run.canDraw())
        f.alarm?.invoke()
        assertEquals(1, f.released)
        assertEquals(1, f.cancelled)
    }

    @Test fun validityReadThatCrossesDeadlineCannotReturnTrue() {
        var now = 12L
        val run = Route3IconComparisonLifetime({ now }, { now += 3_001L; true }, { _, _ -> error("not valid") }, {})
        assertFalse(run.start { error("cannot mount expired preview") })
    }
}
