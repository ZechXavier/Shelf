package dev.roy.applibrary.lsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FeatureConfigTest {
    @Test fun `push entries carry switch, ready and revision for the daemon`() {
        val entries = FeatureConfig.pushEntries(true, 7L)
        assertEquals(3, entries.size)
        assertEquals(true, entries[FeatureConfig.KEY])
        assertEquals(true, entries[FeatureConfig.READY_KEY])
        assertEquals(7L, entries[FeatureConfig.REVISION_KEY])
    }

    @Test fun `push entries for switch off still carry ready and revision`() {
        val entries = FeatureConfig.pushEntries(false, 8L)
        assertEquals(false, entries[FeatureConfig.KEY])
        assertEquals(true, entries[FeatureConfig.READY_KEY])
        assertEquals(8L, entries[FeatureConfig.REVISION_KEY])
    }

    @Test fun `push entries use the same group and key the hook side reads`() {
        assertEquals("lsp_features", FeatureConfig.GROUP)
        assertEquals("launcher_rightmost_categories", FeatureConfig.KEY)
    }

    @Test fun `status constants match the values the hook side reports`() {
        assertEquals("installed", FeatureConfig.STATUS_INSTALLED)
        assertEquals("disabled_switch", FeatureConfig.STATUS_DISABLED)
        assertEquals("unavailable", FeatureConfig.STATUS_UNAVAILABLE)
        assertEquals("prefs_unavailable", FeatureConfig.STATUS_PREFS_UNAVAILABLE)
    }
}
