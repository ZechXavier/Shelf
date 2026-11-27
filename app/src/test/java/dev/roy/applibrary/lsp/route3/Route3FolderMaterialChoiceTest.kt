package dev.roy.applibrary.lsp.route3

import dev.roy.applibrary.lsp.route3.Route3FolderMaterialChoice.Appearance
import dev.roy.applibrary.lsp.route3.Route3FolderMaterialChoice.Asset
import dev.roy.applibrary.lsp.route3.Route3FolderMaterialChoice.Branch
import dev.roy.applibrary.lsp.route3.Route3FolderMaterialChoice.Observation
import org.junit.Assert.*
import org.junit.Test

class Route3FolderMaterialChoiceTest {
    private val window = Any()
    private val original = Appearance(window, 7L, 440)
    private fun observed(asset: Asset) = Observation(original, Branch.NativeStaticWithoutSmooth, asset.drawableName, 2, 2)

    @Test fun returnsOnlyExplicitlyObservedBranchNotAGuessedLightDarkMatch() {
        for (asset in Asset.entries) {
            assertSame(asset, Route3FolderMaterialChoice.choose(observed(asset), Appearance(window, 7L, 440)))
        }
        val unrelated = observed(Asset.Dark).copy(resourceName = "big_folder_bg_dark")
        assertNull(Route3FolderMaterialChoice.choose(unrelated, original))
    }

    @Test fun liveBlurSmoothAndCustomThemeNeverFallbackToPlainAsset() {
        for (branch in Branch.entries - Branch.NativeStaticWithoutSmooth) {
            assertNull(Route3FolderMaterialChoice.choose(observed(Asset.Dark).copy(branch = branch), original))
        }
    }

    @Test fun differentWindowThemeDensityAndSpanDoNotReuseAnObservation() {
        val observation = observed(Asset.WallpaperDark)
        assertNull(Route3FolderMaterialChoice.choose(observation, Appearance(Any(), 7L, 440)))
        assertNull(Route3FolderMaterialChoice.choose(observation, Appearance(window, 8L, 440)))
        assertNull(Route3FolderMaterialChoice.choose(observation, Appearance(window, 7L, 320)))
        assertNull(Route3FolderMaterialChoice.choose(observation.copy(spanX = 1), original))
        assertNull(Route3FolderMaterialChoice.choose(observation.copy(spanY = 1), original))
    }
}
