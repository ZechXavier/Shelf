package dev.roy.applibrary.lsp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherCategoryPageRulesTest {
    @Test
    fun leavingEdgeUsesNativePageTransition() {
        assertEquals(-1, LauncherCategoryPageRules.entryPage(2, 1, 3, 1, false))
        assertEquals(-1, LauncherCategoryPageRules.entryPage(0, 1, 3, 1, true))
        assertEquals(2, LauncherCategoryPageRules.entryPage(2, 2, 3, 1, false))
        assertEquals(0, LauncherCategoryPageRules.entryPage(0, 0, 3, 1, true))
        assertEquals(2, LauncherCategoryPageRules.entryPage(2, -1, 3, 1, false))
    }
    @Test
    fun deliberateMediumSwipeCanCommitWithoutFastFling() {
        val enter = LauncherCategoryPageRules.Direction.Enter
        assertTrue(LauncherCategoryPageRules.shouldComplete(-250f, 1000f, 0f, enter, 1500f))
        assertFalse(LauncherCategoryPageRules.shouldComplete(-250f, 1000f, 500f, enter, 1500f))
        assertFalse(LauncherCategoryPageRules.shouldComplete(-100f, 1000f, 0f, enter, 1500f))
    }
}
