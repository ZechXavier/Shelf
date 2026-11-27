package dev.roy.applibrary.lsp.route3

/** Only accepts a static shape that the native folder had really selected in this appearance.
 * This seam neither guesses wallpaper tone nor upgrades a stock shape into blur parity. */
internal object Route3FolderMaterialChoice {
    enum class Asset(val drawableName: String, val colorName: String) {
        Bright("big_folder_bg_bright_without_smooth", "oplus_folder_bg_bright"),
        Dark("big_folder_bg_dark_without_smooth", "oplus_folder_bg_dark"),
        WallpaperBright("big_folder_bg_bright_wallpaper_without_smooth", "folder_bg_bright_wallpaper"),
        WallpaperDark("big_folder_bg_dark_wallpaper_without_smooth", "folder_bg_dark_wallpaper");
    }

    enum class Branch { NativeStaticWithoutSmooth, Smooth, LiveBlur, CustomThemeLayer, Unknown }

    class Appearance(val window: Any, val generation: Long, val densityDpi: Int) {
        fun matches(other: Appearance) = window === other.window && generation > 0 &&
            generation == other.generation && densityDpi > 0 && densityDpi == other.densityDpi
    }

    data class Observation(val appearance: Appearance, val branch: Branch, val resourceName: String,
                           val spanX: Int, val spanY: Int)

    fun choose(observed: Observation, current: Appearance): Asset? {
        if (!observed.appearance.matches(current) || observed.spanX != 2 || observed.spanY != 2 ||
            observed.branch != Branch.NativeStaticWithoutSmooth) return null
        return Asset.entries.singleOrNull { it.drawableName == observed.resourceName }
    }
}
