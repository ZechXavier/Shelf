package dev.roy.applibrary.lsp.route3.ui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Self-owned content View. It does not register hooks, query packages, request permissions or
 * launch activities. The embedding surface owns attachment and system navigation. All public
 * methods must run on the UI thread; normal Android EditText/IME behavior handles text input.
 * Recreate with a new themed Context for night-mode/theme changes. */
internal class Route3ContentPage(
    context: Context,
    private val strings: Route3ContentStrings,
    private var callbacks: Route3ContentCallbacks?,
    private var icons: Route3IconProvider? = null,
    private val insetPolicy: Route3InsetPolicy = Route3InsetPolicy.ParentManaged,
    nativeColors: Route3NativeColors? = null,
    nativeSearch: Route3NativeSearchGlyph? = null,
) : LinearLayout(context) {
    private val ui = Handler(Looper.getMainLooper())
    private val palette = Route3Palette.resolve(
        dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES,
        surface = themeColor(android.R.attr.colorBackground), text = themeColor(android.R.attr.textColorPrimary),
        secondary = themeColor(android.R.attr.textColorSecondary), action = themeColor(android.R.attr.colorAccent),
        highlight = themeColor(android.R.attr.colorControlHighlight), native = nativeColors,
    )
    private val back = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        text = strings.backToCategories
        setTextColor(palette.action)
        minimumHeight = dp(48)
        visibility = GONE
        setOnClickListener { collapseCategory() }
    }
    private val categoryTitle = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
        setTextColor(palette.text)
        isAccessibilityHeading = true
        visibility = GONE
        setPaddingRelative(dp(4), dp(4), dp(4), dp(12))
    }
    private val search = EditText(context).apply {
        hint = strings.searchHint
        contentDescription = strings.searchHint
        setSingleLine(true)
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        setTextColor(palette.text)
        setHintTextColor(palette.secondary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setPaddingRelative(dp(16), dp(8), dp(16), dp(8))
        minHeight = dp(52)
        background = rounded(palette.search, 24)
        nativeSearch?.takeIf { it.drawable.callback == null && Route3Palette.readableGlyph(it.ink, palette.search) }?.let {
            val glyph = it.drawable
            glyph.setBounds(0, 0, glyph.intrinsicWidth, glyph.intrinsicHeight)
            compoundDrawablePadding = dp(10)
            setCompoundDrawablesRelative(glyph, null, null, null)
        }
    }
    private val leaveSearch = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        text = strings.exitSearch
        setTextColor(palette.action)
        minimumHeight = dp(48)
        visibility = GONE
        setOnClickListener { exitSearch() }
    }
    private val list = object : ListView(context) {
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w != oldw) refreshOverviewColumns()
        }
    }.apply {
        divider = null
        isVerticalScrollBarEnabled = true
        clipToPadding = false
        setPaddingRelative(0, dp(12), 0, dp(12))
        descendantFocusability = FOCUS_AFTER_DESCENDANTS
    }
    private val status = TextView(context).apply {
        setTextColor(palette.secondary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        gravity = Gravity.CENTER
        setPadding(dp(24), dp(24), dp(24), dp(24))
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    private val adapter = ContentAdapter()
    private var overviewColumns = 1
    private val updateOverview = Runnable {
        if (attached && !disposed && !searching && categoryKey == null) render()
    }

    private fun refreshOverviewColumns() {
        val width = list.width / resources.displayMetrics.density
        val next = Route3FolderTileLayout.columns(width, resources.configuration.fontScale)
        if (next == overviewColumns) return
        overviewColumns = next
        ui.removeCallbacks(updateOverview)
        ui.post(updateOverview)
    }
    private val navigation = Route3ContentNavigation()
    private var data: Route3ContentData = Route3ContentData.Ready(Route3UiSnapshot(emptyList(), emptyList()))
    private val snapshot get() = (data as? Route3ContentData.Ready)?.snapshot
    private val categoryKey get() = navigation.category?.key
    private val searching get() = navigation.searching
    private var suppressText = false
    private var generation = 0L
    private var attached = false
    private var disposed = false
    private var worker: ExecutorService? = null
    private var queryJob: Future<*>? = null
    private var queryDispatch: Runnable? = null
    private val pendingIcons = mutableSetOf<IconBinding>()
    private val displayedIcons = mutableSetOf<IconBinding>()
    private val auditDiagnosticIcons = Runnable { checkDiagnosticIcons(force = false) }

    private fun checkDiagnosticIcons(force: Boolean) {
        ui.removeCallbacks(auditDiagnosticIcons)
        displayedIcons.toList().forEach { it.checkDiagnostic(force) }
        if (!force) scheduleDiagnosticAudit()
    }

    private fun scheduleDiagnosticAudit() {
        if (displayedIcons.none { it.hasDiagnostic() } || ui.hasCallbacks(auditDiagnosticIcons)) return
        if (!ui.postDelayed(auditDiagnosticIcons, 100L)) checkDiagnosticIcons(force = true)
    }
    private var safeLeft = 0
    private var safeTop = 0
    private var safeRight = 0
    private var safeBottom = 0

    init {
        checkMain()
        orientation = VERTICAL
        isFocusableInTouchMode = true
        setBackgroundColor(palette.surface)
        val searchRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(search, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(leaveSearch, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        addView(back, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(categoryTitle, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(searchRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val viewport = FrameLayout(context).apply {
            addView(list, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(status, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
        addView(viewport, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        list.adapter = adapter
        list.emptyView = status
        list.setRecyclerListener { recycled -> (recycled.tag as? Holder)?.release() }
        search.setOnFocusChangeListener { _, focused ->
            if (focused && !disposed && !searching && !suppressText) {
                navigation.enterSearch()
                render()
            }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!suppressText && !disposed) {
                    navigation.enterSearch()
                    render()
                }
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        render()
        applySafePadding()
    }

    fun submit(content: Route3UiSnapshot) = submit(Route3ContentData.Ready(content))

    fun submit(data: Route3ContentData) {
        checkMain()
        check(!disposed) { "Page was disposed" }
        this.data = data
        navigation.onDataChanged(data)
        render()
    }

    /** Only consumes this page's search/category navigation. The embedding surface decides Home,
     * overview, edge exit and the final Back once this method returns false. */
    fun handleBack(): Boolean = closeTopLayer() != Route3ContentBack.None

    fun closeTopLayer(): Route3ContentBack {
        checkMain()
        if (disposed || !attached) return Route3ContentBack.None
        return when (navigation.top) {
            Route3ContentBack.SearchClosed -> {
                exitSearch()
                if (disposed || !attached || searching) Route3ContentBack.None else Route3ContentBack.SearchClosed
            }
            Route3ContentBack.CategoryClosed -> {
                collapseCategory()
                if (disposed || !attached || searching || categoryKey != null) Route3ContentBack.None else Route3ContentBack.CategoryClosed
            }
            Route3ContentBack.None -> Route3ContentBack.None
        }
    }

    /** Remove callbacks before the owning surface is permanently destroyed. Detach alone is
     * reversible; dispose is terminal and releases callback/provider requests and worker. */
    fun dispose() {
        checkMain()
        if (disposed) return
        disposed = true
        callbacks = null
        cancelWork()
        icons = null
        adapter.replace(emptyList())
        data = Route3ContentData.Unavailable("")
        navigation.reset()
        suppressText = true
        search.text?.clear()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        if (!disposed) {
            refreshOverviewColumns()
            ui.removeCallbacks(updateOverview)
            render()
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        if (!hasWindowFocus) checkDiagnosticIcons(force = true)
        super.onWindowFocusChanged(hasWindowFocus)
    }

    override fun onDetachedFromWindow() {
        attached = false
        cancelWork()
        super.onDetachedFromWindow()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        if (insetPolicy == Route3InsetPolicy.ParentManaged) return insets
        val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val keyboard = insets.getInsets(WindowInsets.Type.ime())
        safeLeft = safe.left
        safeTop = safe.top
        safeRight = safe.right
        safeBottom = maxOf(safe.bottom, keyboard.bottom)
        applySafePadding()
        return insets // Parent and siblings retain their own inset contract.
    }

    private fun applySafePadding() {
        setPadding(safeLeft + dp(16), safeTop + dp(12), safeRight + dp(16), safeBottom)
    }

    private fun collapseCategory() {
        navigation.collapse()
        render()
        requestFocus()
    }

    private fun exitSearch() {
        navigation.exitSearch()
        suppressText = true
        try {
            search.text?.clear()
            search.clearFocus()
            requestFocus()
        } finally { suppressText = false }
        // Request a normal IME dismissal. Never consume window-insets animation or override the IME.
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(search.windowToken, 0)
        render()
    }

    private fun expand(group: Route3UiCategory) {
        if (disposed || snapshot?.category(group.key) !== group) return
        navigation.expand(group)
        render()
        categoryTitle.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED)
    }

    private fun appPressed(app: Route3UiApp, origin: Route3AppOrigin, category: Any?) {
        if (!disposed && attached && snapshot?.byKey?.get(app.key) === app) {
            callbacks?.onAppPressed(Route3AppPress(app.key, origin, category))
        }
    }

    private fun render() {
        checkMain()
        cancelQuery()
        generation++
        val episode = generation
        cancelIcons()
        if (disposed || generation != episode) return
        val group = navigation.category
        back.visibility = if (group != null && !searching) VISIBLE else GONE
        categoryTitle.visibility = if (group != null && !searching) VISIBLE else GONE
        categoryTitle.text = group?.label.orEmpty()
        leaveSearch.visibility = if (searching) VISIBLE else GONE
        val state = data
        status.text = when (state) {
            is Route3ContentData.Refreshing -> state.message
            is Route3ContentData.Empty -> state.message
            is Route3ContentData.Unavailable -> state.message
            is Route3ContentData.Ready -> if (searching && attached) strings.loading else strings.empty
        }
        if (state !is Route3ContentData.Ready) {
            adapter.replace(emptyList())
            return
        }
        val content = state.snapshot
        if (!searching) {
            val expanded = categoryKey
            if (expanded == null) adapter.overview(content.categories, overviewColumns)
            else adapter.replace(content.rows(expanded, false, "").orEmpty())
            return
        }
        adapter.replace(emptyList()) // No stale clickable results while a new query is in flight.
        if (!attached || disposed) return
        val query = search.text?.toString().orEmpty()
        val dispatch = Runnable {
            queryDispatch = null
            if (disposed || !attached || generation != episode) return@Runnable
            val executor = worker ?: Executors.newSingleThreadExecutor { task ->
                Thread(task, "Shelf-content-search").apply { isDaemon = true }
            }.also { worker = it }
            queryJob = executor.submit {
                val rows = content.rows(category = null, searching = true, query = query)
                if (rows != null) ui.post {
                    if (!disposed && attached && generation == episode && snapshot === content && searching) {
                        status.text = strings.empty
                        adapter.replace(rows)
                    }
                }
            }
        }
        queryDispatch = dispatch
        ui.postDelayed(dispatch, 120)
    }

    private fun cancelQuery() {
        queryDispatch?.let(ui::removeCallbacks)
        queryDispatch = null
        queryJob?.cancel(true)
        queryJob = null
    }

    private fun cancelIcons() {
        (pendingIcons + displayedIcons).toList().forEach { it.cancel() }
    }

    private fun cancelWork() {
        ui.removeCallbacks(auditDiagnosticIcons)
        ui.removeCallbacks(updateOverview)
        generation++
        cancelQuery()
        cancelIcons()
        worker?.shutdownNow()
        worker = null
    }

    private inner class IconBinding(val image: ImageView) {
        private var request: Route3IconRequest? = null
        private val slot = Route3IconSlot<Drawable>(image::setImageDrawable)
        private var serial = 0L

        fun bind(app: Route3UiApp) {
            cancel()
            image.setImageDrawable(copyIcon(app.icon)) // Static preview assets remain caller-owned.
            val provider = icons
            if (app.icon != null || provider == null || !attached || disposed) return
            val version = serial
            val episode = generation
            val firstDelivery = java.util.concurrent.atomic.AtomicBoolean(false)
            pendingIcons.add(this)
            val handle = try {
                provider.request(app.key) { value ->
                    if (!firstDelivery.compareAndSet(false, true)) {
                        value?.close()
                        return@request
                    }
                    val delivery = Runnable {
                        if (serial == version) {
                            request = null
                            pendingIcons.remove(this)
                        }
                        if (serial == version && !disposed && attached && generation == episode && value?.value?.callback == null) {
                            try {
                                slot.deliver(value) // Keep the actual independent OEM drawable class.
                                if (value != null && serial == version && attached && !disposed && generation == episode) {
                                    displayedIcons.add(this)
                                    scheduleDiagnosticAudit()
                                } else if (value != null) slot.clear()
                            } catch (_: Exception) {
                                displayedIcons.remove(this)
                            } catch (_: LinkageError) {
                                displayedIcons.remove(this)
                            }
                        } else value?.close()
                    }
                    // Providers delivering on UI have just checked current source authority. Do
                    // not add a second event-loop turn that can invalidate those assumptions.
                    if (Looper.myLooper() === Looper.getMainLooper()) delivery.run()
                    else if (!ui.post(delivery)) value?.close()
                }
            } catch (_: Exception) {
                pendingIcons.remove(this)
                null
            }
            if (serial == version && pendingIcons.contains(this)) request = handle else {
                try { handle?.cancel() } catch (_: Exception) { }
            }
        }

        fun hasDiagnostic() = slot.hasDiagnostic()

        fun checkDiagnostic(force: Boolean) {
            try { slot.revokeDiagnostic(force) } catch (_: Exception) { } catch (_: LinkageError) { }
            if (!slot.hasValue()) displayedIcons.remove(this)
        }

        fun cancel() {
            serial++
            pendingIcons.remove(this)
            displayedIcons.remove(this)
            val old = request
            request = null
            try { old?.cancel() } catch (_: Exception) { }
            slot.clear()
        }
    }

    private interface Holder {
        val root: View
        fun release()
    }

    private inner class AppHolder(override val root: View, val label: TextView, val icon: IconBinding) : Holder {
        var binding = 0L
            private set
        override fun release() {
            binding++
            root.setOnClickListener(null)
            icon.cancel()
        }
    }

    private inner class OverviewHolder(override val root: View, val tiles: List<FolderTile>) : Holder {
        override fun release() = tiles.forEach { it.clear() }
    }

    private sealed interface DisplayRow {
        data class Apps(val app: Route3UiApp) : DisplayRow
        data class Tiles(val groups: List<Route3UiCategory>, val columns: Int) : DisplayRow
    }

    private inner class ContentAdapter : BaseAdapter() {
        private var rows: List<DisplayRow> = emptyList()
        fun replace(newRows: List<Route3UiRow>) = update(newRows.filterIsInstance<Route3UiRow.App>().map { DisplayRow.Apps(it.app) })
        fun overview(categories: List<Route3UiCategory>, columns: Int) =
            update(Route3FolderTileLayout.rows(categories, columns).map { DisplayRow.Tiles(it, columns) })
        private fun update(newRows: List<DisplayRow>) { rows = newRows; notifyDataSetChanged() }
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (rows[position] is DisplayRow.Tiles) 0 else 1
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val boundGeneration = generation
            return when (val row = rows[position]) {
                is DisplayRow.Apps -> {
                    val holder = recycled?.tag as? AppHolder ?: appRow()
                    holder.release()
                    val binding = holder.binding
                    val origin = if (searching) Route3AppOrigin.Search else Route3AppOrigin.ExpandedCategory
                    val boundCategory = if (searching) null else categoryKey
                    holder.label.text = row.app.label
                    holder.root.contentDescription = row.app.label
                    holder.root.setOnClickListener {
                        if (generation == boundGeneration && binding == holder.binding) appPressed(row.app, origin, boundCategory)
                    }
                    holder.icon.bind(row.app)
                    holder.root
                }
                is DisplayRow.Tiles -> {
                    val holder = recycled?.tag as? OverviewHolder ?: overviewRow()
                    holder.release()
                    val twoColumns = row.columns == 2
                    holder.tiles.forEachIndexed { index, tile ->
                        val group = row.groups.getOrNull(index)
                        tile.container.visibility = when {
                            group != null -> VISIBLE
                            twoColumns -> INVISIBLE
                            else -> GONE
                        }
                        if (group != null) tile.bind(group, boundGeneration)
                    }
                    holder.root
                }
            }
        }
    }

    private fun appRow(): AppHolder {
        val icon = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val label = TextView(context).apply {
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            maxLines = 2
        }
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64)
            setPaddingRelative(dp(12), dp(8), dp(12), dp(8))
            background = ripple(palette.surface, 16)
            isFocusable = true
            addView(icon, LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(16) })
            addView(label, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
        return AppHolder(row, label, IconBinding(icon)).also { row.tag = it }
    }

    private fun overviewRow(): OverviewHolder {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.TOP
            setPaddingRelative(0, 0, 0, dp(Route3FolderTileLayout.rowGapDp))
        }
        val tiles = List(2) { index ->
            FolderTile().also { tile ->
                row.addView(tile.container, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (index == 1) marginStart = dp(Route3FolderTileLayout.rowGapDp)
                })
            }
        }
        return OverviewHolder(row, tiles).also { row.tag = it }
    }

    private inner class FolderTile {
        private val title = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            isAllCaps = false
            minimumHeight = dp(Route3FolderTileLayout.minTargetDp)
            minHeight = minimumHeight
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(4), 0, dp(4), 0)
        }
        private val board = object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val size = minOf(MeasureSpec.getSize(widthMeasureSpec), dp(Route3FolderTileLayout.maxBoardDp))
                val exact = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
                super.onMeasure(exact, exact)
            }
        }.apply {
            orientation = VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            // Neutral test surface. Real folder/backdrop material must be verified by the host.
            background = rounded(palette.card, 28)
        }
        private val big = mutableListOf<IconBinding>()
        private val mini = mutableListOf<IconBinding>()
        private lateinit var smallGrid: LinearLayout
        private var binding = 0L

        val container = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(board, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(title, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }

        init {
            repeat(2) { r ->
                val line = LinearLayout(context)
                board.addView(line, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
                repeat(2) { col ->
                    val item = ImageView(context).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        setPadding(dp(5), dp(5), dp(5), dp(5))
                        background = ripple(Color.TRANSPARENT, 12)
                        isFocusable = true
                    }
                    val cell = FrameLayout(context)
                    line.addView(cell, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                        if (col == 1) marginStart = dp(4)
                    })
                    cell.addView(item, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                    big += IconBinding(item)
                    if (r == 1 && col == 1) {
                        smallGrid = LinearLayout(context).apply {
                            orientation = VERTICAL
                            setPadding(dp(5), dp(5), dp(5), dp(5))
                            background = ripple(Color.TRANSPARENT, 12)
                            isFocusable = true
                        }
                        cell.addView(smallGrid, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                        repeat(2) {
                            val lineSmall = LinearLayout(context)
                            smallGrid.addView(lineSmall, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
                            repeat(2) {
                                val thumb = ImageView(context).apply {
                                    scaleType = ImageView.ScaleType.FIT_CENTER
                                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                                    setPadding(dp(2), dp(2), dp(2), dp(2))
                                }
                                lineSmall.addView(thumb, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
                                mini += IconBinding(thumb)
                            }
                        }
                    }
                }
            }
            clear()
        }

        fun clear() {
            binding++
            title.setOnClickListener(null)
            title.text = null
            title.contentDescription = null
            smallGrid.setOnClickListener(null)
            smallGrid.contentDescription = null
            smallGrid.visibility = GONE
            big.forEach { cell ->
                cell.image.setOnClickListener(null)
                cell.image.contentDescription = null
                cell.image.visibility = INVISIBLE
                cell.cancel()
            }
            mini.forEach { it.cancel(); it.image.visibility = INVISIBLE }
        }

        fun bind(group: Route3UiCategory, episode: Long) {
            val snapshot = snapshot ?: return
            val bound = binding
            fun current() = attached && !disposed && generation == episode && binding == bound &&
                this@Route3ContentPage.snapshot === snapshot && snapshot.category(group.key) === group
            val open = OnClickListener { if (current()) expand(group) }
            title.text = group.label
            title.contentDescription = "${strings.viewAll} ${group.label}"
            title.setOnClickListener(open)
            Route3FolderTileLayout.cells(group).forEachIndexed { index, cell ->
                when (cell) {
                    is Route3FolderTileLayout.Cell.AppShortcut -> snapshot.byKey[cell.appKey]?.let { app ->
                        val target = big[index]
                        target.image.visibility = VISIBLE
                        target.image.contentDescription = app.label
                        target.image.setOnClickListener {
                            if (current()) appPressed(app, Route3AppOrigin.CategoryPreview, group.key)
                        }
                        target.bind(app)
                    }
                    is Route3FolderTileLayout.Cell.OpenCategory -> {
                        smallGrid.visibility = VISIBLE
                        smallGrid.contentDescription = title.contentDescription
                        smallGrid.setOnClickListener(open)
                        mini.zip(cell.previewKeys).forEach { (target, key) ->
                            snapshot.byKey[key]?.let { app ->
                                target.image.visibility = VISIBLE
                                target.bind(app)
                            }
                        }
                    }
                    Route3FolderTileLayout.Cell.Empty -> Unit
                }
            }
        }
    }

    private fun copyIcon(icon: Drawable?): Drawable? = try {
        icon?.constantState?.newDrawable(resources)?.mutate() ?: icon
    } catch (_: Exception) { null }
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun ripple(color: Int, radius: Int) = RippleDrawable(ColorStateList.valueOf(palette.highlight), rounded(color, radius), rounded(Color.WHITE, radius))
    private fun themeColor(attribute: Int): Int? = try {
        val array = context.obtainStyledAttributes(intArrayOf(attribute))
        try { if (array.hasValue(0)) array.getColor(0, Color.TRANSPARENT) else null } finally { array.recycle() }
    } catch (_: RuntimeException) { null }
    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
    private fun checkMain() = check(Looper.myLooper() === Looper.getMainLooper()) { "UI thread required" }
}
