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
    }
    private val leaveSearch = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        text = strings.exitSearch
        setTextColor(palette.action)
        minimumHeight = dp(48)
        visibility = GONE
        setOnClickListener { exitSearch() }
    }
    private val list = ListView(context).apply {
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
        list.setRecyclerListener { recycled -> (recycled.tag as? RowHolder)?.release() }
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
        if (!disposed) render()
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
            adapter.replace(content.rows(categoryKey, false, "").orEmpty())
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
        pendingIcons.toList().forEach { it.cancel() }
    }

    private fun cancelWork() {
        generation++
        cancelQuery()
        cancelIcons()
        worker?.shutdownNow()
        worker = null
    }

    private inner class IconBinding(val image: ImageView) {
        private var request: Route3IconRequest? = null
        private var serial = 0L
        fun bind(app: Route3UiApp) {
            cancel()
            image.setImageDrawable(copyIcon(app.icon))
            val provider = icons
            if (app.icon != null || provider == null || !attached || disposed) return
            val version = serial
            val episode = generation
            val firstDelivery = java.util.concurrent.atomic.AtomicBoolean(false)
            pendingIcons.add(this)
            val handle = try {
                provider.request(app.key) { drawable ->
                    if (!firstDelivery.compareAndSet(false, true)) return@request
                    val delivery = Runnable {
                        if (serial == version && !disposed && attached && generation == episode) {
                            image.setImageDrawable(copyIcon(drawable))
                            request = null
                            pendingIcons.remove(this)
                        }
                    }
                    // A provider may have just validated a platform snapshot on this UI turn.
                    // Do not defer an already-main-thread result past another invalidation.
                    if (Looper.myLooper() === Looper.getMainLooper()) delivery.run() else ui.post(delivery)
                }
            } catch (_: Exception) {
                pendingIcons.remove(this)
                null
            }
            if (serial == version && pendingIcons.contains(this)) request = handle else {
                try { handle?.cancel() } catch (_: Exception) { }
            }
        }
        fun cancel() {
            serial++
            pendingIcons.remove(this)
            val old = request
            request = null
            try { old?.cancel() } catch (_: Exception) { }
            image.setImageDrawable(null)
        }
    }

    private inner class RowHolder(val root: View, val label: TextView?, val icon: IconBinding?,
                                  val preview: List<IconBinding> = emptyList(), val title: TextView? = null,
                                  val open: Button? = null) {
        fun release() { icon?.cancel(); preview.forEach { it.cancel() } }
    }

    private inner class ContentAdapter : BaseAdapter() {
        private var rows: List<Route3UiRow> = emptyList()
        fun replace(newRows: List<Route3UiRow>) { rows = newRows; notifyDataSetChanged() }
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (rows[position] is Route3UiRow.Category) 0 else 1
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val row = rows[position]
            val boundGeneration = generation
            val origin = if (searching) Route3AppOrigin.Search else Route3AppOrigin.ExpandedCategory
            val boundCategory = if (searching) null else categoryKey
            val holder = recycled?.tag as? RowHolder ?: if (row is Route3UiRow.Category) categoryRow() else appRow()
            holder.release()
            when (row) {
                is Route3UiRow.App -> {
                    holder.label!!.text = row.app.label
                    holder.icon!!.bind(row.app)
                    holder.root.contentDescription = row.app.label
                    holder.root.setOnClickListener {
                        if (generation == boundGeneration) appPressed(row.app, origin, boundCategory)
                    }
                }
                is Route3UiRow.Category -> {
                    holder.title!!.text = row.category.label
                    holder.open!!.contentDescription = "${strings.viewAll} ${row.category.label}"
                    holder.open.setOnClickListener { if (generation == boundGeneration) expand(row.category) }
                    holder.root.setOnClickListener { if (generation == boundGeneration) expand(row.category) }
                    holder.preview.forEachIndexed { index, binding ->
                        val app = row.category.appKeys.getOrNull(index)?.let { snapshot?.byKey?.get(it) }
                        binding.image.visibility = if (app == null) INVISIBLE else VISIBLE
                        binding.image.contentDescription = app?.label
                        binding.image.setOnClickListener(if (app == null) null else OnClickListener {
                            if (generation == boundGeneration) appPressed(app, Route3AppOrigin.CategoryPreview, row.category.key)
                        })
                        if (app != null) binding.bind(app)
                    }
                }
            }
            return holder.root
        }
    }

    private fun appRow(): RowHolder {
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
        return RowHolder(row, label, IconBinding(icon)).also { row.tag = it }
    }

    private fun categoryRow(): RowHolder {
        val title = TextView(context).apply {
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            isAccessibilityHeading = true
        }
        val open = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
            text = strings.viewAll
            setTextColor(palette.action)
            minimumHeight = dp(48)
        }
        val strip = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val preview = List(4) {
            val icon = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(dp(8), dp(4), dp(8), dp(4))
                background = ripple(palette.card, 12)
                isFocusable = true
            }
            strip.addView(icon, LayoutParams(0, dp(56), 1f))
            IconBinding(icon)
        }
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            setPaddingRelative(dp(16), dp(10), dp(16), dp(6))
            background = ripple(palette.card, 20)
            addView(title, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(strip, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
            addView(open, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        val wrapper = FrameLayout(context).apply {
            setPadding(0, 0, 0, dp(12))
            addView(card, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        return RowHolder(wrapper, null, null, preview, title, open).also { wrapper.tag = it }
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
