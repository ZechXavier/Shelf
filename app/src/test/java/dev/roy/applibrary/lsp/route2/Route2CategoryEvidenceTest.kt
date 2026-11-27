package dev.roy.applibrary.lsp.route2

import dev.roy.applibrary.lsp.route2.Route2CategoryEvidence.Binding
import dev.roy.applibrary.lsp.route2.Route2CategoryEvidence.Data
import dev.roy.applibrary.lsp.route2.Route2CategoryEvidence.Page
import org.junit.Assert.assertEquals
import org.junit.Test

class Route2CategoryEvidenceTest {
    private val good = Route2CategoryEvidence.Input(true, false, true, true, true, true, true, true, Data.Candidate)
    private fun explain(input: Route2CategoryEvidence.Input?) = Route2CategoryEvidence.summarize(input)

    @Test fun bindingWithoutTrustedDrawerDoesNotInspectDataOrProveSelection() {
        val evidence = explain(good.copy(laidOut = false, stableExpandedDrawer = false))
        assertEquals(Binding.Bound, evidence.binding)
        assertEquals(Data.NotInspected, evidence.data)
        assertEquals(Page.NotConfirmed, evidence.page)
    }

    @Test fun workTabCannotBecomeCategoryJustBecauseItSharesPageIndex() {
        val evidence = explain(good.copy(workTabs = true))
        assertEquals(Binding.WorkTabs, evidence.binding)
        assertEquals(Data.NotInspected, evidence.data)
        assertEquals(Page.NotConfirmed, evidence.page)
    }

    @Test fun missingBaselineAndReplacementDoNotProveOldView() {
        assertEquals(Binding.Unavailable, explain(null).binding)
        val evidence = explain(good.copy(sameOwner = false))
        assertEquals(Binding.OwnerChanged, evidence.binding)
        assertEquals(Data.NotInspected, evidence.data)
        assertEquals(Page.NotConfirmed, evidence.page)
    }

    @Test fun datasetCandidateDoesNotProveAnyVisibleCategory() {
        val evidence = explain(good.copy(selectedCategory = false))
        assertEquals(Binding.LaidOut, evidence.binding)
        assertEquals(Data.Candidate, evidence.data)
        assertEquals(Page.NotConfirmed, evidence.page)
    }

    @Test fun selectionWithoutLayoutAndGeometryRemainsSeparate() {
        for (input in listOf(good.copy(laidOut = false), good.copy(categoryHasVisibleGeometry = false))) {
            assertEquals(Page.SelectedButNotVisible, explain(input).page)
        }
    }

    @Test fun categorySelectionRequiresSettledPagerAndActiveCategoryRecycler() {
        val s = Route2CategoryEvidence::settledPage
        assertEquals(true, s(1, 1, false, 100, 100, true))
        assertEquals(false, s(1, 0, false, 100, 100, true))
        assertEquals(false, s(1, 1, true, 100, 100, true))
        assertEquals(false, s(1, 1, false, 99, 100, true))
        assertEquals(false, s(1, 1, false, 100, 100, false))
    }

    @Test fun geometryCanExistWithOnlyDecorationOrUnknownDataset() {
        for (state in listOf(Data.NoRealItems, Data.Unknown, Data.StaleOrRestricted)) {
            val evidence = explain(good.copy(candidate = state))
            assertEquals(Page.VisibleGeometry, evidence.page)
            assertEquals(state, evidence.data)
        }
    }
}
