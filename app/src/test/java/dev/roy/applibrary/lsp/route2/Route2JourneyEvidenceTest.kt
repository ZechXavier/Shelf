package dev.roy.applibrary.lsp.route2

import org.junit.Assert.*
import org.junit.Test
import dev.roy.applibrary.lsp.route2.Route2JourneyEvidence.Phase
import dev.roy.applibrary.lsp.route2.Route2JourneyEvidence.Target
import dev.roy.applibrary.lsp.route2.Route2JourneyEvidence.Verdict

class Route2JourneyEvidenceTest {
    private val journey = Route2JourneyEvidence()
    private val app = Route2JourneyEvidence.App("example", "example.Launcher", 0)
    private val window = Any()
    private val episode = Any()
    private val surface = NativeSurface(Any(), Any(), Any())
    private val owner = Route2JourneyEvidence.Owner(window, episode, surface)
    private val cookie = Any()
    private val task = Any()
    private val animation = Any()

    private fun launch() = requireNotNull(journey.launchAccepted(owner, app, cookie))
    private fun returning(): Route2JourneyEvidence.Return {
        val accepted = launch()
        assertTrue(journey.foreground(accepted, app, cookie, task))
        return requireNotNull(journey.returnStarted(accepted, task, owner, animation))
    }

    @Test fun requestAcceptedDoesNotProveForegroundOrReturn() {
        val accepted = launch()
        assertEquals(Phase.AwaitingForeground, journey.phase)
        assertNull(journey.returnStarted(accepted, task, owner, animation))
        assertNull(journey.launchAccepted(owner, app, nativeCookie = null))
        assertEquals(Phase.Idle, journey.phase)
    }

    @Test fun exactComponentUserAndObservedCookieAreAllRequired() {
        val accepted = launch()
        assertFalse(journey.foreground(accepted, app.copy(user = 10), cookie, task))
        assertFalse(journey.foreground(accepted, app.copy(className = "example.Other"), cookie, task))
        assertFalse(journey.foreground(accepted, app, Any(), task))
        assertTrue(journey.foreground(accepted, app.copy(), cookie, task))
        assertEquals(Phase.ForegroundObserved, journey.phase)
    }

    @Test fun normalizedComponentAndTaskGenerationCannotBeSubstituted() {
        val accepted = launch()
        assertTrue(journey.foreground(accepted, app, cookie, task))
        assertNull(journey.returnStarted(accepted, Any(), owner, animation))
        val rebinding = Route2JourneyEvidence.Owner(window, episode, NativeSurface(surface.container, surface.controller, Any()))
        assertNull(journey.returnStarted(accepted, task, rebinding, animation))
        assertNotNull(journey.returnStarted(accepted, task, owner, animation))
    }

    @Test fun onlyIdenticalAnimationEndAndFreshPresentationCanProveNativeIcon() {
        val r = returning()
        assertEquals(Verdict.Unproven, journey.presented(r, owner))
        assertFalse(journey.animationEnd(r, owner, Any(), false, Target.nativeIcon(app)))
        assertTrue(journey.animationEnd(r, owner, animation, false, Target.nativeIcon(app)))
        assertEquals(Phase.AwaitingPresentedFrame, journey.phase)
        val wrongEpisode = Route2JourneyEvidence.Owner(window, Any(), surface)
        assertEquals(Verdict.Unproven, journey.presented(r, wrongEpisode))
        assertEquals(Verdict.MatchedNativeIcon, journey.presented(r, owner))
        assertEquals(Phase.Idle, journey.phase)
        assertEquals(Verdict.Unproven, journey.presented(r, owner))
    }

    @Test fun ordinaryNativeFallbackIsNotMisreportedAsWrongIconOrMissingCallback() {
        val r = returning()
        assertTrue(journey.animationEnd(r, owner, animation, false, Target.nativeFallback()))
        assertEquals(Verdict.NativeFallback, journey.presented(r, owner))
        val r2 = returning()
        assertTrue(journey.animationEnd(r2, owner, animation, false, Target.unknown()))
        assertEquals(Verdict.Unproven, journey.presented(r2, owner))
    }

    @Test fun selectedIconOfOtherUserIsNotProvedEvenIfFrameWasPresented() {
        val r = returning()
        assertTrue(journey.animationEnd(r, owner, animation, false, Target.nativeIcon(app.copy(user = 10))))
        assertEquals(Verdict.Unproven, journey.presented(r, owner))
    }

    @Test fun cancelledOemEndAndOldSessionCannotPublishEvidence() {
        val r = returning()
        assertFalse(journey.animationEnd(r, owner, animation, true, Target.nativeIcon(app)))
        assertEquals(Verdict.Unproven, journey.presented(r, owner))
        val next = returning()
        assertFalse(journey.animationEnd(r, owner, animation, false, Target.nativeIcon(app)))
        assertTrue(journey.animationEnd(next, owner, animation, false, Target.nativeIcon(app)))
        journey.invalidate()
        assertEquals(Verdict.Unproven, journey.presented(next, owner))
    }
}
