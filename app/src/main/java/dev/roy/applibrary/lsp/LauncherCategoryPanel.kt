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
    private val viewCache = mutableMapOf<String, View?>()
    private val location = IntArray(2)
    private val drawerListeners = listeners().filter { ownsView(it, drawer) }
    private val panelListeners = mutableListOf<Any>()
    private val searchBackgroundBounds = Rect()
    private var topBlur: LauncherCategoryTopBlur? = null
    private var contentTop = 0
    private var statusTop = 0
    private var layoutDirty = true
    private var layingOut = false
    private var lockingSurface = false
    private var verticalParents = emptyList<ViewGroup>()
    private val dimensions = mutableMapOf<String, Int>()
    private val orderPrefs by lazy { activity.getSharedPreferences("onextbox_category_page", Activity.MODE_PRIVATE) }
    private var savedOrder: List<String>? = null
    private var orderChanged = false
    private var finishingFolders = false

    @Volatile
    var inAppReturnTransition = false

    @Volatile
    var overviewHidden = false
        private set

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

    private val layoutChangeListener = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
        if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
            layoutDirty = true
        }
    }

    private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
        if (active && !layingOut && !lockingSurface) {
            clampVerticalTransforms()
            if (layoutDirty && !inAppReturnTransition) {
                runCatching { applyLayout() }
                    .onFailure { HookLog.w("LauncherCategoryPage", "Category layout unavailable", it) }
            }
        }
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
            // Populate store BEFORE addView(apps) so search_container_all_apps.onAttachedToWindow()
            // initializes its search algorithm with all 150 apps already bound!
            snapshotHealthyDrawerApps()
            syncStore(drawerStore)
            ensureSearchAppsPopulated()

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
            syncStore(drawerStore)
            ModernReflect.callMethod(apps, "updateCategoryTabVisibility", true, false)
            ModernReflect.callMethod(apps, "switchToTab", 1)
            ensureCategories()
            applyLayout()
            apps.addOnLayoutChangeListener(layoutChangeListener)
            ViewCompat.setOnApplyWindowInsetsListener(apps) { _, windowInsets ->
                layoutDirty = true
                if (active && !inAppReturnTransition && !layingOut) {
                    runCatching { applyLayout() }
                }
                windowInsets
            }
            apps.viewTreeObserver.addOnPreDrawListener(preDrawListener)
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
            if (drawer.visibility != View.INVISIBLE) drawer.visibility = View.INVISIBLE
            if (apps.visibility != View.VISIBLE) apps.visibility = View.VISIBLE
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
        overviewHidden = false
        drawer.visibility = View.INVISIBLE
        apps.visibility = View.VISIBLE
        apps.alpha = 1f
        apps.translationY = 0f
        ensureCategories()
        runCatching { modeScope.withDrawer { ModernReflect.callMethod(controller, "initColorFilter", 0f) } }
        applyLayout()
        topBlur?.warmUpBlur()
    }

    /**
     * Root-Cause Fix for Log `14:31:25.280` (`NoSuchMethodException: CategoryFolder#isOpen/0`):
     * On ColorOS 17 (`PME110EX_17.0.1.200`), `CategoryFolder` does not declare a 0-arg `isOpen()`
     * method on its class; it uses `AbstractFloatingView.mIsOpen`.
     */
    private fun isCategoryFolderOpen(folder: ViewGroup): Boolean {
        if (folder.parent == null || folder.visibility != View.VISIBLE) return false
        return runCatching {
            ModernReflect.getObjectField(folder, "mIsOpen") as? Boolean
        }.getOrNull() ?: (folder.alpha > 0.05f)
    }

    fun findOpenPanelFolder(): ViewGroup? {
        if (!active || !::apps.isInitialized || disposed) return null
        val dragLayer = runCatching { ModernReflect.callMethod(activity, "getDragLayer") as? ViewGroup }.getOrNull()
            ?: return null
        for (i in 0 until dragLayer.childCount) {
            val child = dragLayer.getChildAt(i) as? ViewGroup ?: continue
            if (child.javaClass.name == "com.android.launcher3.allapps.categoryfolder.CategoryFolder" &&
                ownsFolder(child) && isCategoryFolderOpen(child)
            ) {
                return child
            }
        }
        return null
    }

    /**
     * Hides or reveals the App Library panel content during a live Recents (`Overview`) gesture
     * while keeping `panel.active == true`, `workspace` parked offscreen, and `DepthController`
     * wallpaper blur locked at 100%!
     */
    fun setOverviewHidden(hidden: Boolean, keepExpandedFolder: ViewGroup? = null) {
        if (!active || !::apps.isInitialized || disposed) return
        overviewHidden = hidden
        if (hidden) {
            // While dragging up into Recents or resting in Overview, hide open folders and panel cards
            // so RecentsView sits over a pure 100% blurred wallpaper with zero overlapping cards.
            findOpenPanelFolder()?.let { folder ->
                if (folder !== keepExpandedFolder) {
                    folder.visibility = View.INVISIBLE
                    folder.alpha = 0f
                }
            }
            apps.alpha = 0f
            apps.visibility = View.INVISIBLE
        } else {
            apps.visibility = View.VISIBLE
            apps.alpha = 1f
            keepExpandedFolder?.takeIf { it.parent != null }?.let { folder ->
                folder.visibility = View.VISIBLE
                folder.alpha = 1f
            }
            lockPanelSurfaceVisible(keepExpandedFolder = keepExpandedFolder)
        }
    }

    fun lockPanelSurfaceVisible(keepExpandedFolder: ViewGroup? = null) {
        if (!active || !::apps.isInitialized || disposed || lockingSurface) return
        lockingSurface = true
        try {
            if (ModernReflect.getObjectField(activity, "mAppsView") !== apps) {
                ModernReflect.setObjectField(activity, "mAppsView", apps)
            }
            if (ModernReflect.getObjectField(activity, "mAllAppsController") !== controller) {
                ModernReflect.setObjectField(activity, "mAllAppsController", controller)
            }
            runCatching { ModernReflect.setObjectField(controller, "mProgress", 0f) }

            if (drawer.visibility != View.INVISIBLE) drawer.visibility = View.INVISIBLE
            if (overviewHidden) {
                if (apps.alpha != 0f) apps.alpha = 0f
                if (apps.visibility != View.INVISIBLE) apps.visibility = View.INVISIBLE
                return
            }
            if (apps.visibility != View.VISIBLE) apps.visibility = View.VISIBLE
            if (apps.alpha != 1f) apps.alpha = 1f
            if (apps.translationX != 0f) apps.translationX = 0f
            if (apps.translationY != 0f) apps.translationY = 0f
            if (apps.scaleX != 1f) apps.scaleX = 1f
            if (apps.scaleY != 1f) apps.scaleY = 1f

            for (name in listOf("drawer_tab_view", "category_tab_header", "category_tab", "all_apps_menu", "all_apps_header")) {
                view(name)?.let { if (it.visibility != View.GONE) it.visibility = View.GONE }
            }

            clampVerticalTransforms()

            val activeFolder = (keepExpandedFolder ?: findOpenPanelFolder())?.takeIf { it.parent != null }
            val categories = categoryRecycler()

            if (activeFolder != null) {
                if (activeFolder.visibility != View.VISIBLE) activeFolder.visibility = View.VISIBLE
                if (activeFolder.alpha != 1f) activeFolder.alpha = 1f
            } else if (!isSearching()) {
                for (parent in verticalParents) {
                    if (parent.visibility != View.VISIBLE) parent.visibility = View.VISIBLE
                    if (parent.alpha != 1f) parent.alpha = 1f
                }
                view("search_container_all_apps")?.apply {
                    if (visibility != View.VISIBLE) visibility = View.VISIBLE
                    if (alpha != 1f) alpha = 1f
                }
                if (categories != null) {
                    if (categories.visibility != View.VISIBLE) categories.visibility = View.VISIBLE
                    if (categories.alpha != 1f) categories.alpha = 1f
                }
            }
            topBlur?.warmUpBlur()
        } finally {
            lockingSurface = false
        }
    }

    fun onFolderStartClose(folder: ViewGroup) {
        if (!active || !::apps.isInitialized || disposed) return
        for (parent in verticalParents) {
            if (parent.visibility != View.VISIBLE) parent.visibility = View.VISIBLE
            if (parent.translationY != 0f) parent.translationY = 0f
        }
        val categories = categoryRecycler()
        if (categories != null && categories.visibility != View.VISIBLE) {
            categories.visibility = View.VISIBLE
        }
    }

    fun deactivate() {
        if (!active) return
        inAppReturnTransition = false
        overviewHidden = false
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
        drawer.visibility = View.INVISIBLE
        remapHandlers(ModernReflect.getObjectField(manager, "mStateHandlers"))
        runCatching { ModernReflect.callMethod(manager, "setRestState", ModernReflect.callMethod(manager, "getState")) }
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
        val categories = categoryRecycler()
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
            if (p.visibility != View.VISIBLE) p.visibility = View.VISIBLE
            if (p.alpha != 1f) p.alpha = 1f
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
            if (cur.visibility != View.VISIBLE) cur.visibility = View.VISIBLE
            if (cur.alpha != 1f) cur.alpha = 1f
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
        val categories = categoryRecycler()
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
            prepareIconReturn(null)
        } finally {
            finishingFolders = false
        }
    }

    fun animateCloseOpenSubFolder(folder: ViewGroup): Boolean {
        if (!active || !::apps.isInitialized || disposed || finishingFolders) return false
        return runCatching {
            onFolderStartClose(folder)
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
        val dragLayer = runCatching { ModernReflect.callMethod(activity, "getDragLayer") as? ViewGroup }.getOrNull() ?: return
        val folders = (0 until dragLayer.childCount).map { dragLayer.getChildAt(it) }
            .filterIsInstance<ViewGroup>().filter {
                it.javaClass.name == "com.android.launcher3.allapps.categoryfolder.CategoryFolder" && ownsFolder(it) &&
                    (force || !isCategoryFolderOpen(it))
            }
        finishingFolders = true
        try {
            modeScope.withDrawer {
                for (folder in folders) {
                    val nodes = folderAnimationNodes(folder)
                    runCatching { ModernReflect.callMethod(folder, "resetFolderAnimator") }
                    if (folder.parent != null) runCatching { ModernReflect.callMethod(folder, "close", false) }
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
                val desired = if (active) controller else drawerController
                if (handler !== desired) {
                    java.lang.reflect.Array.set(handlers, index, desired)
                }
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
            if (!LauncherCategoryPageRules.sameAppSnapshot(sourceApps, targetApps, flags, targetFlags)) {
                modeScope.withDrawer { ModernReflect.callMethod(store, "setApps", sourceApps, 0, count, flags) }
            }
            ensureSearchAppsPopulated()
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

    /**
     * Root-Cause Fix for Log `16:32:57 ~ 16:33:15` (`Category search results: matches=0`):
     * Ensures `apps.getApps()` (`mAh[0].mApps`), `mAh[SEARCH].mApps`, and `search_container_all_apps`'s
     * internal `mApps` list are always populated inside `modeScope.withDrawer` whenever `syncStore`,
     * `ensureCategories`, or `onSearchBarClick` runs.
     */
    fun ensureSearchAppsPopulated() {
        if (!::apps.isInitialized || !::store.isInitialized || disposed) return
        val installedCount = storeFullApps(store).size
        if (installedCount == 0) return
        runCatching {
            val candidateLists = LinkedHashSet<Any>()
            runCatching { ModernReflect.callMethod(apps, "getApps") }.getOrNull()?.let { candidateLists.add(it) }
            runCatching { ModernReflect.callMethod(apps, "getSearchResultList") }.getOrNull()?.let { candidateLists.add(it) }
            runCatching { ModernReflect.getObjectField(apps, "mAllAppsList") }.getOrNull()?.let { candidateLists.add(it) }
            val holders = runCatching { ModernReflect.getObjectField(apps, "mAh") as? Array<*> }.getOrNull()
            if (holders != null) {
                for (holder in holders) {
                    if (holder == null) continue
                    runCatching { ModernReflect.getObjectField(holder, "mApps") }.getOrNull()?.let { candidateLists.add(it) }
                }
            }
            findSearchContainer()?.let { searchContainer ->
                runCatching { ModernReflect.getObjectField(searchContainer, "mApps") }.getOrNull()?.let { candidateLists.add(it) }
            }
            for (listObj in candidateLists) {
                val currentApps = runCatching { ModernReflect.callMethod(listObj, "getApps") as? List<*> }.getOrNull()
                if (currentApps == null || currentApps.isEmpty()) {
                    modeScope.withDrawer {
                        runCatching { ModernReflect.callMethod(listObj, "onAppsUpdated") }
                    }
                }
            }
        }
    }

    fun ensureCategories() {
        if (!::store.isInitialized || disposed) return
        val installed = storeFullApps(store)
        if (installed.isEmpty()) return

        val list = requireNotNull(ModernReflect.callMethod(apps, "getAppsForCategory"))
        val items = ModernReflect.callMethod(list, "getCategoryAdapterItems") as List<*>
        if (items.isEmpty()) {
            ModernReflect.callMethod(list, "invalidateCategoryDataFingerprint")
            ModernReflect.setObjectField(list, "isNeedAnimation", false)
            modeScope.withDrawer { ModernReflect.callMethod(list, "onAppsUpdated") }
        }
        ensureSearchAppsPopulated()
    }

    fun applyLayout() {
        if (!::apps.isInitialized || disposed || layingOut) return
        layingOut = true
        try {
            applyFullLayout()
            layoutDirty = false
        } finally { layingOut = false }
    }

    fun prepareHorizontalEntry() {
        modeScope.withDrawer { ModernReflect.callMethod(controller, "initColorFilter", 0f) }
        applyLayout()
        topBlur?.warmUpBlur()
    }

    fun clampVerticalTransforms() {
        for (parent in verticalParents) {
            if (parent.translationY != 0f) parent.translationY = 0f
            if (parent.scaleX != 1f) parent.scaleX = 1f
            if (parent.scaleY != 1f) parent.scaleY = 1f
        }
        view("search_container_all_apps")?.let { if (it.translationY != 0f) it.translationY = 0f }
    }

    private fun resolveColorCircleDiameter(): Int {
        val density = apps.resources.displayMetrics.density
        val colorCircle = view("color_filter_container_view")
        return maxOf(
            colorCircle?.width ?: 0,
            colorCircle?.measuredWidth ?: 0,
            colorCircle?.layoutParams?.width ?: 0,
            dimension("all_apps_search_content_height"),
            view("drawer_search_container_bg")?.measuredHeight ?: 0,
            (40f * density).toInt(),
        )
    }

    /**
     * Returns the effective width available for the search bar box inside `search_container_all_apps`
     * when the circular color-wheel button (`color_filter_container_view`) is present on the right.
     * IMPORTANT: Never gate on `colorCircle.alpha > 0.05f` or `colorCircle.visibility == VISIBLE`,
     * because `applyLayout()` and `COUISearchBar.onLayout` run during `prepare()` BEFORE `initColorFilter(0f)`
     * sets `colorCircle.alpha = 1f`!
     */
    fun effectiveSearchBoxWidth(searchRow: View): Int {
        val fullWidth = searchRow.layoutParams?.width?.takeIf { it > 0 } ?: searchRow.width
        if (fullWidth <= 0 || isSearching()) return fullWidth
        val colorCircle = view("color_filter_container_view") ?: return fullWidth
        val density = apps.resources.displayMetrics.density
        val circleW = resolveColorCircleDiameter()
        val gapPx = (14f * density).toInt()
        return (fullWidth - circleW - gapPx).coerceAtLeast((120f * density).toInt())
    }

    private fun separateSearchBarAndColorCircle(searchRow: View, rowWidth: Int) {
        if (rowWidth <= 0 || isSearching()) return
        val colorCircle = view("color_filter_container_view") ?: return
        val density = apps.resources.displayMetrics.density
        val circleW = resolveColorCircleDiameter()
        val gapPx = (14f * density).toInt()
        val reservedRight = circleW + gapPx
        val maxSearchRight = (rowWidth - reservedRight).coerceAtLeast((120f * density).toInt())

        val searchBar = findCouiSearchBar(searchRow)
        if (searchBar != null) {
            val lp = searchBar.layoutParams as? ViewGroup.MarginLayoutParams
            if (lp != null) {
                val startMargin = lp.marginStart.coerceAtLeast(lp.leftMargin).coerceAtLeast(0)
                val targetWidth = (maxSearchRight - startMargin).coerceAtLeast((100f * density).toInt())
                if (lp.width != targetWidth || lp.marginEnd != reservedRight || lp.rightMargin != reservedRight) {
                    lp.width = targetWidth
                    lp.marginEnd = reservedRight
                    lp.rightMargin = reservedRight
                    searchBar.layoutParams = lp
                }
            }
            if (searchBar.right > maxSearchRight && searchBar.left < maxSearchRight) {
                searchBar.layout(searchBar.left, searchBar.top, maxSearchRight, searchBar.bottom)
            }
            runCatching {
                val rect = ModernReflect.getObjectField(searchBar, "mBackgroundRect") as? Rect
                if (rect != null && !rect.isEmpty) {
                    searchBackgroundBounds.setEmpty()
                    syncSearchBackground(searchBar, rect)
                }
            }
        }
        val bg = view("drawer_search_container_bg")
        if (bg != null) {
            val bgLp = bg.layoutParams as? ViewGroup.MarginLayoutParams
            if (bgLp != null) {
                val startMargin = bgLp.marginStart.coerceAtLeast(bgLp.leftMargin).coerceAtLeast(0)
                val targetWidth = (maxSearchRight - startMargin).coerceAtLeast((100f * density).toInt())
                if (bgLp.width != targetWidth || bgLp.marginEnd != reservedRight || bgLp.rightMargin != reservedRight) {
                    bgLp.width = targetWidth
                    bgLp.marginEnd = reservedRight
                    bgLp.rightMargin = reservedRight
                    bg.layoutParams = bgLp
                }
            }
            if (bg.right > maxSearchRight && bg.left < maxSearchRight) {
                bg.layout(bg.left, bg.top, maxSearchRight, bg.bottom)
                bg.invalidateOutline()
                bg.invalidate()
            }
        }
    }

    private fun findCouiSearchBar(root: View): View? {
        if (root.javaClass.name == "com.coui.appcompat.searchview.COUISearchBar") return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val child = root.getChildAt(i) ?: continue
                findCouiSearchBar(child)?.let { return it }
            }
        }
        return null
    }

    private fun applyFullLayout() {
        resetVerticalPadding(apps)
        apps.clipChildren = true
        for (parent in verticalParents) {
            resetVerticalPadding(parent)
            if (active) {
                if (parent.translationY != 0f) parent.translationY = 0f
                if (parent.scaleX != 1f) parent.scaleX = 1f
                if (parent.scaleY != 1f) parent.scaleY = 1f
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
            searchBackgroundBounds.setEmpty()
        }
        if (rowWidth > 0) {
            separateSearchBarAndColorCircle(search, rowWidth)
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
            categoryRecycler(),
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
        val list = categoryRecycler() ?: return false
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
                pullAtTop = list.visibility == View.VISIBLE && list.alpha > 0.5f &&
                    !list.canScrollVertically(-1) && !isSearching() && findOpenPanelFolder() == null &&
                    event.rawY > contentTop
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!pullAtTop) return pullTriggeredThisGesture
                if (pullTriggeredThisGesture) return true
                val index = event.findPointerIndex(pullPointer)
                if (index < 0) return false
                val dy = event.rawY - pullDownY
                val dx = event.rawX - pullDownX
                if (dy < -pullSlop || abs(dx) > pullSlop * 1.5f && abs(dx) > dy || list.canScrollVertically(-1)) {
                    pullAtTop = false
                    return false
                }
                if (dy > abs(dx) * 1.35f &&
                    LauncherCategoryPageRules.shouldOpenPullSearch(dy.toInt(), pullThreshold)
                ) {
                    pullTriggeredThisGesture = true
                    pullAtTop = false
                    cancelChildTouches()
                    openSearch()
                    return true
                }
                return false
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasTriggered = pullTriggeredThisGesture
                pullAtTop = false
                pullTriggeredThisGesture = false
                return wasTriggered
            }
        }
        return false
    }

    fun openSearch(): Boolean {
        if (!::apps.isInitialized || disposed || !active) return false
        if (isSearching()) return false
        ensureSearchAppsPopulated()
        val container = findSearchContainer() ?: return false
        return runCatching {
            modeScope.withDrawer {
                ModernReflect.callMethod(container, "onSearchBarClick")
            }
            true
        }.onFailure {
            HookLog.w("LauncherCategoryPage", "Category pull-to-search unavailable", it)
        }.getOrDefault(false)
    }

    private fun findSearchContainer(): View? {
        val row = view("search_container_all_apps")
        if (row != null && row.javaClass.name ==
            "com.android.launcher3.allapps.search.LauncherAppsSearchContainerLayout"
        ) return row
        var current = runCatching { ModernReflect.callMethod(apps, "getSearchView") as? View }.getOrNull()
        while (current != null) {
            if (current.javaClass.name ==
                "com.android.launcher3.allapps.search.LauncherAppsSearchContainerLayout"
            ) return current
            current = current.parent as? View
        }
        return row
    }

    fun isSearching(): Boolean =
        runCatching { ::apps.isInitialized && !disposed && ModernReflect.callMethod(apps, "hasEnterSearchMode") == true }.getOrDefault(false)

    private var cachedCategoryRecycler: ViewGroup? = null

    private fun categoryRecycler(): ViewGroup? {
        if (!::apps.isInitialized) return null
        cachedCategoryRecycler?.let { if (it.parent != null) return it }
        val resolved = runCatching { ModernReflect.callMethod(apps, "getCategoryRecyclerView") as? ViewGroup }.getOrNull()
        if (resolved != null) cachedCategoryRecycler = resolved
        return resolved
    }

    /**
     * Root-Cause Fix for "搜索框和色彩圆是重叠到一起了":
     * Physically separates both the `COUISearchBar` view bounds AND the `drawer_search_container_bg`
     * capsule bounds from `color_filter_container_view` with a strict `12dp` gap.
     */
    fun syncSearchBackground(searchBar: View, bounds: Rect) {
        if (!::apps.isInitialized || disposed || bounds.isEmpty) return
        val background = view("drawer_search_container_bg") ?: return
        val searchRow = view("search_container_all_apps")
        val colorCircle = view("color_filter_container_view")
        val density = apps.resources.displayMetrics.density
        val gapPx = (14f * density).toInt()

        val separatedBounds = Rect(bounds)
        if (colorCircle != null && !isSearching()) {
            val rowW = searchRow?.layoutParams?.width?.takeIf { it > 0 }
                ?: searchRow?.width?.takeIf { it > 0 }
                ?: LauncherCategoryPageRules.searchRowWidth(apps.width, dimension("category_folder_padding_start")).takeIf { it > 0 }
                ?: separatedBounds.right
            val circleW = resolveColorCircleDiameter()
            val circleLeft = if (colorCircle.left > 0 && colorCircle.left < rowW) {
                minOf(colorCircle.left, rowW - circleW)
            } else {
                (rowW - circleW)
            }
            val maxRight = LauncherCategoryPageRules.searchBoxSeparatedRight(rowW, circleLeft, circleW, gapPx)
            if (maxRight > separatedBounds.left + (80f * density).toInt()) {
                if (separatedBounds.right > maxRight) {
                    separatedBounds.right = maxRight
                }
                if (searchBar.right > maxRight && searchBar.left < maxRight) {
                    searchBar.layout(searchBar.left, searchBar.top, maxRight, searchBar.bottom)
                }
            }
        }

        if (searchBackgroundBounds == separatedBounds) return
        searchBackgroundBounds.set(separatedBounds)
        bounds.set(separatedBounds)
        runCatching { (ModernReflect.getObjectField(searchBar, "mBackgroundRect") as? Rect)?.set(separatedBounds) }
        if (background.left != separatedBounds.left || background.top != separatedBounds.top ||
            background.right != separatedBounds.right || background.bottom != separatedBounds.bottom
        ) {
            background.layout(separatedBounds.left, separatedBounds.top, separatedBounds.right, separatedBounds.bottom)
        }
        background.invalidateOutline()
        background.invalidate()
    }

    fun prepareIconReturn(folder: ViewGroup? = null) {
        overviewHidden = false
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
        viewCache.clear()
        cachedCategoryRecycler = null
        if (::apps.isInitialized) {
            apps.removeOnLayoutChangeListener(layoutChangeListener)
            ViewCompat.setOnApplyWindowInsetsListener(apps, null)
            if (apps.viewTreeObserver.isAlive) {
                apps.viewTreeObserver.removeOnPreDrawListener(preDrawListener)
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
        if (!::apps.isInitialized) return null
        if (viewCache.containsKey(name)) return viewCache[name]
        val id = resourceId(name)
        val found = if (id == 0) null else apps.findViewById<View>(id)
        if (found != null) viewCache[name] = found
        return found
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
