package dev.roy.applibrary.lsp

import android.app.Activity
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.RelativeLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dev.roy.applibrary.lsp.compat.ModernReflect
import java.lang.reflect.Modifier
import org.json.JSONArray
import kotlin.math.abs

/**
 * 100% ONEXT Visual & Functional Parity + Deterministic State Isolation (v2.1.0).
 *
 * Why v2.0.0 ("Pure-NORMAL without ALL_APPS") was NOT enough to match ONEXT 1:1:
 * In ColorOS 17 (`com.android.launcher`), 5 critical native systems check BOTH:
 * - `Launcher.getAppsView() === apps` AND `Launcher.getAllAppsController() === controller`
 * - `StateManager.getState() === LauncherState.ALL_APPS` (and `StateManager.mStateHandlers` / `mListeners`):
 *   1. Native Full-Screen Wallpaper Blur & Scrim (`OplusAllAppsState.getWorkspaceScrimColor`,
 *      `AnimatorPlaybackController`, `DepthController` state listener, `mBackgroundAnimationManager`):
 *      Only activates full ColorOS frosted glass blur when `StateManager` drives `createAnimationToNewWorkspace(ALL_APPS)`
 *      with `mStateHandlers` remapped to `panel.controller`!
 *   2. Native `CategoryFolder` Expand / Collapse / Drag-Out & Async Blur (`mBackgroundAnimationManager`):
 *      `CategoryFolder` asynchronously reads `mLauncher.getAppsView()` during its spring frames,
 *      `onAppsUpdated`, and `onBackPressed`. If `mAppsView` is not persistently `apps` while active,
 *      folder background blur and icon animations break!
 *   3. Native `COUISearchBar`, IME Keyboard Inset Animation (`TranslateInsetsAnimationCallback`),
 *      and Color-Wheel Filter (`OplusColorFilterPagedView`):
 *      All three check `mLauncher.getAppsView()` and `StateManager.isInState(ALL_APPS)` asynchronously!
 *   4. Native `getFirstMatchForAppClose` (Closing App FloatingIconView morph animation):
 *      ColorOS's `getFirstMatchForAppClose` only searches `mLauncher.getAppsView()` when
 *      `isBackToAllApps()` / `StateManager.getState() === ALL_APPS` is true! In `NORMAL` state,
 *      `Launcher` searches `Workspace` cells first and uses workspace icon scale/radius parameters!
 *
 * Therefore, to achieve **100% ONEXT parity AND zero bugs**, v2.1.0 retains ONEXT's full native
 * `ALL_APPS` container, playback controller, handler remapping, and listener binding while fixing
 * the exact deterministic bugs that caused instability in upstream ONEXT:
 *
 * - Bug Fix 1 (Zero Vertical Shift / Half-Icon Offset `2450.jpg`):
 *   When `panel.active == true`, `panel.controller` is locked to horizontal mode: its vertical
 *   `mTranslateAppsView.translationY` is clamped to `0f` on every `setProgress` / `setState` /
 *   `onPreDraw` pass, while still allowing `controller` to drive native wallpaper blur and depth!
 * - Bug Fix 2 (Zero Blank Native Drawer `2438.jpg`):
 *   - One-way store sync (`drawerStore -> panel.store` only) so `drawerStore` is never clobbered.
 *   - While `panel.active == true`, native `drawer` is locked `INVISIBLE` (`alpha = 0f`), and any
 *     call to `drawerController` is redirected to `panel.controller`.
 *   - On `apps`, the native drawer tab header (`全部 | 分类` & `⋮`) is permanently locked `GONE`
 *     and tab index is locked to `1` (Category tab).
 * - Bug Fix 3 (Zero Subfolder + Grid Overlap `2442.jpg` & Zero Waterfall Drop `2451.jpg`):
 *   - Strict mutual exclusion: while `findOpenPanelFolder() != null`, underlying `CategoryRecyclerView`
 *     and `search_container_all_apps` stay at `alpha = 0f`.
 *   - Swiping up the bottom gesture bar while a subfolder is open intercepts `closeQuitAllApp`
 *     and runs the smooth zoom-back-to-card animation (`folder.close(true)`) with the 2-column
 *     category grid visible behind it.
 * - Bug Fix 4 (Time-Threshold Subfolder Return):
 *   - Within threshold (`<= thresholdMs`): retains open `CategoryFolder` and returns the in-folder icon.
 *   - Beyond threshold (`> thresholdMs`): synchronously closes `CategoryFolder` before Frame 0 of
 *     `getFirstMatchForAppClose` and returns the exact 2x2 quadrant slot on the outer `CategoryFolderIcon`.
 */
