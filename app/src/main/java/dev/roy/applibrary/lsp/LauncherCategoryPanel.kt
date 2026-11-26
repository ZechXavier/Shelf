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

// Owns the standalone category view and adapts it to the host launcher.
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
    private val storeRefreshQueued = java.util.concurrent.atomic.AtomicBoolean()
    private val modelRevisions = ShelfModelRevisions()
    private var colorInitialized = false
    private var layoutPrepared = false
    private var modelPrepared = false
    private var edgeInProgress = false
    private var lastWarmRetry = 0L
    val readyForEntry: Boolean get() = !disposed && layoutPrepared && modelPrepared &&
        apps.isAttachedToWindow && apps.isLaidOut && !apps.isLayoutRequested

    fun retryWarmupIfNeeded() {
        val now = android.os.SystemClock.uptimeMillis()
        if (disposed || readyForEntry || now - lastWarmRetry < 400L) return
        lastWarmRetry = now
        requestLayoutReconcile()
        queueModelWork()
    }
    private var drawerVisibility = View.INVISIBLE
    private var drawerAlpha = 1f
    private var navigationColor = 0
    private var navigationDividerColor = 0
    private var navigationContrast = false
    private val resourceIds = mutableMapOf<String, Int>()
    private var drawerListeners = emptyList<Any>()
    private val panelListeners = mutableListOf<Any>()
    private val searchBackgroundBounds = Rect()
    private var contentTop = 0
    private var layoutCorrectionPending = false
    private var layoutPosted = false
    private var layingOut = false
    private val layoutBudget = ShelfLayoutBudget<LayoutInputs>()

    private data class LayoutInputs(
        val width: Int, val height: Int, val status: Int, val navigation: Int, val ime: Int,
        val rootTop: Int, val searchHeight: Int, val searchParentTop: Int,
        val categories: View?, val categoryTop: Int, val searchResults: View?, val colors: View?,
        val layoutTargets: List<Pair<View, Int>>,
    )
    private var verticalParents = emptyList<ViewGroup>()
    private val dimensions = mutableMapOf<String, Int>()
    private val orderPrefs by lazy { activity.getSharedPreferences("onextbox_category_page", Activity.MODE_PRIVATE) }
    private var savedOrder: List<String>? = null
    private var orderChanged = false
    private var finishingFolders = false
    private var immediateClose: ViewGroup? = null
    private var completedImmediateClose = false
    private var zoomClosing: ViewGroup? = null
    private var folderVisibilityLease: FolderVisibilityLease? = null
    private var releasing = false

    private class FolderVisibilityLease(val folder: ViewGroup, val originalOpacity: List<Pair<View, Float>>)
    private val folderDetachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) {
            if (folderVisibilityLease?.folder === v) releaseHiddenFolder(force = true)
        }
    }
    private var zoomGeneration = 0L
    private var invokingZoomClose: ViewGroup? = null
    fun isInvokingZoomClose(folder: ViewGroup): Boolean = invokingZoomClose === folder

    @Volatile
    var inAppReturnTransition = false

    private val pullGesture = ShelfVerticalGesture()
    private var pullList: View? = null
    private val touchSlop by lazy { ViewConfiguration.get(activity).scaledTouchSlop.toFloat() }
    private val pullThreshold by lazy { LauncherCategoryPageRules.pullToSearchThresholdPx(activity.resources.displayMetrics.density).toFloat() }
    val ownsPullGesture: Boolean get() = pullGesture.claimed
    fun finishPullGesture(): Boolean {
        pullList = null
        return pullGesture.end()
    }
    private val bubbleClass = ModernReflect.findClass("com.android.launcher3.BubbleTextView", drawer.javaClass.classLoader)

    // Global layout runs only on traversal changes. No per-draw observer in the Launcher.
    private val globalLayoutListener = ViewTreeObserver.OnGlobalLayoutListener {
        if (!layoutPrepared || active && canRunStructuralWork()) requestLayoutReconcile()
    }
    private val reconcileLayout = Runnable {
        layoutPosted = false
        if ((active || !layoutPrepared) && canRunStructuralWork() && !disposed) {
            val correction = layoutCorrectionPending
            layoutCorrectionPending = false
            runCatching { applyLayout(correction) }
                .onFailure { HookLog.w("LauncherCategoryPage", "Category layout unavailable", it) }
        }
    }

    fun requestLayoutReconcile(correction: Boolean = false) {
        if (disposed || !::apps.isInitialized || !active && layoutPrepared) return
        if (correction) layoutCorrectionPending = true
        if (layoutPosted || !canRunStructuralWork()) return
        layoutPosted = true
        apps.postOnAnimation(reconcileLayout)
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
            // This candidate leaves the wallpaper and folder backdrop to ColorOS; no overlay blur.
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
            modeScope.withDrawer {
                ModernReflect.callMethod(apps, "updateCategoryTabVisibility", true, false)
                ModernReflect.callMethod(apps, "switchToTab", 1)
            }
            panelListeners.addAll(listeners().filter { listener -> before.none { it === listener } })
            panelListeners.forEach { listeners().remove(it) }
            apps.viewTreeObserver.addOnGlobalLayoutListener(globalLayoutListener)
            queueModelWork()
            requestLayoutReconcile()
        } catch (error: Throwable) {
            runCatching { panelListeners.addAll(listeners().filter { listener -> before.none { it === listener } && panelListeners.none { it === listener } }) }
            runCatching { dispose() }
            throw error
        } finally {
            creating.remove()
        }
    }

    fun debugSnapshot(session: Long, transaction: Long) {
        if (!ShelfDebugCapture.isRecording() || !::apps.isInitialized) return
        val recycler = categoryRecycler()
        val visible = (if (apps.isShown && apps.alpha > 0f) 1 else 0) or
            (if (drawer.isShown && drawer.alpha > 0f) 2 else 0) or
            (if (recycler?.isShown == true && recycler.alpha > 0f) 4 else 0) or
            (if (findOpenPanelFolder() != null) 8 else 0) or (if (isSearching()) 16 else 0) or
            (if (zoomClosing != null) 32 else 0)
        ShelfDebugCapture.record(ShelfDebugJournal.Event.SURFACE_SNAPSHOT, session, transaction,
            apps.translationX.toLong(), apps.translationY.toLong(), visible)
    }

    fun activate() {
        if (active) return
        check(readyForEntry) { "Shelf content is not prepared" }
        drawerVisibility = drawer.visibility
        drawerAlpha = drawer.alpha
        active = true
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
        drawerListeners = listeners().filter { ownsView(it, drawer) }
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
    }

    /**
     * Finds any currently attached & open `CategoryFolder` belonging to this panel in `DragLayer`.
     */
    fun findOpenPanelFolder(): ViewGroup? {
        if (!active || !::apps.isInitialized || disposed) return null
        zoomClosing?.takeIf { it.isAttachedToWindow }?.let { return it }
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

    // Run once when preparing a tracked return; never from a drawing/animation callback loop.
    fun prepareNativeBackdrop() {
        if (!active || disposed) return
        runCatching { modeScope.withDrawer { ModernReflect.callMethod(controller, "setProgress", 0f) } }
            .onFailure { HookLog.w("LauncherCategoryPage", "Native backdrop preparation unavailable", it) }
    }

    fun hideNativeDrawer() {
        if (!active) return
        if (drawer.visibility != View.INVISIBLE) drawer.visibility = View.INVISIBLE
        if (drawer.alpha != 0f) drawer.alpha = 0f
    }

    /** Preserve Shelf root ownership only. Folder and recycler child transforms belong to OEM. */
    fun lockPanelSurfaceVisible(keepExpandedFolder: ViewGroup? = null) {
        if (!active || disposed) return
        hideNativeDrawer()
        if (apps.visibility != View.VISIBLE) apps.visibility = View.VISIBLE
        if (apps.alpha != 1f) apps.alpha = 1f
        if (apps.translationX != 0f) apps.translationX = 0f
        if (apps.translationY != 0f) apps.translationY = 0f
        if (apps.scaleX != 1f) apps.scaleX = 1f
        if (apps.scaleY != 1f) apps.scaleY = 1f
        if (keepExpandedFolder == null || zoomClosing != null || isSearching()) return
        if (folderVisibilityLease?.folder === keepExpandedFolder) return
        releaseHiddenFolder(force = true)
        val opacity = listOfNotNull(view("search_container_all_apps"), categoryRecycler())
            .filter { it.alpha > 0f }.map { it to it.alpha }
        folderVisibilityLease = FolderVisibilityLease(keepExpandedFolder, opacity)
        keepExpandedFolder.addOnAttachStateChangeListener(folderDetachListener)
        opacity.forEach { (view, _) -> view.alpha = 0f }
    }

    private fun releaseHiddenFolder(force: Boolean = false) {
        val lease = folderVisibilityLease ?: return
        if (!force && lease.folder.isAttachedToWindow) return
        folderVisibilityLease = null
        lease.folder.removeOnAttachStateChangeListener(folderDetachListener)
        lease.originalOpacity.forEach { (view, alpha) -> if (view.alpha == 0f) view.alpha = alpha }
    }

    fun reconcileOwner() {
        if (!active || disposed) return
        if (ModernReflect.getObjectField(activity, "mAppsView") !== apps)
            ModernReflect.setObjectField(activity, "mAppsView", apps)
        if (ModernReflect.getObjectField(activity, "mAllAppsController") !== controller)
            ModernReflect.setObjectField(activity, "mAllAppsController", controller)
        remapHandlers(ModernReflect.getObjectField(manager, "mStateHandlers"))
        releaseHiddenFolder()
        lockPanelSurfaceVisible()
    }

    fun deactivate() {
        if (!active || releasing) return
        releasing = true
        try { deactivateOnce() } finally { releasing = false }
    }

    private fun deactivateOnce() {
        val cleanup = listOf<() -> Unit>(
            { finishClosingFolders(force = true) },
            { ModernReflect.setObjectField(activity, "mAppsView", drawer) },
            { ModernReflect.setObjectField(activity, "mAllAppsController", drawerController) },
            { activity.window.navigationBarColor = navigationColor },
            { activity.window.navigationBarDividerColor = navigationDividerColor },
            { activity.window.isNavigationBarContrastEnforced = navigationContrast },
            {
                val added = listeners().filter { ownsView(it, apps) && panelListeners.none { captured -> captured === it } }
                panelListeners.addAll(added)
                panelListeners.forEach { listeners().remove(it) }
            },
            { drawerListeners.forEach { if (listeners().none { listener -> listener === it }) listeners().add(it) } },
            { remapHandlers(ModernReflect.getObjectField(manager, "mStateHandlers")) },
        )
        for ((index, restore) in cleanup.withIndex()) {
            if (index == 1) active = false // closeComplete must still see the active owner above.
            runCatching(restore).onFailure { HookLog.w("LauncherCategoryPage", "Panel release step $index failed", it) }
        }
        inAppReturnTransition = false
        releaseHiddenFolder(force = true)
        apps.removeCallbacks(reconcileLayout)
        layoutPosted = false
        layoutCorrectionPending = false
        finishPullGesture()
        apps.visibility = View.INVISIBLE
        apps.translationX = 0f
        apps.translationY = 0f
        drawer.alpha = drawerAlpha
        drawer.visibility = drawerVisibility
    }

    fun ownsFolder(folder: ViewGroup): Boolean {
        if (!active) return false
        if (folderVisibilityLease?.folder === folder || zoomClosing === folder) return true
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

    // A View instance can be recycled. Require its current binding to match the launch key.
    data class AppKey(val component: android.content.ComponentName, val user: android.os.UserHandle, val shortcut: String?)

    data class AppIdentity(val originalTag: Any, val key: AppKey?)

    fun appIdentity(tag: Any?): AppIdentity? = tag?.let { AppIdentity(it, appKey(it)) }

    private fun appKey(tag: Any?): AppKey? {
        if (tag == null) return null
        return runCatching {
            val component = ModernReflect.callMethod(tag, "getTargetComponent") as? android.content.ComponentName
                ?: return@runCatching null
            val user = ModernReflect.getObjectField(tag, "user") as? android.os.UserHandle ?: return@runCatching null
            val itemType = ModernReflect.getObjectField(tag, "itemType") as? Int ?: return@runCatching null
            val shortcut = if (itemType == 6) {
                ModernReflect.callMethod(tag, "getDeepShortcutId") as? String ?: return@runCatching null
            } else null
            AppKey(component, user, shortcut)
        }.getOrNull()
    }

    fun isValidAppTarget(view: View, identity: AppIdentity?): Boolean {
        if (identity == null || !view.isAttachedToWindow || !view.isLaidOut || view.isLayoutRequested ||
            view.windowToken != apps.windowToken || view.width <= 0 || view.height <= 0 || !view.isShown ||
            !view.getGlobalVisibleRect(Rect())) return false
        val bound = view.tag ?: return false
        if (identity.key?.let { it != appKey(bound) } ?: (identity.originalTag !== bound)) return false
        return generateSequence(view) { it.parent as? View }.all { it.alpha > 0f }
    }

    fun resolveBoundGridTarget(card: View?, identity: AppIdentity?): View? {
        if (card !is ViewGroup || generateSequence<View>(card) { it.parent as? View }.none { it === apps }) return null
        fun find(group: ViewGroup): View? {
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i)
                if (isValidAppTarget(child, identity)) return child
                if (child is ViewGroup) find(child)?.let { return it }
            }
            return null
        }
        return find(card)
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
        if (immediateClose === folder) {
            if (completedImmediateClose) return
            completedImmediateClose = true
        }
        if (zoomClosing === folder) zoomClosing = null
        (folder.parent as? ViewGroup)?.removeView(folder)
        if (folderVisibilityLease?.folder === folder) releaseHiddenFolder(force = true)
        // A late callback must not reset the backdrop or preview nodes of a newly opened folder.
        if (findOpenPanelFolder()?.let { it !== folder } == true) return
        for (node in nodes) {
            runCatching { ModernReflect.callMethod(node, "setMultiNodeEnable", false, false, false) }
            runCatching { ModernReflect.callMethod(node, "setOriginFancyDrawable", null) }
            node.visibility = View.VISIBLE
            node.alpha = 1f
            node.translationX = 0f
            node.translationY = 0f
            node.scaleX = 1f
            node.scaleY = 1f
        }
        val background = runCatching { ModernReflect.getObjectField(apps, "mBackgroundAnimationManager") }.getOrNull()
        if (background != null) {
            for (method in listOf("resetFolderAnimState", "cancelFolderCloseSearchRelatedAnimAndResetToClosedState")) {
                runCatching { ModernReflect.callMethod(background, method) }
                    .onFailure { HookLog.w("LauncherCategoryPage", "Folder backdrop cleanup failed: $method", it) }
            }
            runCatching { ModernReflect.setObjectField(background, "mBlur", 0f) }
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
        val categories = runCatching { ModernReflect.callMethod(apps, "getCategoryRecyclerView") as? ViewGroup }.getOrNull()
        if (categories != null) {
            categories.visibility = View.VISIBLE
            categories.alpha = 1f
            categories.translationY = 0f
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
        requestLayoutReconcile()
    }

    fun closeFolderImmediatelyForExpiredReturn(folder: ViewGroup) {
        if (!active || immediateClose != null) return
        immediateClose = folder
        completedImmediateClose = false
        try {
            modeScope.withDrawer {
                val nodes = runCatching { folderAnimationNodes(folder) }.getOrDefault(emptyList())
                runCatching { ModernReflect.callMethod(folder, "resetFolderAnimator") }
                if (folder.parent != null) runCatching { ModernReflect.callMethod(folder, "close", false) }
                // Some launcher versions fire closeComplete synchronously. Do not replay cleanup.
                releaseClosedFolder(folder, nodes)
            }
        } finally {
            immediateClose = null
            completedImmediateClose = false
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
        try { folders.forEach(::closeFolderImmediatelyForExpiredReturn) }
        finally { finishingFolders = false }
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

    private fun canRunStructuralWork(): Boolean = !edgeInProgress && !inAppReturnTransition

    fun setEdgeInProgress(value: Boolean) {
        edgeInProgress = value
        if (!value) {
            requestLayoutReconcile()
            queueModelWork()
        }
    }

    fun onStoreChanged(source: Any) {
        if (source !== drawerStore) return
        modelRevisions.invalidate()
        queueModelWork()
    }

    // OEM model notifications may arrive off-main or while hidden. Keep the revision, not an
    // adapter callback. At most one idle batch binds the latest snapshot when the surface is stable.
    private fun queueModelWork() {
        if (!::apps.isInitialized || !storeRefreshQueued.compareAndSet(false, true)) return
        if (!apps.post {
                if (disposed || !canRunStructuralWork()) {
                    storeRefreshQueued.set(false)
                    return@post
                }
                android.os.Looper.myQueue().addIdleHandler {
                    storeRefreshQueued.set(false)
                    if (!disposed && canRunStructuralWork()) {
                        val wanted = modelRevisions.next(safeToBind = true)
                        if (wanted != null) runCatching {
                            shelfTrace("Shelf.bindModelIdle") {
                                if (syncStore()) {
                                    modelPrepared = ensureCategories()
                                    if (modelPrepared) {
                                        modelRevisions.applied(wanted)
                                        ShelfDebugCapture.record(ShelfDebugJournal.Event.MODEL_BOUND, value = wanted)
                                    }
                                }
                            }
                        }.onFailure { HookLog.w("LauncherCategoryPage", "Shelf model preparation failed", it) }
                        if (active && !colorInitialized) runCatching {
                            shelfTrace("Shelf.colorInitIdle") {
                                modeScope.withDrawer { ModernReflect.callMethod(controller, "initColorFilter", 0f) }
                            }
                            colorInitialized = true
                        }.onFailure { HookLog.w("LauncherCategoryPage", "Shelf color filter initialization unavailable", it) }
                    }
                    false
                }
            }) storeRefreshQueued.set(false)
    }

    fun finishAppReturn() {
        inAppReturnTransition = false
        releaseHiddenFolder()
        requestLayoutReconcile()
        queueModelWork()
    }

    private fun syncStore(): Boolean {
        if (!::store.isInitialized || disposed || synchronizing || !canRunStructuralWork()) return false
        synchronizing = true
        try {
            val sourceApps = storeFullApps(drawerStore)?.takeIf { it.isNotEmpty() } ?: return false
            val targetApps = storeFullApps(store) ?: return false
            val flags = ModernReflect.getObjectField(drawerStore, "mModelFlags") as Int
            val targetFlags = ModernReflect.getObjectField(store, "mModelFlags") as Int
            if (!LauncherCategoryPageRules.sameAppSnapshot(sourceApps, targetApps, flags, targetFlags)) {
                modeScope.withDrawer { ModernReflect.callMethod(store, "setApps", sourceApps, 0, sourceApps.size, flags) }
            }
            return true
        } finally { synchronizing = false }
    }

    private fun storeFullApps(storeObj: Any): Array<*>? =
        runCatching { ModernReflect.callMethod(storeObj, "getAllApps") as? Array<*> }.getOrNull()
            ?: runCatching { ModernReflect.callMethod(storeObj, "getApps") as? Array<*> }.getOrNull()

    private fun ensureCategories(): Boolean = modeScope.withDrawer {
        val list = requireNotNull(ModernReflect.callMethod(apps, "getAppsForCategory"))
        val items = ModernReflect.callMethod(list, "getCategoryAdapterItems") as List<*>
        if (items.isNotEmpty()) return@withDrawer true
        ModernReflect.callMethod(list, "invalidateCategoryDataFingerprint")
        ModernReflect.setObjectField(list, "isNeedAnimation", false)
        ModernReflect.callMethod(list, "onAppsUpdated")
        (ModernReflect.callMethod(list, "getCategoryAdapterItems") as List<*>).isNotEmpty()
    }

    private fun categoryRecycler(): View? =
        runCatching { ModernReflect.callMethod(apps, "getCategoryRecyclerView") as? View }.getOrNull()

    private fun applyLayout(correction: Boolean = false) {
        if (disposed || layingOut || apps.width <= 0 || apps.height <= 0) return
        val search = view("search_container_all_apps") ?: return
        if (search.layoutParams !is RelativeLayout.LayoutParams) return
        val insets = ViewCompat.getRootWindowInsets(apps)
        val status = insets?.getInsets(WindowInsetsCompat.Type.statusBars())?.top
            ?: (ModernReflect.getObjectField(apps, "mInsets") as Rect).top
        val categories = categoryRecycler()
        val colors = view("all_apps_color_filter_paged_view") as? ViewGroup
        val inputs = LayoutInputs(
            apps.width, apps.height, status,
            insets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0,
            insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0,
            layoutTopInWindow(), searchRowHeight(), layoutTop(search.parent as View),
            categories, categories?.let(::layoutTop) ?: 0,
            view("apps_list_view_search"), colors, layoutTargets(colors),
        )
        if (!layoutBudget.take(inputs, correction, android.os.SystemClock.uptimeMillis())) return
        layingOut = true
        try {
            shelfTrace("Shelf.layout") { applyFullLayout(inputs, search) }
            layoutPrepared = true
            ShelfDebugCapture.record(ShelfDebugJournal.Event.LAYOUT_APPLIED,
                value = contentTop.toLong(), aux = inputs.categoryTop.toLong(), flags = if (correction) 1 else 0)
        } finally { layingOut = false }
    }

    private fun layoutTargets(colors: ViewGroup?): List<Pair<View, Int>> {
        val result = mutableListOf<Pair<View, Int>>()
        fun record(view: View?) {
            if (view == null) return
            result.add(view to layoutTop(view))
            result.add(view to view.height)
        }
        record(runCatching { ModernReflect.callMethod(apps, "getMainRecyclerView") as? View }.getOrNull())
        record(view("apps_list_view_search"))
        record(view("apps_list_view_search_animate"))
        if (colors != null) for (index in 0 until colors.childCount) {
            val page = colors.getChildAt(index) as? ViewGroup ?: continue
            record(page)
            val title = page.findViewById<View>(resourceId("title_color_filter"))
            record(title)
            if (title != null) result.add(title to (title.layoutParams?.height ?: 0))
            record(page.findViewById(resourceId("apps_list_view_color_filter")))
        }
        return result
    }

    private fun searchRowHeight(): Int = maxOf(dimension("all_apps_search_content_height"),
        view("drawer_search_container_bg")?.measuredHeight ?: 0, view("color_filter_container_view")?.measuredHeight ?: 0)

    // Ignore running translation animations: calculate an anchor from layout positions.
    private fun layoutTopInWindow(): Int = layoutTopTo(apps, activity.window.decorView)

    private fun applyFullLayout(inputs: LayoutInputs, search: View) {
        resetVerticalPadding(apps)
        apps.clipChildren = true
        for (parent in verticalParents) {
            resetVerticalPadding(parent)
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
            runCatching { ModernReflect.callMethod(search, "resetColorFilter", false) }
                .onFailure { HookLog.w("LauncherCategoryPage", "Shelf search color reset unavailable", it) }
        }
        val navigation = inputs.navigation
        val ime = inputs.ime
        val rowHeight = inputs.searchHeight
        val layout = LauncherCategoryPageRules.layout(inputs.status, inputs.rootTop, rowHeight, navigation, ime, apps.resources.displayMetrics.density)
        contentTop = layout.contentTop
        val rowTop = (layout.searchTop - inputs.searchParentTop).coerceAtLeast(0)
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
            inputs.categories,
            ModernReflect.callMethod(apps, "getMainRecyclerView"),
            view("apps_list_view_search"), view("apps_list_view_search_animate"),
        )
        for (recycler in recyclers) {
            val view = recycler as? ViewGroup ?: continue
            val isSearch = view.id == resourceId("apps_list_view_search") || view.id == resourceId("apps_list_view_search_animate")
            val bottomPadding = if (isSearch) layout.bottomInset - ime.coerceAtLeast(0)
                else navigation.coerceAtLeast(0) + (8 * apps.resources.displayMetrics.density).toInt()
            val topPadding = LauncherCategoryPageRules.contentPadding(layout.contentTop, layoutTop(view))
            view.isVerticalFadingEdgeEnabled = false
            if (view.paddingTop != topPadding || view.paddingBottom != bottomPadding) {
                view.setPadding(view.paddingLeft, topPadding, view.paddingRight, bottomPadding)
            }
            view.clipChildren = true
            view.clipToPadding = false
        }
        val colors = inputs.colors as? ViewGroup ?: return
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
            val center = page.height - pivot
            if (ModernReflect.getObjectField(colors, "serachContainerCenterHeight") != center)
                ModernReflect.setObjectField(colors, "serachContainerCenterHeight", center)
            if (page.pivotY != pivot) page.pivotY = pivot
        }
    }

    fun handlePullToSearchTouch(event: MotionEvent, eligibleAtDown: Boolean, cancelChildTouches: () -> Unit): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> return finishPullGesture()
            MotionEvent.ACTION_POINTER_DOWN -> pullGesture.anotherPointer()
        }
        if (pullGesture.claimed) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val list = if (eligibleAtDown && active && !disposed) categoryRecycler() else null
                pullList = list?.takeIf {
                    it.isShown && !it.canScrollVertically(-1) && findOpenPanelFolder() == null &&
                        zoomClosing == null && it.screenVisibleRect()?.contains(event.rawX.toInt(), event.rawY.toInt()) == true
                }
                pullGesture.down(event.getPointerId(0), event.rawX, event.rawY, pullList != null)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!pullGesture.tracking) return false
                val list = pullList
                if (pullGesture.move(event.getPointerId(0), event.rawX, event.rawY,
                        active && list?.canScrollVertically(-1) == false, false, touchSlop, pullThreshold) ==
                    ShelfVerticalGesture.Decision.Claim
                ) {
                    if (isSearching() || findOpenPanelFolder() != null || zoomClosing != null || findSearchContainer() == null) {
                        finishPullGesture()
                        return false
                    }
                    pullGesture.claim()
                    cancelChildTouches()
                    if (!openSearch()) HookLog.w("LauncherCategoryPage", "Pull-to-search could not open search")
                    return true
                }
            }
        }
        return false
    }

    /** Let the OEM folder animator own both zoom and backdrop until closeComplete. */
    fun animateCloseOpenSubFolder(folder: ViewGroup): Boolean {
        if (!active || disposed || !folder.isAttachedToWindow || !ownsFolder(folder)) return false
        if (zoomClosing === folder) return true
        if (immediateClose === folder) return false
        zoomClosing = folder
        invokingZoomClose = folder
        val accepted = try {
            runCatching {
                modeScope.withDrawer { ModernReflect.callMethod(folder, "close", true) }
                true
            }.getOrElse {
                if (zoomClosing === folder) zoomClosing = null
                HookLog.w("LauncherCategoryPage", "Native folder zoom close unavailable", it)
                false
            }
        } finally { invokingZoomClose = null }
        if (accepted && zoomClosing === folder) {
            val timeout = (1_500 * android.animation.ValueAnimator.getDurationScale().coerceAtLeast(1f)).toLong()
            val ticket = ++zoomGeneration
            apps.postDelayed({
                if (disposed || !active || zoomClosing !== folder || ticket != zoomGeneration) return@postDelayed
                ShelfDebugCapture.record(ShelfDebugJournal.Event.FOLDER_CLOSE_TIMEOUT)
                HookLog.w("LauncherCategoryPage", "Native folder zoom did not complete; releasing panel")
                runCatching { closeFolderImmediatelyForExpiredReturn(folder) }
                    .onFailure { HookLog.w("LauncherCategoryPage", "Folder zoom recovery failed", it) }
            }, timeout)
        }
        return accepted
    }

    /**
     * Enters the native app search and pops up the IME keyboard, identical to tapping the top search bar.
     */
    fun openSearch(): Boolean {
        ShelfDebugCapture.record(ShelfDebugJournal.Event.SEARCH_REQUEST, value = 1)
        val result = openSearchInternal()
        ShelfDebugCapture.record(ShelfDebugJournal.Event.SEARCH_RESULT, value = if (result) 1 else 0)
        return result
    }

    private fun openSearchInternal(): Boolean {
        if (!::apps.isInitialized || disposed || !active) return false
        if (isSearching()) return false
        val container = findSearchContainer() ?: return false
        return runCatching {
            modeScope.withDrawer {
                runCatching {
                    ModernReflect.callMethod(container, "onSearchBarClick")
                    true
                }.getOrElse {
                    val bar = view("drawer_search_container_bg")
                        ?: runCatching { ModernReflect.callMethod(apps, "getSearchView") as? View }.getOrNull()
                        ?: container
                    bar.performClick()
                }
            }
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

    fun onNativePadding(view: View) {
        if (!active || disposed) return
        // Request a bounded correction only when the native holder really changed the top padding.
        if (view.paddingTop != LauncherCategoryPageRules.contentPadding(contentTop, layoutTop(view)))
            requestLayoutReconcile(correction = true)
    }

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

    private fun layoutTop(view: View): Int = layoutTopTo(view, apps)

    private fun layoutTopTo(view: View, ancestor: View): Int {
        var current = view
        var top = 0
        while (current !== ancestor) {
            top += current.top
            current = current.parent as? View ?: break
        }
        return top
    }

    fun dispose() {
        if (disposed) return
        runCatching { commitCategoryOrder() }
            .onFailure { HookLog.w("LauncherCategoryPage", "Category order commit failed", it) }
        runCatching { deactivate() }
            .onFailure { HookLog.w("LauncherCategoryPage", "Shelf ownership release failed", it) }
        disposed = true
        if (::apps.isInitialized) {
            runCatching {
                if (apps.viewTreeObserver.isAlive) {
                    apps.viewTreeObserver.removeOnGlobalLayoutListener(globalLayoutListener)
                }
            }.onFailure { HookLog.w("LauncherCategoryPage", "Panel observer cleanup failed", it) }
            try {
                ModernReflect.setObjectField(activity, "mAppsView", apps)
                ModernReflect.setObjectField(activity, "mAllAppsController", if (::controller.isInitialized) controller else drawerController)
                (apps.parent as? ViewGroup)?.removeView(apps)
            } catch (error: Throwable) {
                HookLog.w("LauncherCategoryPage", "Panel detach failed", error)
            } finally {
                runCatching { ModernReflect.setObjectField(activity, "mAppsView", drawer) }
                runCatching { ModernReflect.setObjectField(activity, "mAllAppsController", drawerController) }
            }
            runCatching { ModernReflect.callMethod(activity, "removeOnDeviceProfileChangeListener", apps) }
        }
        runCatching { panelListeners.forEach { listeners().remove(it) } }
        if (::controller.isInitialized) runCatching { ModernReflect.callMethod(activity, "removeOnDeviceProfileChangeListener", controller) }
        if (::store.isInitialized) runCatching { unregisterStore(store) }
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
