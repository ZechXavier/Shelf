package dev.roy.applibrary.lsp.route3.catalog

import android.content.pm.ApplicationInfo

/** Coarse Shelf group from the category Android exposes for an application. This is metadata,
 * not OEM classification, install provenance, ranking, or a user-maintained folder. */
internal enum class CatalogCategory {
    Social, Media, Productivity, Navigation, News, Games, Accessibility, Other, OtherProfiles;

    companion object {
        fun fromPlatform(category: Int): CatalogCategory = when (category) {
            ApplicationInfo.CATEGORY_SOCIAL -> Social
            ApplicationInfo.CATEGORY_AUDIO, ApplicationInfo.CATEGORY_VIDEO, ApplicationInfo.CATEGORY_IMAGE -> Media
            ApplicationInfo.CATEGORY_PRODUCTIVITY -> Productivity
            ApplicationInfo.CATEGORY_MAPS -> Navigation
            ApplicationInfo.CATEGORY_NEWS -> News
            ApplicationInfo.CATEGORY_GAME -> Games
            ApplicationInfo.CATEGORY_ACCESSIBILITY -> Accessibility
            else -> Other
        }
    }
}
