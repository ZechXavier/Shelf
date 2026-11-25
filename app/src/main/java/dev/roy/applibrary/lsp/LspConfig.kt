package dev.roy.applibrary.lsp

/** Slimmed-down LspConfig: only the RightmostCategories switch (shim). */
internal object LspConfig {
    enum class LauncherFeature(val key: String) {
        RightmostCategories("launcher_rightmost_categories"),
    }

    fun isLauncherFeatureEnabledXposed(feature: LauncherFeature): Boolean =
        if (feature == LauncherFeature.RightmostCategories) FeatureConfig.enabled else false
}
