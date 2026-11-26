package dev.roy.applibrary.lsp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherCategoryPageRulesTest {
    @Test
    fun folderReturnWindowRespectsCustomThreshold() {
        assertTrue(LauncherCategoryPageRules.shouldReturnToFolder(elapsedMs = 3_000L, thresholdMs = 5_000L))
        assertFalse(LauncherCategoryPageRules.shouldReturnToFolder(elapsedMs = 6_000L, thresholdMs = 5_000L))
        assertTrue(
            LauncherCategoryPageRules.retainFolderForReturn(
                panelActive = true,
                enteredFromEdge = true,
                launchedFromPanel = true,
                sameFolder = true,
                elapsedMs = 4_500L,
                thresholdMs = 5_000L,
            ),
        )
        assertFalse(
            LauncherCategoryPageRules.retainFolderForReturn(
                panelActive = true,
                enteredFromEdge = true,
                launchedFromPanel = true,
                sameFolder = true,
                elapsedMs = 5_500L,
                thresholdMs = 5_000L,
            ),
        )
    }
}
