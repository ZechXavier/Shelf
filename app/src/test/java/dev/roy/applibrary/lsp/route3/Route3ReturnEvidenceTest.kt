package dev.roy.applibrary.lsp.route3

import dev.roy.applibrary.lsp.route3.Route3ReturnEvidence.Phase
import dev.roy.applibrary.lsp.route3.Route3ReturnEvidence.Target
import dev.roy.applibrary.lsp.route3.Route3ReturnEvidence.Verdict
import org.junit.Assert.*
import org.junit.Test

class Route3ReturnEvidenceTest {
    private class Fixture {
        var clock = 19L
        val evidence = Route3ReturnEvidence({ clock }, maxAgeMs = 200)
        val app = Route3ReturnEvidence.App("notes", "notes.Main", 10)
        val source = Route3ReturnEvidence.Window(8, 12, 0)
        val destination = source.copy(windowGeneration = 15)
        val request = 29L
        val task = 67L
        val animation = 81L
        val launch = requireNotNull(evidence.launchObserved(app, source, request))

        fun start(target: Route3ReturnEvidence.Window = destination): Route3ReturnEvidence.Return {
            assertTrue(evidence.foreground(launch, request, app, task))
            assertTrue(evidence.originReleased(launch, source))
            return requireNotNull(evidence.returnStarted(launch, task, target, animation))
        }
        fun end(token: Route3ReturnEvidence.Return, target: Target = Target.Icon(app)) =
            evidence.animationEnded(token, destination, animation, false, 100L, target)
        fun present(token: Route3ReturnEvidence.Return, frame: Long = 101L) = evidence.presented(token, destination, destination, destination, frame)
    }

    @Test fun returnMayReachARecreatedHomeWindowWithoutRevivingTheOldSession() {
        val f = Fixture()
        val r = f.start()
        assertNull(f.present(r))
        assertTrue(f.end(r))
        assertEquals(Phase.AwaitingPresentation, f.evidence.phase)
        assertNull(f.present(r, frame = 100L))
        assertEquals(Verdict.NativeIcon, f.present(r))
        assertEquals(Phase.Idle, f.evidence.phase)
        assertNull(f.present(r))
    }

    @Test fun originReleaseMayPrecedeForegroundButCannotSubstituteForIt() {
        val f = Fixture()
        assertTrue(f.evidence.originReleased(f.launch, f.source))
        assertNull(f.evidence.returnStarted(f.launch, f.task, f.destination, f.animation))
        assertFalse(f.evidence.foreground(f.launch, f.request + 1, f.app, f.task))
        assertFalse(f.evidence.foreground(f.launch, f.request, f.app.copy(user = 0), f.task))
        assertTrue(f.evidence.foreground(f.launch, f.request, f.app, f.task))
        assertNull(f.evidence.returnStarted(f.launch, f.task + 1, f.destination, f.animation))
        assertNotNull(f.evidence.returnStarted(f.launch, f.task, f.destination, f.animation))
    }

    @Test fun taskForegroundDoesNotGrantContinuationAfterProcessOrDisplayReplacement() {
        val f = Fixture()
        assertTrue(f.evidence.foreground(f.launch, f.request, f.app, f.task))
        assertNull(f.evidence.returnStarted(f.launch, f.task, f.destination, f.animation))
        assertFalse(f.evidence.originReleased(f.launch, f.destination))
        assertTrue(f.evidence.originReleased(f.launch, f.source))
        for (dest in listOf(f.destination.copy(processGeneration = 9), f.destination.copy(display = 2))) {
            assertNull(f.evidence.returnStarted(f.launch, f.task, dest, f.animation))
        }
    }

    @Test fun wrongAnimationWindowOrPresentationBufferCannotCertifyReturn() {
        val f = Fixture(); val r = f.start()
        assertFalse(f.evidence.animationEnded(r, f.destination, 82, false, 100, Target.Fallback))
        assertFalse(f.evidence.animationEnded(r, f.source, 81, false, 100, Target.Fallback))
        assertTrue(f.end(r, Target.Fallback))
        assertNull(f.evidence.presented(r, f.destination, f.source, f.destination, 101))
        assertNull(f.evidence.presented(r, f.destination, f.destination, f.source, 101))
        assertEquals(Verdict.ExplicitNativeFallback, f.present(r))
    }

    @Test fun cancelledUnknownOrProfileMismatchCannotBeReportedAsNativeFallback() {
        for (index in 0..2) {
            val f = Fixture(); val r = f.start()
            val ok = when (index) {
                0 -> f.evidence.animationEnded(r, f.destination, f.animation, true, 100, Target.Fallback)
                1 -> f.end(r, Target.Unknown)
                else -> f.end(r, Target.Icon(f.app.copy(user = 0)))
            }
            assertFalse(ok)
            assertNull(f.present(r))
            assertEquals(Phase.Idle, f.evidence.phase)
        }
    }

    @Test fun replacementLaunchOrExplicitInvalidationDropsPendingPresentation() {
        val f = Fixture(); val old = f.start(); assertTrue(f.end(old))
        val replacement = requireNotNull(f.evidence.launchObserved(f.app, f.source, f.request + 2))
        assertNotSame(f.launch, replacement)
        assertNull(f.present(old))
        assertFalse(f.evidence.foreground(f.launch, f.request, f.app, f.task))
        f.evidence.invalidate()
        assertFalse(f.evidence.foreground(replacement, f.request + 2, f.app, f.task))
    }

    @Test fun expiryOrClockRollbackFailsClosed() {
        for (at in listOf(18L, 219L)) {
            val f = Fixture(); val r = f.start(); assertTrue(f.end(r))
            f.clock = at
            assertNull(f.present(r))
            assertEquals(Phase.Idle, f.evidence.phase)
        }
    }
}
