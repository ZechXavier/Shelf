package dev.roy.applibrary.lsp

import org.junit.Assert.assertEquals
import org.junit.Test

class FeatureConfigTest {
    @Test
    fun pushEntriesIncludesSwitchRevisionAndThreshold() {
        val entries = FeatureConfig.pushEntries(checked = true, revision = 7L, thresholdMs = 4000L)
        assertEquals(true, entries[FeatureConfig.KEY])
        assertEquals(true, entries[FeatureConfig.READY_KEY])
        assertEquals(7L, entries[FeatureConfig.REVISION_KEY])
        assertEquals(4000L, entries[FeatureConfig.KEY_FOLDER_THRESHOLD_MS])
    }
}
