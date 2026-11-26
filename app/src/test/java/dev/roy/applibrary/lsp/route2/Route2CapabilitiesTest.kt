package dev.roy.applibrary.lsp.route2

import org.junit.Assert.*
import org.junit.Test

class Route2CapabilitiesTest {
    private val category = NativeContentSlot(
        workTabs = false, categoryMode = true, pagerPages = 2,
        categoryRecyclerBound = true, searchRecyclerBound = true,
    )

    private fun supported() = Route2Capabilities(
        singleNativeSurface = true, content = category,
        allAppsLifecycleSupported = true, controlledTransitionSupported = true,
        horizontalChannelsVerified = true,
    )

    @Test fun categoryUsesPageOneWhileItsNativeHolderIsSeparate() {
        assertEquals(1, category.libraryPage)
        assertTrue(supported().missingForLibrary().isEmpty())
    }

    @Test fun workTabIsNeverReinterpretedAsTheCategoryPage() {
        val work = category.copy(workTabs = true)
        assertNull(work.libraryPage)
        assertTrue(supported().copy(content = work).missingForLibrary().contains(Route2Capabilities.Missing.CategoryContent))
    }

    @Test fun visibilityOrFeatureFlagsAloneDoNotProveContentBinding() {
        assertNull(category.copy(categoryMode = false).libraryPage)
        assertNull(category.copy(pagerPages = 1).libraryPage)
        assertNull(category.copy(categoryRecyclerBound = false).libraryPage)
    }

    @Test fun searchAndHostModeRequireTheirOwnEvidence() {
        val missing = supported().copy(
            content = category.copy(searchRecyclerBound = false),
            allAppsLifecycleSupported = false,
        ).missingForLibrary()
        assertEquals(setOf(Route2Capabilities.Missing.SearchContent, Route2Capabilities.Missing.AllAppsLifecycle), missing)
    }

    @Test fun playbackMethodExistenceDoesNotProveHorizontalOwnership() {
        val missing = supported().copy(horizontalChannelsVerified = false).missingForLibrary()
        assertEquals(setOf(Route2Capabilities.Missing.HorizontalChannels), missing)
    }

    @Test fun distinctControllerAndStoreCannotPassTheSingleInstanceGate() {
        val missing = supported().copy(singleNativeSurface = false).missingForLibrary()
        assertEquals(setOf(Route2Capabilities.Missing.NativeSurface), missing)
    }
}
