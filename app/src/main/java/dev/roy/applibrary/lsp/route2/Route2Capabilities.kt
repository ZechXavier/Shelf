package dev.roy.applibrary.lsp.route2

/** Evidence collected for one native content slot. Page numbers and holder numbers differ. */
internal data class NativeContentSlot(
    val workTabs: Boolean,
    val categoryMode: Boolean,
    val pagerPages: Int,
    val categoryRecyclerBound: Boolean,
    val searchRecyclerBound: Boolean,
) {
    val libraryPage: Int?
        get() = if (!workTabs && categoryMode && pagerPages >= 2 && categoryRecyclerBound) 1 else null
}

/** Each capability must be established for the current host build, mode, and window. */
internal data class Route2Capabilities(
    val singleNativeSurface: Boolean,
    val content: NativeContentSlot,
    val allAppsLifecycleSupported: Boolean,
    val controlledTransitionSupported: Boolean,
    val horizontalChannelsVerified: Boolean,
) {
    enum class Missing {
        NativeSurface,
        CategoryContent,
        SearchContent,
        AllAppsLifecycle,
        ControlledTransition,
        HorizontalChannels,
    }

    fun missingForLibrary(): Set<Missing> = buildSet {
        if (!singleNativeSurface) add(Missing.NativeSurface)
        if (content.libraryPage == null) add(Missing.CategoryContent)
        if (!content.searchRecyclerBound) add(Missing.SearchContent)
        if (!allAppsLifecycleSupported) add(Missing.AllAppsLifecycle)
        if (!controlledTransitionSupported) add(Missing.ControlledTransition)
        if (!horizontalChannelsVerified) add(Missing.HorizontalChannels)
    }
}
