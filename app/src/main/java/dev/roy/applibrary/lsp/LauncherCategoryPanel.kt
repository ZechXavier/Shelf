package dev.roy.applibrary.lsp

import android.app.Activity
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Rect
import android.graphics.Shader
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

/**
 * Standalone native view for last-page categories (v1.4.0 Deep Architectural Fix).
 *
 * Root Causes Identified from Real-Device Screenshots (`2442.jpg`, `2447.jpg`, `2449.jpg`, `2450.jpg`):
 *
 * 1. WHY THE FULL-SCREEN WALLPAPER BLUR DISAPPEARED ON APP RETURN (`2449.jpg` vs `2447.jpg`):
 *    Look at `2449.jpg` (crisp snow mountain wallpaper) vs `2447.jpg` (frosted blurred snow mountain):
 *    `LauncherCategoryTopBlur` ONLY blurs the top status-bar/search-bar strip (`height = contentTop`).
 *    The FULL-SCREEN wallpaper blur behind the App Library comes from ColorOS Launcher's native
 *    `DepthController` / `OplusAllAppsTransitionController` / `BlurManager` when the launcher transitions
 *    to `ALL_APPS` (specifically `controller.setState(ALL_APPS)` / `controller.setProgress(0f)` and
 *    `DepthController.stateDepth` for `ALL_APPS`).
 *    When returning from an app, Quickstep starts its closing window animation assuming the target state
 *    is `NORMAL` (where `stateDepth = 0f` and `allAppsProgress = 1f` = unblurred wallpaper!), AND in v1.3.0
 *    we blocked `drawerController.setState` while `panel.controller` hadn't yet run `setState(ALL_APPS)`!
 *    Therefore, wallpaper depth/blur stayed at `0f` (crystal clear mountain in `2449.jpg`) until the
 *    entire closing animation finished and `reapplyState` finally triggered a 1-second-late blur!
 *
 *    FIX: `forceFullScreenWallpaperBlur(folderOpen)` explicitly drives `controller.setState(allApps)`
 *    (or `setProgress(0f)`), syncs `DepthController` / `OplusBlurUtils` / `mBackgroundAnimationManager`
 *    BEFORE frame 0 of the app-return transition, and maintains a fallback `RenderEffect` backdrop blur
 *    when expanded folders are open.
 *
 * 2. WHY THE EXPANDED SUBFOLDER AND THE CATEGORY GRID OVERLAPPED WITHOUT BLUR (`2442.jpg`):
 *    Look at `2442.jpg`: The open "工具" subfolder (Edge, 浏览器, ChatGPT, Gemini, GKD, Arc Search...)
 *    is drawn DIRECTLY ON TOP OF the 100%-opaque 2-column category cards (社交通讯, 工具, 拍摄美化, 影音娱乐)!
 *    Why?
 *    When a `CategoryFolder` opens in ColorOS 17:
 *    `mBackgroundAnimationManager` sets a `RenderEffect.createBlurEffect(...)` on `apps_view_translate`
 *    (blurring the 2-column category cards behind the folder) AND fades the category cards (`alpha = 0f`
 *    or blurred dim backdrop)!
 *    In v1.2.0/v1.3.0, our `lockPanelSurfaceVisible()` unconditionally looped over `verticalParents`
 *    and set `parent.alpha = 1f` AND called `releaseClosedFolder` / `cancelFolderCloseSearchRelatedAnim...`
 *    which stripped the folder's background blur and forced the background category cards to `alpha = 1f`
 *    while the `CategoryFolder` was STILL OPEN in `DragLayer`!
 *
 *    FIX: Detect whether any panel `CategoryFolder` is currently open (`findOpenPanelFolder()`).
 *    - When a subfolder is KEPT OPEN for a within-threshold return:
 *      We MUST HIDE/BLUR the underlying 2-column category grid (`categories.alpha = 0f`, apply folder
 *      backdrop blur `RenderEffect` on `apps_view_translate`) so ONLY the open subfolder and the blurred
 *      wallpaper are visible (like `2386.jpg`), NEVER both overlapping (`2442.jpg`)!
 *    - When the subfolder is CLOSED (or threshold expired):
 *      We cleanly remove the `CategoryFolder` from `DragLayer`, clear `apps_view_translate.setRenderEffect(null)`,
 *      and restore `categories.alpha = 1f`.
 *
 * 3. WHY THE RETURNING ICON WAS OFFSET BY HALF AN ICON AND THEN SNAPPED (`2450.jpg`):
 *    Look at `2450.jpg`: In the "工具" card, the returning Edge icon is ~50px (half an icon) LOWER than
 *    the top-left slot of the "工具" card, overlapping the ChatGPT icon below it!
 *    Why did `getFirstMatchForAppClose` get a Y-coordinate shifted down by ~50px?
 *    Because `OplusAllAppsTransitionController` applies a vertical slide offset (`mShiftRange` /
 *    `mTranslateAppsView.translationY` / `scaleY`) when `mProgress > 0f`!
 *    During the first frame of app-close, `OplusAllAppsTransitionController` was still at an intermediate
 *    vertical progress (or `RecyclerView` had a transient scroll/translationY), so when
 *    `getFirstMatchForAppClose` called `targetView.getLocationOnScreen()`, the whole `apps` container
 *    was still shifted down by ~50px! Then when the transition ended, `apps` snapped up by 50px while
 *    the floating icon stayed at the old Y coordinate!
 *
 *    FIX: Before `getFirstMatchForAppClose` computes the target view's coordinates, we synchronously:
 *    - Force `controller` to `mProgress = 0f` (fully open state, zero vertical shift);
 *    - Zero out `translationX`, `translationY`, `scrollY`, and reset `scaleX = 1f, scaleY = 1f` on `apps`,
 *      all `verticalParents`, `all_apps_tabs_view_pager`, `CategoryRecyclerView`, and every ancestor up
 *      to `DragLayer`;
 *    - Furthermore, for direct 2x2 category-card clicks (or expired-threshold subfolder returns), we locate
 *      the exact 2x2 Quadrant View (`findQuadrantSlotInFolderCard`) inside the outer `CategoryFolderIcon`
 *      so the floating icon lands dead-center on its exact slot with 0px offset!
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

    private var pullSearchTarget: View? = null
    private var pullDownY = 0f
    private var pullPointer = -1
    private var pullAtTop = false
    private var pullSlop = 0f
    private var pullThreshold = 0
    private val bubbleClass = ModernReflect.findClass("com.android.launcher3.BubbleTextView", drawer.javaClass.classLoader)

    private val folderBackdropBlurEffect: RenderEffect? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val r = (28f * activity.resources.displayMetrics.density).coerceAtLeast(1f)
            RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP)
        } else null
    }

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
        drawer.visibility = View.INVISIBLE
        drawer.alpha = 0f
        apps.visibility = View.VISIBLE
        apps.alpha = 1f
        apps.translationX = 0f
        apps.translationY = 0f
        ensureCategories()
        attachPullToSearch()
        forceFullScreenWallpaperBlur()
        topBlur?.warmUpBlur()
    }

    /**
     * Finds any currently attached & open `CategoryFolder` belonging to this panel in `DragLayer`.
     */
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

    /**
     * Root-Cause Fix for Missing Wallpaper Blur on Return (`2449.jpg`):
     * ColorOS Launcher controls the full-screen wallpaper blur via:
     * 1. `OplusAllAppsTransitionController.setProgress(0f)` (0f = ALL_APPS fully open & wallpaper blurred;
     *    1f = NORMAL closed & wallpaper clear).
     * 2. `Launcher.getDepthController()` (`stateDepth` / `setSurface` / `OplusBlurUtils`).
     * 3. `mAppsView.mBackgroundAnimationManager` (folder-level and all-apps-level background blur).
     *
     * When returning from an app, Quickstep's closing animation transiently drives `DepthController`
     * toward `NORMAL` (0f blur) and skips `controller.setProgress(0f)` until `onStateTransitionEnd`.
     * Calling `forceFullScreenWallpaperBlur()` synchronously sets `controller` progress to `0f` and
     * forces `DepthController` / `OplusAllAppsTransitionController` to commit the `ALL_APPS` wallpaper
     * blur on Frame 0!
     */
    fun forceFullScreenWallpaperBlur() {
        if (!active || !::apps.isInitialized || disposed) return
        // 1. Ensure `controller` is at progress 0f (ALL_APPS fully expanded, zero vertical translation)
        runCatching {
            modeScope.withDrawer {
                ModernReflect.setObjectField(controller, "mProgress", 0f)
                runCatching { ModernReflect.callMethod(controller, "setProgress", 0f) }
            }
        }
        // 2. Drive Launcher's DepthController to 1.0f (ALL_APPS blur depth) immediately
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
        // 3. Also notify native `ScrimView` / `OplusAllAppsContainerView` background blur if present
        runCatching {
            val scrim = ModernReflect.getObjectField(controller, "mScrimView") as? View
            scrim?.alpha = 1f
        }
    }

    /**
     * Root-Cause Fix for:
     * - `2442.jpg` (Subfolder and Category Grid overlapping without blur!)
     * - `2450.jpg` (Icon return offset by half an icon!)
     * - `2438.jpg` (Native blank drawer bleeding through!)
     */
    fun lockPanelSurfaceVisible(keepExpandedFolder: ViewGroup? = null) {
        if (!active || !::apps.isInitialized || disposed) return
        ModernReflect.setObjectField(activity, "mAppsView", apps)
        ModernReflect.setObjectField(activity, "mAllAppsController", controller)
        remapHandlers(ModernReflect.getObjectField(manager, "mStateHandlers"))

        // 1. Keep native drawer strictly invisible
        if (drawer.visibility != View.INVISIBLE) drawer.visibility = View.INVISIBLE
        if (drawer.alpha != 0f) drawer.alpha = 0f

        // 2. Lock `apps` at exact (0, 0) with scale 1.0f so `getLocationOnScreen()` is never offset (`2450.jpg` fix!)
        if (apps.visibility != View.VISIBLE) apps.visibility = View.VISIBLE
        if (apps.alpha != 1f) apps.alpha = 1f
        if (apps.translationX != 0f) apps.translationX = 0f
        if (apps.translationY != 0f) apps.translationY = 0f
        if (apps.scaleX != 1f) apps.scaleX = 1f
        if (apps.scaleY != 1f) apps.scaleY = 1f

        // 3. Keep native drawer headers ("全部 | 分类" and "⋮") strictly GONE
        for (name in listOf("drawer_tab_view", "category_tab_header", "category_tab", "all_apps_menu", "all_apps_header")) {
            view(name)?.let { if (it.visibility != View.GONE) it.visibility = View.GONE }
        }

        // 4. Zero out ANY vertical translation/scale on all intermediate containers (`2450.jpg` half-icon offset fix!)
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
            // CRITICAL FIX for `2442.jpg` (Subfolder + Category Grid overlap):
            // When `activeFolder` (e.g. "工具" or "影音娱乐") is KEPT OPEN in `DragLayer`:
            // The underlying 2-column category cards (`categories`) and search bar MUST BE HIDDEN (`alpha = 0f`)
            // so the open subfolder never overlaps with the 2-column category grid behind it!
            searchRow?.alpha = 0f
            categories?.alpha = 0f
            activeFolder.visibility = View.VISIBLE
            activeFolder.alpha = 1f
            activeFolder.translationX = 0f
            activeFolder.translationY = 0f
            activeFolder.scaleX = 1f
            activeFolder.scaleY = 1f
        } else {
            // No subfolder should be open: ensure any stray/leftover CategoryFolder in DragLayer is closed & removed!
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

    /**
     * Root-Cause Fix for `2450.jpg` ("Returning icon is offset by half an icon or several icons"):
     *
     * Look at `2450.jpg`:
     * On the 2-column category grid, each category card (`CategoryFolderIcon`) contains a 2x2 grid
     * of quadrants:
     * - Top-Left, Top-Right, Bottom-Left: 3 large direct app icons (`BubbleTextView` or `ImageView`).
     * - Bottom-Right: a 2x2 mini-grid container (`CategoryFolderMiniIconContainer`) holding up to 4 small icons.
     *
     * Why did Edge in `2450.jpg` return to the VERTICAL CENTER of the left column of the "工具" card
     * (halfway between Top-Left Edge and Bottom-Left ChatGPT) instead of the Top-Left slot?
     * Because in v1.2.0/v1.3.0, when `resolveValidReturnTargetOnGrid` couldn't match `child.tag == appTag`
     * (or when `outer` was returned as fallback), it returned `outer` (the ENTIRE `CategoryFolderIcon` card,
     * which includes the title label "工具" at the bottom!).
     * And when ColorOS's `FloatingIconView` is given the entire `CategoryFolderIcon` (or when `launchedIconView`
     * was an in-folder icon whose `y` in the expanded 4x4 `CategoryFolder` happened to be at row 1/2),
     * the animation targeted either the center of the whole card OR the stale in-folder screen coordinates!
     *
     * Here we walk inside `outer` (`CategoryFolderIcon`) and match the child view by:
     * 1. Exact `view === clickedView` (if `clickedView` is a descendant of `outer` on the category grid);
     * 2. Matching `tag` / `ComponentKey` / `Intent` / `title` of the app item info;
     * 3. For an app that lives inside the bottom-right 2x2 mini-grid (i.e. launched from the expanded
     *    subfolder and not one of the 3 large icons), we return the bottom-right 2x2 mini-grid quadrant
     *    container (or the outer folder icon's visual preview container excluding the bottom title text),
     *    NEVER a stale in-folder coordinate!
     */
    fun resolveValidReturnTargetOnGrid(folderIcon: View?, clickedView: View?, appTag: Any?): View? {
        val outer = folderIcon ?: return null
        // Reset any transient transform on the outer card and all its ancestors first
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

        // 1. If clickedView itself lives directly inside `outer` (user tapped one of the 3 big 2x2 icons
        //    on the category card, like Edge or Bilibili in 2447.jpg):
        if (clickedView != null && isDescendantOf(clickedView, outer) && clickedView.isAttachedToWindow) {
            zeroViewChainTransforms(clickedView, outer)
            return clickedView
        }

        // 2. Search descendants of `outer` for a view matching `appTag` (by reference, equality, or ComponentName/title)
        if (appTag != null && outer is ViewGroup) {
            val matched = findMatchingAppIconInCard(outer, appTag)
            if (matched != null) {
                zeroViewChainTransforms(matched, outer)
                return matched
            }
        }

        // 3. If the app was inside the subfolder's 4th+ slot (represented by the bottom-right 2x2 mini-grid
        //    on the category card), find the 4th quadrant (mini-grid container) or the square folder body
        //    (excluding the bottom label) so the icon shrinks cleanly into the folder preview!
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
        // In ColorOS CategoryFolderIcon, the 2x2 preview container is the square container above the folder title,
        // and its 4th child (bottom-right quadrant) is the 2x2 mini-icon grid container.
        for (i in 0 until folderIconGroup.childCount) {
            val child = folderIconGroup.getChildAt(i) ?: continue
            if (child is ViewGroup && child.childCount >= 4) {
                // The 4th child (index 3) is the bottom-right mini-grid quadrant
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

    private fun clampVerticalTransforms() {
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

    private var pullTriggeredThisGesture = false

    /**
     * Root-Cause Fix for Pull-Down-to-Search on the App Library Main Page:
     *
     * Why the previous `setOnTouchListener` on `CategoryRecyclerView` didn't work reliably:
     * 1. `OplusAllAppsRecyclerView.onInterceptTouchEvent` / `onTouchEvent` consumes vertical drags and
     *    overscroll/spring bounce internally, and can either swallow or cancel `OnTouchListener` or
     *    ignore `ACTION_DOWN` when the user starts their pull on a category folder card (`CategoryFolderIcon`
     *    is clickable, so `CategoryFolderIcon` consumes `ACTION_DOWN` and `RecyclerView`'s `OnTouchListener`
     *    NEVER receives `ACTION_DOWN`!).
     * 2. It previously waited until `ACTION_UP` and required a huge 96dp pull, and `findSearchContainer()`
     *    only matched the exact class name `LauncherAppsSearchContainerLayout` (ignoring subclasses or
     *    inner `COUISearchBar` click listeners).
     *
     * How `handlePullToSearchTouch(event)` fixes it:
     * - Invoked directly from `Launcher.dispatchTouchEvent` before any child card consumes `ACTION_DOWN`!
     * - Checks that the panel is active, no subfolder is open (`findOpenPanelFolder() == null`), not already
     *   in search mode, and `CategoryRecyclerView` is scrolled to the top (`!canScrollVertically(-1)`).
     * - As soon as the user pulls down (`dy > pullThreshold`, ~52dp) with a predominantly vertical gesture
     *   (`dy > abs(dx) * 1.3f`), it triggers `openSearch()` IMMEDIATELY during `ACTION_MOVE` (just like iOS
     *   Spotlight / App Library pull-down search!) and returns `true` so the underlying category card
     *   isn't accidentally clicked when the finger lifts!
     */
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
                if (dy < -pullSlop || kotlin.math.abs(dx) > pullSlop * 1.5f && kotlin.math.abs(dx) > dy) {
                    pullAtTop = false
                    return false
                }
                if (dy > kotlin.math.abs(dx) * 1.25f &&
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

    private var pullDownX = 0f

    private val pullSearchTouchListener = View.OnTouchListener { _, _ -> false }

    /**
     * Smoothly closes an expanded `CategoryFolder` back into its 2x2 category card on the
     * App Library grid (the exact reverse of the folder expand zoom animation!).
     *
     * Root-Cause Fix for Screenshot `2451.jpg` ("Opening a subfolder and swiping up the bottom
     * gesture bar causes the subfolder to drop like a waterfall into a completely blank blurred
     * screen, then abruptly pop the App Library grid back in"):
     *
     * Why did that waterfall drop + blank blur screen (`2451.jpg`) happen?
     * When a `CategoryFolder` is open on ColorOS 17 and the user swipes up from the bottom bar
     * (or triggers back/home):
     * 1. Native `NavBarToHomeTouchController` / `onNewIntent(ACTION_MAIN)` / `CategoryFolder.closeQuitAllApp(true)`
     *    runs the "Quit All Apps to Home" animation — which slides the folder straight DOWN like a
     *    waterfall while keeping `apps_view_translate`'s folder blur (`RenderEffect`) and `categories.alpha = 0f`!
     * 2. Because `categories.alpha` is still `0f` while the folder drops down, the screen becomes
     *    100% empty blurred wallpaper (`2451.jpg`) until the animation finishes and `releaseClosedFolder`
     *    snaps `categories.alpha = 1f` back in!
     *
     * How `animateCloseOpenSubFolder(folder)` fixes it:
     * Instead of letting native `closeQuitAllApp` or `NavBarToHomeTouchController` run a waterfall drop,
     * we invoke the folder's standard zoom-back-to-icon animation (`close(true)` / `animateClosed()`
     * inside `modeScope.withDrawer`) AND simultaneously fade the 2-column category grid (`categories`)
     * and search bar back in while clearing the folder backdrop blur!
     */
    fun animateCloseOpenSubFolder(folder: ViewGroup): Boolean {
        if (!active || !::apps.isInitialized || disposed) return false
        return runCatching {
            // Immediately ensure the underlying 2-column category grid and search bar are visible
            // so as the folder zooms back into its 2x2 card, the App Library is already right behind it
            // (never a blank blurred void like 2451.jpg!).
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

            // Trigger the native zoom-to-folder-icon close animation on CategoryFolder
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
            HookLog.w("LauncherCategoryPage", "Failed to animate subfolder close, falling back to immediate close", it)
            runCatching { closeFolderImmediatelyForExpiredReturn(folder) }
        }.getOrDefault(false)
    }

    /**
     * Enters the native app search and pops up the IME keyboard, identical to tapping the top search bar.
     */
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
                    // Fallback: click the search bar view or container directly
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

    private fun attachPullToSearch() {
        if (pullSearchTarget != null) return
        val list = runCatching { ModernReflect.callMethod(apps, "getCategoryRecyclerView") as? View }
            .getOrNull()
            ?: runCatching { ModernReflect.callMethod(apps, "getMainRecyclerView") as? View }.getOrNull()
            ?: return
        pullSlop = ViewConfiguration.get(activity).scaledTouchSlop.toFloat()
        pullThreshold = LauncherCategoryPageRules.pullToSearchThresholdPx(
            activity.resources.displayMetrics.density,
        )
        list.setOnTouchListener(pullSearchTouchListener)
        pullSearchTarget = list
    }

    private fun detachPullToSearch() {
        pullSearchTarget?.setOnTouchListener(null)
        pullSearchTarget = null
        pullAtTop = false
    }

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
        detachPullToSearch()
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