internal class LauncherCategoryPanel(
    private val activity: Activity,
    private val manager: Any,
    val drawer: ViewGroup,
    val drawerController: Any,
    private val creating: ThreadLocal<Boolean>,
    private val registerStore: (Any) -> Unit,
    private val unregisterStore: (Any) -> Unit,
    private val modeScope: LauncherCategoryModeScope,
) {
    lateinit var apps: ViewGroup
        private set
    val root: ViewGroup? get() = if (::apps.isInitialized) apps else null
    lateinit var controller: Any
        private set
    lateinit var store: Any
        private set
    val drawerStore = requireNotNull(ModernReflect.callMethod(drawer, "getAppsStore"))
    var active = false
        private set
    private var disposed = false
    private var synchronizing = false
    private var drawerVisibility = View.INVISIBLE
    private var navigationColor = 0
    private var navigationDividerColor = 0
    private var navigationContrast = false
    private val resourceIds = mutableMapOf<String, Int>()
    private val location = IntArray(2)
    private val drawerListeners = listeners().filter { ownsView(it, drawer) }
    private val panelListeners = mutableListOf<Any>()
    private val searchBackgroundBounds = Rect()
    private var topBlur: LauncherCategoryTopBlur? = null
    private var contentTop = 0
    private var statusTop = 0
    private var layoutDirty = true
    private var layingOut = false
    private var lastWidth = -1
    private var lastHeight = -1
    private var lastStatus = -1
    private var lastNavigation = -1
    private var lastIme = -1
    private var verticalParents = emptyList<ViewGroup>()
    private val dimensions = mutableMapOf<String, Int>()
    private val orderPrefs by lazy { activity.getSharedPreferences("onextbox_category_page", Activity.MODE_PRIVATE) }
    private var savedOrder: List<String>? = null
    private var orderChanged = false
    private var finishingFolders = false

    @Volatile
    var inAppReturnTransition = false

    @Volatile
    private var lastHealthyDrawerApps: Array<*> = emptyArray<Any>()

    @Volatile
    private var lastHealthyDrawerFlags: Int = 0

    // Pull-down-to-search state
    private var pullDownX = 0f
    private var pullDownY = 0f
    private var pullPointer = -1
    private var pullAtTop = false
    private var pullTriggeredThisGesture = false
    private var pullSlop = 0f
    private var pullThreshold = 0

    private val bubbleClass = ModernReflect.findClass("com.android.launcher3.BubbleTextView", drawer.javaClass.classLoader)

    private val globalLayoutListener = ViewTreeObserver.OnGlobalLayoutListener {
        if (!inAppReturnTransition) layoutDirty = true
    }
    private val layoutListener = ViewTreeObserver.OnPreDrawListener {
        if (active) runCatching {
            clampVerticalTransforms()
            if (!inAppReturnTransition) {
                val insets = ViewCompat.getRootWindowInsets(apps)
                if (layoutDirty || apps.width != lastWidth || apps.height != lastHeight ||
                    (insets?.getInsets(WindowInsetsCompat.Type.statusBars())?.top ?: -1) != lastStatus ||
                    (insets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0) != lastNavigation ||
                    (insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0) != lastIme
                ) applyLayout()
            }
        }.onFailure { HookLog.w("LauncherCategoryPage", "Category layout unavailable", it) }
        true
    }

    fun prepare() {
        if (::apps.isInitialized) return
        val before = listeners().toList()
        creating.set(true)
        try {
            val parent = drawer.parent as ViewGroup
            val layout = drawer.resources.getIdentifier("all_apps", "layout", "com.android.launcher")
            require(layout != 0) { "Native apps layout missing" }
            apps = activity.layoutInflater.inflate(layout, parent, false) as ViewGroup
            apps.id = View.generateViewId()
            apps.visibility = View.INVISIBLE
            apps.isSaveEnabled = false
            verticalParents = listOfNotNull(
                view("b_level_apps_view_translate") as? ViewGroup,
                view("apps_view_translate") as? ViewGroup,
                view("all_apps_content") as? ViewGroup,
            )
            val contentParent = view("apps_view_translate") as? ViewGroup
            if (contentParent != null) {
                topBlur = LauncherCategoryTopBlur(activity)
                contentParent.addView(topBlur, RelativeLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0))
            }
            store = requireNotNull(ModernReflect.callMethod(apps, "getAppsStore"))
            registerStore(store)
            controller = ModernReflect.newInstance(drawerController.javaClass, activity)
            val nativeTranslate = ModernReflect.getObjectField(drawerController, "mTranslateAppsView") as View
            ModernReflect.setObjectField(controller, "mTranslateAppsView", requireNotNull(apps.findViewById<View>(nativeTranslate.id)))
            val scrim = requireNotNull(ModernReflect.getObjectField(drawerController, "mScrimView"))
            val scrimVisibility = (scrim as View).visibility
            try { ModernReflect.callMethod(controller, "setupViews", scrim, apps) }
            finally { scrim.visibility = scrimVisibility }

            ModernReflect.setObjectField(activity, "mAppsView", apps)
            ModernReflect.setObjectField(activity, "mAllAppsController", controller)
            try { parent.addView(apps, parent.indexOfChild(drawer) + 1) }
            finally {
                ModernReflect.setObjectField(activity, "mAppsView", drawer)
                ModernReflect.setObjectField(activity, "mAllAppsController", drawerController)
            }
            val insets = Rect(ModernReflect.getObjectField(drawer, "mInsets") as Rect)
            ModernReflect.callMethod(apps, "setInsets", insets)
            panelListeners.addAll(listeners().filter { listener -> before.none { it === listener } })
            panelListeners.forEach { listeners().remove(it) }
            snapshotHealthyDrawerApps()
            syncStore(drawerStore)
            ModernReflect.callMethod(apps, "updateCategoryTabVisibility", true, false)
            ModernReflect.callMethod(apps, "switchToTab", 1)
            applyLayout()
            apps.viewTreeObserver.addOnPreDrawListener(layoutListener)
            apps.viewTreeObserver.addOnGlobalLayoutListener(globalLayoutListener)
            apps.requestLayout()
        } catch (error: Throwable) {
            panelListeners.addAll(listeners().filter { listener -> before.none { it === listener } && panelListeners.none { it === listener } })
            dispose()
            throw error
        } finally {
            creating.remove()
        }
    }

    fun activate() {
        prepare()
        if (active) {
            lockPanelSurfaceVisible(keepExpandedFolder = findOpenPanelFolder())
            return
        }
        snapshotHealthyDrawerApps()
        drawerVisibility = drawer.visibility
        syncStore(drawerStore)
        active = true
        layoutDirty = true
        navigationColor = activity.window.navigationBarColor
        navigationDividerColor = activity.window.navigationBarDividerColor
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            navigationContrast = activity.window.isNavigationBarContrastEnforced
        }
        activity.window.navigationBarColor = Color.TRANSPARENT
        activity.window.navigationBarDividerColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            activity.window.isNavigationBarContrastEnforced = false
        }
        ModernReflect.setObjectField(activity, "mAppsView", apps)
        ModernReflect.setObjectField(activity, "mAllAppsController", controller)
        drawerListeners.forEach { listeners().remove(it) }
        panelListeners.forEach { if (listeners().none { listener -> listener === it }) listeners().add(it) }
        remapHandlers(ModernReflect.getObjectField(manager, "mStateHandlers"))
        drawer.visibility = View.INVISIBLE
        drawer.alpha = 0f
        apps.visibility = View.VISIBLE
        apps.alpha = 1f
        apps.translationY = 0f
        ensureCategories()
        topBlur?.warmUpBlur()
    }

    fun findOpenPanelFolder(): ViewGroup? {
        if (!active || !::apps.isInitialized || disposed) return null
        val dragLayer = runCatching { ModernReflect.callMethod(activity, "getDragLayer") as? ViewGroup }.getOrNull()
            ?: return null
        for (i in 0 until dragLayer.childCount) {
            val child = dragLayer.getChildAt(i) as? ViewGroup ?: continue
            if (child.javaClass.name == "com.android.launcher3.allapps.categoryfolder.CategoryFolder" &&
                ownsFolder(child) && child.parent != null &&
                runCatching { ModernReflect.callMethod(child, "isOpen") == true }.getOrDefault(true)
            ) {
                return child
            }
        }
        return null
    }

    fun forceFullScreenWallpaperBlur() {
        if (!active || !::apps.isInitialized || disposed) return
        runCatching {
            modeScope.withDrawer {
                ModernReflect.setObjectField(controller, "mProgress", 0f)
                runCatching { ModernReflect.callMethod(controller, "setProgress", 0f) }
            }
        }
        runCatching {
            val depthController = runCatching { ModernReflect.callMethod(activity, "getDepthController") }.getOrNull()
                ?: runCatching { ModernReflect.getObjectField(activity, "mDepthController") }.getOrNull()
            if (depthController != null) {
                val stateDepth = runCatching { ModernReflect.getObjectField(depthController, "stateDepth") }.getOrNull()
                    ?: runCatching { ModernReflect.getObjectField(depthController, "mStateDepth") }.getOrNull()
                if (stateDepth != null) {
                    runCatching { ModernReflect.callMethod(stateDepth, "setValue", 1.0f) }
                }
            }
        }
        runCatching {
            val scrim = ModernReflect.getObjectField(controller, "mScrimView") as? View
            scrim?.alpha = 1f
        }
        clampVerticalTransforms()
    }

    fun lockPanelSurfaceVisible(keepExpandedFolder: ViewGroup? = null) {
        if (!active || !::apps.isInitialized || disposed) return
        ModernReflect.setObjectField(activity, "mAppsView", apps)
        ModernReflect.setObjectField(activity, "mAllAppsController", controller)
        remapHandlers(ModernReflect.getObjectField(manager, "mStateHandlers"))

        if (drawer.visibility != View.INVISIBLE) drawer.visibility = View.INVISIBLE
        if (drawer.alpha != 0f) drawer.alpha = 0f

        if (apps.visibility != View.VISIBLE) apps.visibility = View.VISIBLE
        if (apps.alpha != 1f) apps.alpha = 1f
        if (apps.translationX != 0f) apps.translationX = 0f
        if (apps.translationY != 0f) apps.translationY = 0f
        if (apps.scaleX != 1f) apps.scaleX = 1f
        if (apps.scaleY != 1f) apps.scaleY = 1f

        for (name in listOf("drawer_tab_view", "category_tab_header", "category_tab", "all_apps_menu", "all_apps_header")) {
            view(name)?.let { if (it.visibility != View.GONE) it.visibility = View.GONE }
        }

        for (parent in verticalParents) {
            if (parent.visibility != View.VISIBLE) parent.visibility = View.VISIBLE
            if (parent.translationX != 0f) parent.translationX = 0f
            if (parent.translationY != 0f) parent.translationY = 0f
            if (parent.scaleX != 1f) parent.scaleX = 1f
            if (parent.scaleY != 1f) parent.scaleY = 1f
        }

        val activeFolder = keepExpandedFolder?.takeIf { it.parent != null }
        val categories = runCatching { ModernReflect.callMethod(apps, "getCategoryRecyclerView") as? ViewGroup }.getOrNull()
        val searchRow = view("search_container_all_apps")

        if (activeFolder != null) {
            // Subfolder is open: keep the underlying 2-column category grid and search bar hidden
            // (`alpha = 0f`) so they NEVER overlap with the open subfolder (`2442.jpg` fix)!
            searchRow?.alpha = 0f
            categories?.alpha = 0f
            activeFolder.visibility = View.VISIBLE
            activeFolder.alpha = 1f
            activeFolder.translationX = 0f
            activeFolder.translationY = 0f
            activeFolder.scaleX = 1f
            activeFolder.scaleY = 1f
        } else {
            val strayFolder = findOpenPanelFolder()
            if (strayFolder != null) {
                closeFolderImmediatelyForExpiredReturn(strayFolder)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                view("apps_view_translate")?.setRenderEffect(null)
            }
            for (parent in verticalParents) {
                if (parent.alpha != 1f) parent.alpha = 1f
            }
            if (!isSearching()) {
                searchRow?.apply {
                    if (visibility != View.VISIBLE) visibility = View.VISIBLE
                    if (alpha != 1f) alpha = 1f
                    if (translationY != 0f) translationY = 0f
                }
                view("all_apps_tabs_view_pager")?.apply {
                    if (visibility != View.VISIBLE) visibility = View.VISIBLE
                    if (alpha != 1f) alpha = 1f
                    if (translationY != 0f) translationY = 0f
                }
                ensureCategories()
                if (categories != null) {
                    if (categories.visibility != View.VISIBLE) categories.visibility = View.VISIBLE
                    if (categories.alpha != 1f) categories.alpha = 1f
                    if (categories.translationY != 0f) categories.translationY = 0f
                    for (i in 0 until categories.childCount) {
                        categories.getChildAt(i)?.apply {
                            if (visibility != View.VISIBLE) visibility = View.VISIBLE
                            if (alpha != 1f) alpha = 1f
                            if (translationX != 0f) translationX = 0f
                            if (translationY != 0f) translationY = 0f
                            if (scaleX != 1f) scaleX = 1f
                            if (scaleY != 1f) scaleY = 1f
                        }
                    }
                }
            }
        }
        forceFullScreenWallpaperBlur()
        topBlur?.warmUpBlur()
    }

    fun deactivate() {
        if (!active) return
        inAppReturnTransition = false
        finishClosingFolders(force = true)
        ModernReflect.setObjectField(activity, "mAppsView", drawer)
        ModernReflect.setObjectField(activity, "mAllAppsController", drawerController)
        active = false
        activity.window.navigationBarColor = navigationColor
        activity.window.navigationBarDividerColor = navigationDividerColor
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            activity.window.isNavigationBarContrastEnforced = navigationContrast
        }
        panelListeners.forEach { listeners().remove(it) }
        drawerListeners.forEach { if (listeners().none { listener -> listener === it }) listeners().add(it) }
        apps.visibility = View.INVISIBLE
        apps.translationX = 0f
        apps.translationY = 0f
        drawer.alpha = 1f
        drawer.visibility = drawerVisibility
        remapHandlers(ModernReflect.getObjectField(manager, "mStateHandlers"))
        runCatching { ensureHealthyNativeDrawer() }
    }

    fun ownsFolder(folder: ViewGroup): Boolean {
        if (!active) return false
        var icon = ModernReflect.getObjectField(folder, "mFolderIcon") as? View
        while (icon != null && icon !== apps) icon = icon.parent as? View
        return icon === apps
    }

    fun resolveOuterFolderIcon(folder: ViewGroup?, launchedView: View? = null): View? {
        if (folder != null) {
            val fromFolder = runCatching { ModernReflect.getObjectField(folder, "mFolderIcon") as? View }.getOrNull()
            if (fromFolder != null) return fromFolder
        }
        var current = launchedView
        val categories = runCatching { ModernReflect.callMethod(apps, "getCategoryRecyclerView") as? ViewGroup }.getOrNull()
        if (categories != null) {
            while (current != null && current.parent !== categories) {
                current = current.parent as? View
            }
            if (current != null && current.parent === categories) return current
        }
        return null
    }

    fun resolveValidReturnTargetOnGrid(folderIcon: View?, clickedView: View?, appTag: Any?): View? {
        val outer = folderIcon ?: return null
        var p: View? = outer
        while (p != null && p !== apps) {
            if (p.translationX != 0f) p.translationX = 0f
            if (p.translationY != 0f) p.translationY = 0f
            if (p.scaleX != 1f) p.scaleX = 1f
            if (p.scaleY != 1f) p.scaleY = 1f
            p.visibility = View.VISIBLE
            p.alpha = 1f
            p = p.parent as? View
        }

        if (clickedView != null && isDescendantOf(clickedView, outer) && clickedView.isAttachedToWindow) {
            zeroViewChainTransforms(clickedView, outer)
            return clickedView
        }

        if (appTag != null && outer is ViewGroup) {
            val matched = findMatchingAppIconInCard(outer, appTag)
            if (matched != null) {
                zeroViewChainTransforms(matched, outer)
                return matched
            }
        }

        if (outer is ViewGroup) {
            val miniGrid = findMiniGridOrPreviewContainer(outer)
            if (miniGrid != null) {
                zeroViewChainTransforms(miniGrid, outer)
                return miniGrid
            }
        }
        return outer
    }

    private fun isDescendantOf(child: View, ancestor: View): Boolean {
        var cur: View? = child
        while (cur != null) {
            if (cur === ancestor) return true
            cur = cur.parent as? View
        }
        return false
    }

    private fun zeroViewChainTransforms(leaf: View, stopAt: View) {
        var cur: View? = leaf
        while (cur != null) {
            cur.visibility = View.VISIBLE
            cur.alpha = 1f
            if (cur.translationX != 0f) cur.translationX = 0f
            if (cur.translationY != 0f) cur.translationY = 0f
            if (cur.scaleX != 1f) cur.scaleX = 1f
            if (cur.scaleY != 1f) cur.scaleY = 1f
            if (cur === stopAt) break
            cur = cur.parent as? View
        }
    }

    private fun sameAppIdentity(a: Any?, b: Any?): Boolean {
        if (a == null || b == null) return false
        if (a === b || a == b) return true
        return runCatching {
            val compA = ModernReflect.callMethod(a, "getTargetComponent")
            val compB = ModernReflect.callMethod(b, "getTargetComponent")
            if (compA != null && compA == compB) return@runCatching true
            val titleA = ModernReflect.getObjectField(a, "title")?.toString()
            val titleB = ModernReflect.getObjectField(b, "title")?.toString()
            !titleA.isNullOrEmpty() && titleA == titleB
        }.getOrDefault(false)
    }

    private fun findMatchingAppIconInCard(group: ViewGroup, targetTag: Any): View? {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i) ?: continue
            if (sameAppIdentity(child.tag, targetTag) && child.width > 0 && child.height > 0) {
                return child
            }
            if (child is ViewGroup) {
                findMatchingAppIconInCard(child, targetTag)?.let { return it }
            }
        }
        return null
    }

    private fun findMiniGridOrPreviewContainer(folderIconGroup: ViewGroup): View? {
        for (i in 0 until folderIconGroup.childCount) {
            val child = folderIconGroup.getChildAt(i) ?: continue
            if (child is ViewGroup && child.childCount >= 4) {
                val fourthQuadrant = child.getChildAt(3)
                if (fourthQuadrant != null && fourthQuadrant.width > 0 && fourthQuadrant.height > 0) {
                    return fourthQuadrant
                }
                return child
            }
        }
        return folderIconGroup.getChildAt(0)?.takeIf { it.width > 0 && it.height > 0 }
    }

    fun folderAnimationNodes(folder: ViewGroup): List<View> {
        val nodes = mutableListOf<View>()
        fun collect(view: View) {
            if (bubbleClass.isInstance(view)) nodes.add(view)
            if (view is ViewGroup) for (index in 0 until view.childCount) collect(view.getChildAt(index))
        }
        collect(folder)
        val extension = ModernReflect.getObjectField(folder, "sOPlusFolderExtV2")
        val animation = extension?.let { ModernReflect.getObjectField(it, "mFolderAnimatorManager") }
        if (animation != null) {
            nodes.addAll((ModernReflect.getObjectField(animation, "mAllAnimIconBubbleTextView") as? List<*>)
                .orEmpty().filterIsInstance<View>())
        }
        return nodes.distinct()
    }

    fun releaseClosedFolder(folder: ViewGroup, nodes: List<View>) {
        for (node in nodes) {
            runCatching {
                ModernReflect.callMethod(node, "setMultiNodeEnable", false, false, false)
                ModernReflect.callMethod(node, "setOriginFancyDrawable", null)
                node.visibility = View.VISIBLE
                node.alpha = 1f
                node.translationX = 0f
                node.translationY = 0f
                node.scaleX = 1f
                node.scaleY = 1f
            }
        }
        (folder.parent as? ViewGroup)?.removeView(folder)
        val background = ModernReflect.getObjectField(apps, "mBackgroundAnimationManager")
        if (background != null) {
            ModernReflect.callMethod(background, "resetFolderAnimState")
            ModernReflect.callMethod(background, "cancelFolderCloseSearchRelatedAnimAndResetToClosedState")
            ModernReflect.setObjectField(background, "mBlur", 0f)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            view("apps_view_translate")?.setRenderEffect(null)
        }
        verticalParents.forEach {
            it.alpha = 1f
            it.translationY = 0f
            it.scaleX = 1f
            it.scaleY = 1f
        }
        view("search_container_all_apps")?.apply {
            visibility = View.VISIBLE
            alpha = 1f
            translationY = 0f
        }
        val categories = ModernReflect.callMethod(apps, "getCategoryRecyclerView") as? ViewGroup
        if (categories != null) {
            categories.visibility = View.VISIBLE
            categories.alpha = 1f
            categories.translationY = 0f
            for (index in 0 until categories.childCount) {
                categories.getChildAt(index).apply {
                    visibility = View.VISIBLE
                    alpha = 1f
                    translationX = 0f
                    translationY = 0f
                    scaleX = 1f
                    scaleY = 1f
                }
            }
        }
        runCatching {
            (ModernReflect.getObjectField(folder, "mFolderIcon") as? View)?.apply {
                visibility = View.VISIBLE
                alpha = 1f
                translationX = 0f
                translationY = 0f
                scaleX = 1f
                scaleY = 1f
            }
        }
        forceFullScreenWallpaperBlur()
        layoutDirty = true
    }

    fun closeFolderImmediatelyForExpiredReturn(folder: ViewGroup) {
        if (!active || finishingFolders) return
        finishingFolders = true
        try {
            modeScope.withDrawer {
                val nodes = folderAnimationNodes(folder)
                runCatching { ModernReflect.callMethod(folder, "resetFolderAnimator") }
                if (folder.parent != null) {
                    runCatching { ModernReflect.callMethod(folder, "close", false) }
                }
                releaseClosedFolder(folder, nodes)
            }
        } finally {
            finishingFolders = false
        }
    }

    fun animateCloseOpenSubFolder(folder: ViewGroup): Boolean {
        if (!active || !::apps.isInitialized || disposed) return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                view("apps_view_translate")?.setRenderEffect(null)
            }
            for (parent in verticalParents) {
                parent.visibility = View.VISIBLE
                parent.alpha = 1f
                parent.translationY = 0f
                parent.scaleX = 1f
                parent.scaleY = 1f
            }
            view("search_container_all_apps")?.apply {
                visibility = View.VISIBLE
                alpha = 1f
                translationY = 0f
            }
            val categories = runCatching { ModernReflect.callMethod(apps, "getCategoryRecyclerView") as? ViewGroup }.getOrNull()
            if (categories != null) {
                categories.visibility = View.VISIBLE
                categories.alpha = 1f
                categories.translationY = 0f
                for (i in 0 until categories.childCount) {
                    categories.getChildAt(i)?.apply {
                        visibility = View.VISIBLE
                        alpha = 1f
                    }
                }
            }
            forceFullScreenWallpaperBlur()

            modeScope.withDrawer {
                val closedWithAnim = runCatching {
                    ModernReflect.callMethod(folder, "close", true)
                    true
                }.getOrElse {
                    runCatching {
                        ModernReflect.callMethod(folder, "animateClosed")
                        true
                    }.getOrDefault(false)
                }
                if (!closedWithAnim) {
                    closeFolderImmediatelyForExpiredReturn(folder)
                }
            }
            true
        }.onFailure {
            runCatching { closeFolderImmediatelyForExpiredReturn(folder) }
        }.getOrDefault(false)
    }

    fun finishClosingFolders(force: Boolean = false) {
        if (!active || finishingFolders) return
        val dragLayer = ModernReflect.callMethod(activity, "getDragLayer") as ViewGroup
        val folders = (0 until dragLayer.childCount).map { dragLayer.getChildAt(it) }
            .filterIsInstance<ViewGroup>().filter {
                it.javaClass.name == "com.android.launcher3.allapps.categoryfolder.CategoryFolder" && ownsFolder(it) &&
                    (force || ModernReflect.callMethod(it, "isOpen") != true)
            }
        finishingFolders = true
        try {
            modeScope.withDrawer {
                for (folder in folders) {
                    val nodes = folderAnimationNodes(folder)
                    ModernReflect.callMethod(folder, "resetFolderAnimator")
                    if (folder.parent != null) ModernReflect.callMethod(folder, "close", false)
                    releaseClosedFolder(folder, nodes)
                }
            }
        } finally { finishingFolders = false }
    }

    fun remapHandlers(handlers: Any?): Any? {
        if (handlers == null || !::controller.isInitialized) return handlers
        for (index in 0 until java.lang.reflect.Array.getLength(handlers)) {
            val handler = java.lang.reflect.Array.get(handlers, index)
            if (handler === drawerController || handler === controller) {
                java.lang.reflect.Array.set(handlers, index, if (active) controller else drawerController)
            }
        }
        return handlers
    }

    private fun snapshotHealthyDrawerApps() {
        runCatching {
            val current = storeFullApps(drawerStore)
            if (current.size >= lastHealthyDrawerApps.size && current.isNotEmpty()) {
                lastHealthyDrawerApps = current.clone()
                lastHealthyDrawerFlags = ModernReflect.getObjectField(drawerStore, "mModelFlags") as Int
            }
        }
    }

    @Synchronized
    fun syncStore(source: Any) {
        if (!::store.isInitialized || disposed || synchronizing) return
        if (source !== drawerStore) return
        snapshotHealthyDrawerApps()
        if (inAppReturnTransition) return
        synchronizing = true
        try {
            val sourceApps = storeFullApps(drawerStore).takeIf { it.isNotEmpty() } ?: lastHealthyDrawerApps
            if (sourceApps.isEmpty()) return
            val targetApps = storeFullApps(store)
            val count = sourceApps.size
            val flags = ModernReflect.getObjectField(drawerStore, "mModelFlags") as Int
            val targetFlags = ModernReflect.getObjectField(store, "mModelFlags") as Int
            if (LauncherCategoryPageRules.sameAppSnapshot(sourceApps, targetApps, flags, targetFlags)) return
            modeScope.withDrawer { ModernReflect.callMethod(store, "setApps", sourceApps, 0, count, flags) }
        } finally {
            synchronizing = false
        }
    }

    private fun storeFullApps(storeObj: Any): Array<*> {
        val full = runCatching { ModernReflect.callMethod(storeObj, "getAllApps") as? Array<*> }.getOrNull()
        if (full != null && full.isNotEmpty()) return full
        val appsArr = runCatching { ModernReflect.callMethod(storeObj, "getApps") as? Array<*> }.getOrNull()
        return appsArr ?: emptyArray<Any>()
    }

    @Synchronized
    fun ensureHealthyNativeDrawer() {
        if (disposed || synchronizing) return
        synchronizing = true
        try {
            val currentDrawerApps = storeFullApps(drawerStore)
            val panelApps = if (::store.isInitialized) storeFullApps(store) else emptyArray<Any>()
            val bestSnapshot = when {
                lastHealthyDrawerApps.size >= panelApps.size && lastHealthyDrawerApps.isNotEmpty() -> lastHealthyDrawerApps
                panelApps.isNotEmpty() -> panelApps
                else -> currentDrawerApps
            }
            if (bestSnapshot.isNotEmpty() && currentDrawerApps.size < bestSnapshot.size) {
                val flags = if (lastHealthyDrawerFlags != 0) lastHealthyDrawerFlags
                else (ModernReflect.getObjectField(drawerStore, "mModelFlags") as? Int ?: 0)
                ModernReflect.callMethod(drawerStore, "setApps", bestSnapshot, 0, bestSnapshot.size, flags)
            }
            runCatching {
                val mainRecycler = ModernReflect.callMethod(drawer, "getMainRecyclerView") as? View
                mainRecycler?.visibility = View.VISIBLE
                mainRecycler?.alpha = 1f
                val activeRecycler = ModernReflect.callMethod(drawer, "getActiveRecyclerView") as? View
                activeRecycler?.visibility = View.VISIBLE
                activeRecycler?.alpha = 1f
            }
        } finally {
            synchronizing = false
        }
    }

    fun ensureCategories() {
        if (!::store.isInitialized || disposed) return
        val list = requireNotNull(ModernReflect.callMethod(apps, "getAppsForCategory"))
        val items = ModernReflect.callMethod(list, "getCategoryAdapterItems") as List<*>
        val installed = storeFullApps(store)
        if (items.isEmpty() && installed.isNotEmpty()) {
            ModernReflect.callMethod(list, "invalidateCategoryDataFingerprint")
            ModernReflect.setObjectField(list, "isNeedAnimation", false)
            modeScope.withDrawer { ModernReflect.callMethod(list, "onAppsUpdated") }
        }
    }

    fun applyLayout() {
        if (!::apps.isInitialized || disposed || layingOut) return
        layingOut = true
        try {
            applyFullLayout()
            val insets = ViewCompat.getRootWindowInsets(apps)
            lastWidth = apps.width
            lastHeight = apps.height
            lastStatus = insets?.getInsets(WindowInsetsCompat.Type.statusBars())?.top ?: -1
            lastNavigation = insets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
            lastIme = insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
            layoutDirty = false
        } finally { layingOut = false }
    }

    fun prepareHorizontalEntry() {
        applyLayout()
        forceFullScreenWallpaperBlur()
        topBlur?.warmUpBlur()
        modeScope.withDrawer { ModernReflect.callMethod(controller, "initColorFilter", 0f) }
    }

    fun clampVerticalTransforms() {
        for (parent in verticalParents) {
            if (parent.translationY != 0f) parent.translationY = 0f
            if (parent.scaleX != 1f) parent.scaleX = 1f
            if (parent.scaleY != 1f) parent.scaleY = 1f
        }
        view("search_container_all_apps")?.let { if (it.translationY != 0f) it.translationY = 0f }
    }

    private fun applyFullLayout() {
        resetVerticalPadding(apps)
        apps.clipChildren = true
        for (parent in verticalParents) {
            resetVerticalPadding(parent)
            if (active) {
                parent.translationY = 0f
                parent.scaleX = 1f
                parent.scaleY = 1f
            }
            val params = parent.layoutParams as? ViewGroup.MarginLayoutParams
            if (params != null && (params.topMargin != 0 || params.bottomMargin != 0)) {
                params.topMargin = 0
                params.bottomMargin = 0
                parent.layoutParams = params
            }
        }
        view("all_apps_bg_layer")?.let { if (it.background != null) it.background = null }
        for (name in listOf("drawer_tab_view", "category_tab_header", "category_tab", "all_apps_menu", "all_apps_header")) {
            view(name)?.let { if (it.visibility != View.GONE) it.visibility = View.GONE }
        }
        val search = view("search_container_all_apps") ?: return
        val params = search.layoutParams as? RelativeLayout.LayoutParams ?: return
        val rowWidth = LauncherCategoryPageRules.searchRowWidth(apps.width, dimension("category_folder_padding_start"))
        if (rowWidth > 0 && params.width != rowWidth) {
            params.width = rowWidth
            params.removeRule(RelativeLayout.ALIGN_PARENT_START)
            params.removeRule(RelativeLayout.ALIGN_PARENT_END)
            params.removeRule(RelativeLayout.ALIGN_PARENT_LEFT)
            params.removeRule(RelativeLayout.ALIGN_PARENT_RIGHT)
            params.addRule(RelativeLayout.CENTER_HORIZONTAL)
            params.leftMargin = 0
            params.rightMargin = 0
            params.marginStart = 0
            params.marginEnd = 0
            search.layoutParams = params
            ModernReflect.callMethod(search, "resetColorFilter", false)
        }
        val insets = ViewCompat.getRootWindowInsets(apps)
        val status = insets?.getInsets(WindowInsetsCompat.Type.statusBars())?.top ?: (ModernReflect.getObjectField(apps, "mInsets") as Rect).top
        val navigation = insets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
        val ime = insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
        val rootTop = windowTop(apps)
        val rowHeight = maxOf(
            dimension("all_apps_search_content_height"),
            view("drawer_search_container_bg")?.measuredHeight ?: 0,
            view("color_filter_container_view")?.measuredHeight ?: 0,
        )
        val layout = LauncherCategoryPageRules.layout(status, rootTop, rowHeight, navigation, ime, apps.resources.displayMetrics.density)
        contentTop = layout.contentTop
        statusTop = (status - rootTop).coerceAtLeast(0)
        topBlur?.let { blur ->
            val blurParams = blur.layoutParams as RelativeLayout.LayoutParams
            if (blurParams.height != contentTop) {
                blurParams.height = contentTop
                blur.layoutParams = blurParams
            }
            blur.updateFade(statusTop)
        }
        val rowTop = (layout.searchTop - (windowTop(search.parent as View) - rootTop)).coerceAtLeast(0)
        if (params.getRule(RelativeLayout.ALIGN_PARENT_BOTTOM) != 0 ||
            params.getRule(RelativeLayout.ALIGN_PARENT_TOP) == 0 || params.topMargin != rowTop || params.bottomMargin != 0
        ) {
            params.removeRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
            params.addRule(RelativeLayout.ALIGN_PARENT_TOP)
            params.topMargin = rowTop
            params.bottomMargin = 0
            search.layoutParams = params
        }
        if (search.paddingBottom != 0) search.setPadding(search.paddingLeft, search.paddingTop, search.paddingRight, 0)
        if (search.translationY != 0f) search.translationY = 0f
        for (name in listOf("all_apps_tabs_view_pager", "all_apps_search", "all_apps_color_filter_paged_view")) {
            val container = view(name) ?: continue
            if (container is ViewGroup) {
                resetVerticalPadding(container)
                container.clipChildren = true
                container.clipToPadding = true
            }
            val containerParams = container.layoutParams as? RelativeLayout.LayoutParams ?: continue
            val top = 0
            val bottom = LauncherCategoryPageRules.listImeInset(name == "all_apps_search", ime)
            if (containerParams.topMargin != top || containerParams.bottomMargin != bottom ||
                containerParams.getRule(RelativeLayout.BELOW) != 0
            ) {
                containerParams.removeRule(RelativeLayout.BELOW)
                containerParams.topMargin = top
                containerParams.bottomMargin = bottom
                container.layoutParams = containerParams
            }
        }
        val recyclers = listOfNotNull(
            ModernReflect.callMethod(apps, "getCategoryRecyclerView"),
            ModernReflect.callMethod(apps, "getMainRecyclerView"),
            view("apps_list_view_search"), view("apps_list_view_search_animate"),
        )
        for (recycler in recyclers) {
            val view = recycler as? ViewGroup ?: continue
            val isSearch = view.id == resourceId("apps_list_view_search") || view.id == resourceId("apps_list_view_search_animate")
            val bottomPadding = if (isSearch) layout.bottomInset - ime.coerceAtLeast(0)
                else navigation.coerceAtLeast(0) + (8 * apps.resources.displayMetrics.density).toInt()
            val topPadding = LauncherCategoryPageRules.contentPadding(layout.contentTop, layoutTop(view))
            if (view.paddingTop != topPadding || view.paddingBottom != bottomPadding) {
                view.setPadding(view.paddingLeft, topPadding, view.paddingRight, bottomPadding)
            }
            view.clipChildren = true
            view.clipToPadding = false
        }
        val colors = view("all_apps_color_filter_paged_view") as? ViewGroup ?: return
        for (index in 0 until colors.childCount) {
            val page = colors.getChildAt(index) as? ViewGroup ?: continue
            val recycler = page.findViewById<ViewGroup>(resourceId("apps_list_view_color_filter")) ?: continue
            val title = page.findViewById<View>(resourceId("title_color_filter")) ?: continue
            val titleParams = title.layoutParams as? FrameLayout.LayoutParams ?: continue
            val titleHeight = titleParams.height.takeIf { it > 0 } ?: title.measuredHeight
            val pageTop = layoutTop(page)
            val colorLayout = LauncherCategoryPageRules.colorLayout(layout.contentTop, titleHeight, apps.resources.displayMetrics.density)
            val titleTop = LauncherCategoryPageRules.contentPadding(colorLayout.titleTop, pageTop)
            if (titleParams.gravity != (Gravity.TOP or Gravity.START) || titleParams.topMargin != titleTop || titleParams.bottomMargin != 0) {
                titleParams.gravity = Gravity.TOP or Gravity.START
                titleParams.topMargin = titleTop
                titleParams.bottomMargin = 0
                title.layoutParams = titleParams
            }
            val listParams = recycler.layoutParams as? FrameLayout.LayoutParams ?: continue
            if (listParams.height != ViewGroup.LayoutParams.MATCH_PARENT || listParams.gravity != Gravity.TOP ||
                listParams.topMargin != 0 || listParams.bottomMargin != 0
            ) {
                listParams.height = ViewGroup.LayoutParams.MATCH_PARENT
                listParams.gravity = Gravity.TOP
                listParams.topMargin = 0
                listParams.bottomMargin = 0
                recycler.layoutParams = listParams
            }
            val topPadding = LauncherCategoryPageRules.contentPadding(colorLayout.listTop, pageTop)
            val bottomPadding = navigation.coerceAtLeast(0) + (8 * apps.resources.displayMetrics.density).toInt()
            if (recycler.paddingTop != topPadding || recycler.paddingBottom != bottomPadding) {
                recycler.setPadding(recycler.paddingLeft, topPadding, recycler.paddingRight, bottomPadding)
            }
            recycler.clipToPadding = false
            recycler.clipChildren = true
            val pivot = layout.searchTop + rowHeight / 2f - pageTop
            ModernReflect.setObjectField(colors, "serachContainerCenterHeight", page.height - pivot)
            page.pivotY = pivot
        }
    }

    fun handlePullToSearchTouch(event: MotionEvent, cancelChildTouches: () -> Unit): Boolean {
        if (!active || !::apps.isInitialized || disposed) return false
        val list = runCatching { ModernReflect.callMethod(apps, "getCategoryRecyclerView") as? View }.getOrNull()
            ?: return false
        if (pullSlop <= 0f) {
            pullSlop = ViewConfiguration.get(activity).scaledTouchSlop.toFloat()
            pullThreshold = LauncherCategoryPageRules.pullToSearchThresholdPx(
                activity.resources.displayMetrics.density,
            )
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pullTriggeredThisGesture = false
                pullPointer = event.getPointerId(0)
                pullDownY = event.rawY
                pullDownX = event.rawX
                val folderOpen = findOpenPanelFolder() != null
                val inListBounds = runCatching {
                    val r = Rect()
                    list.getGlobalVisibleRect(r) && r.contains(event.rawX.toInt(), event.rawY.toInt())
                }.getOrDefault(false)
                pullAtTop = inListBounds && !folderOpen && !isSearching() && !list.canScrollVertically(-1)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!pullAtTop || pullTriggeredThisGesture) return pullTriggeredThisGesture
                if (findOpenPanelFolder() != null || isSearching() || list.canScrollVertically(-1)) {
                    pullAtTop = false
                    return false
                }
                val index = event.findPointerIndex(pullPointer)
                if (index < 0) return false
                val dy = event.rawY - pullDownY
                val dx = event.rawX - pullDownX
                if (dy < -pullSlop || abs(dx) > pullSlop * 1.5f && abs(dx) > dy) {
                    pullAtTop = false
                    return false
                }
                if (dy > abs(dx) * 1.25f &&
                    LauncherCategoryPageRules.shouldOpenPullSearch(dy.toInt(), pullThreshold)
                ) {
                    pullTriggeredThisGesture = true
                    pullAtTop = false
                    cancelChildTouches()
                    openSearch()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasTriggered = pullTriggeredThisGesture
                pullAtTop = false
                pullTriggeredThisGesture = false
                if (wasTriggered) return true
            }
        }
        return false
    }

    fun openSearch(): Boolean {
        if (!::apps.isInitialized || disposed || !active) return false
        if (isSearching()) return false
        val container = findSearchContainer() ?: return false
        return runCatching {
            modeScope.withDrawer {
                val invoked = runCatching {
                    ModernReflect.callMethod(container, "onSearchBarClick")
                    true
                }.getOrElse {
                    val bar = view("drawer_search_container_bg")
                        ?: runCatching { ModernReflect.callMethod(apps, "getSearchView") as? View }.getOrNull()
                        ?: container
                    bar.performClick()
                }
                invoked
            }
            true
        }.onFailure {
            HookLog.w("LauncherCategoryPage", "Category pull-to-search unavailable", it)
        }.getOrDefault(false)
    }

    private fun findSearchContainer(): View? {
        val row = view("search_container_all_apps")
        if (row != null) {
            if (row.javaClass.methods.any { it.name == "onSearchBarClick" }) return row
            if (row is ViewGroup) {
                for (i in 0 until row.childCount) {
                    val child = row.getChildAt(i) ?: continue
                    if (child.javaClass.methods.any { it.name == "onSearchBarClick" }) return child
                }
            }
        }
        var current = runCatching { ModernReflect.callMethod(apps, "getSearchView") as? View }.getOrNull()
        while (current != null && current !== apps) {
            if (current.javaClass.methods.any { it.name == "onSearchBarClick" }) return current
            current = current.parent as? View
        }
        return row
    }

    private fun isSearching(): Boolean =
        runCatching { ModernReflect.callMethod(apps, "hasEnterSearchMode") == true }.getOrDefault(false)

    fun syncSearchBackground(searchBar: View, bounds: Rect) {
        if (!::apps.isInitialized || disposed || bounds.isEmpty || searchBackgroundBounds == bounds) return
        val background = view("drawer_search_container_bg") ?: return
        searchBackgroundBounds.set(bounds)
        (ModernReflect.getObjectField(searchBar, "mBackgroundRect") as Rect).set(bounds)
        ModernReflect.callMethod(apps, "setSearchbgBounds", bounds.left, bounds.top, bounds.right, bounds.bottom, background)
        background.invalidateOutline()
    }

    fun prepareIconReturn(folder: ViewGroup? = null) {
        clampVerticalTransforms()
        lockPanelSurfaceVisible(keepExpandedFolder = folder)
        if (layoutDirty) applyLayout()
        if (!active) return
        for (root in listOfNotNull(apps, folder)) {
            if (!root.isAttachedToWindow || !root.isLayoutRequested || root.width <= 0 || root.height <= 0) continue
            root.measure(
                View.MeasureSpec.makeMeasureSpec(root.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(root.height, View.MeasureSpec.EXACTLY),
            )
            root.layout(root.left, root.top, root.right, root.bottom)
        }
    }

    fun fadeBounds(view: View): LauncherCategoryPageRules.Fade =
        LauncherCategoryPageRules.topFade(statusTop, contentTop, layoutTop(view), view.height)

    fun ownsStore(value: Any?): Boolean = ::store.isInitialized && store === value

    private fun categoryOrder(): List<String> = savedOrder ?: runCatching {
        val values = JSONArray(orderPrefs.getString("folder_order", "[]"))
        List(values.length()) { values.getString(it) }
    }.getOrDefault(emptyList()).also { savedOrder = it }

    fun saveCategoryOrder(items: List<*>) {
        savedOrder = items.filterNotNull().filter { ModernReflect.getObjectField(it, "viewType") == 1 }
            .map { ModernReflect.getObjectField(it, "enumType") as String }
        orderChanged = true
    }

    fun commitCategoryOrder() {
        if (!orderChanged) return
        orderPrefs.edit().putString("folder_order", JSONArray(categoryOrder()).toString()).apply()
        orderChanged = false
    }

    @Suppress("UNCHECKED_CAST")
    fun restoreCategoryOrder(value: Any?) {
        val order = categoryOrder()
        if (order.isEmpty()) return
        val items = value as? MutableList<Any> ?: return
        val slots = items.indices.filter { ModernReflect.getObjectField(items[it], "viewType") == 1 }
        val folders = slots.map { items[it] }
        val aliases = folders.map { ModernReflect.getObjectField(it, "enumType") as String }
        val sorted = LauncherCategoryPageRules.categoryOrder(aliases, order)
        val byAlias = aliases.zip(folders).toMap()
        if (sorted.size != slots.size) return
        for (index in slots.indices) {
            val folder = byAlias.getValue(sorted[index])
            ModernReflect.setObjectField(folder, "categoryFolderOrder", index + 1)
            items[slots[index]] = folder
        }
    }

    private fun resetVerticalPadding(view: View) {
        if (view.paddingTop != 0 || view.paddingBottom != 0) view.setPadding(view.paddingLeft, 0, view.paddingRight, 0)
    }

    private fun windowTop(view: View): Int {
        view.getLocationInWindow(location)
        return location[1]
    }

    private fun layoutTop(view: View): Int {
        var current = view
        var top = 0
        while (current !== apps) {
            top += current.top
            current = current.parent as? View ?: break
        }
        return top
    }

    fun dispose() {
        if (disposed) return
        commitCategoryOrder()
        deactivate()
        disposed = true
        if (::apps.isInitialized) {
            if (apps.viewTreeObserver.isAlive) {
                apps.viewTreeObserver.removeOnPreDrawListener(layoutListener)
                apps.viewTreeObserver.removeOnGlobalLayoutListener(globalLayoutListener)
            }
            ModernReflect.setObjectField(activity, "mAppsView", apps)
            ModernReflect.setObjectField(activity, "mAllAppsController", if (::controller.isInitialized) controller else drawerController)
            try { (apps.parent as? ViewGroup)?.removeView(apps) }
            finally {
                ModernReflect.setObjectField(activity, "mAppsView", drawer)
                ModernReflect.setObjectField(activity, "mAllAppsController", drawerController)
            }
            runCatching { ModernReflect.callMethod(activity, "removeOnDeviceProfileChangeListener", apps) }
        }
        panelListeners.forEach { listeners().remove(it) }
        if (::controller.isInitialized) runCatching { ModernReflect.callMethod(activity, "removeOnDeviceProfileChangeListener", controller) }
        if (::store.isInitialized) unregisterStore(store)
    }

    private fun view(name: String): View? {
        val id = resourceId(name)
        return if (id == 0) null else apps.findViewById(id)
    }

    private fun resourceId(name: String): Int =
        resourceIds.getOrPut(name) { apps.resources.getIdentifier(name, "id", "com.android.launcher") }

    private fun dimension(name: String): Int = dimensions.getOrPut(name) {
        val id = apps.resources.getIdentifier(name, "dimen", "com.android.launcher")
        if (id == 0) 0 else apps.resources.getDimensionPixelSize(id)
    }

    @Suppress("UNCHECKED_CAST")
    private fun listeners(): MutableList<Any> = ModernReflect.getObjectField(manager, "mListeners") as MutableList<Any>

    private fun ownsView(listener: Any, root: View): Boolean = listener.javaClass.declaredFields.any { field ->
        if (Modifier.isStatic(field.modifiers) || !View::class.java.isAssignableFrom(field.type)) false
        else runCatching {
            field.isAccessible = true
            var view = field.get(listener) as? View
            while (view != null && view !== root) view = view.parent as? View
            view === root
        }.getOrDefault(false)
    }
}
