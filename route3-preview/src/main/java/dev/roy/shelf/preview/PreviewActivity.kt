package dev.roy.shelf.preview

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import dev.roy.applibrary.lsp.route3.ui.Route3AppPress
import dev.roy.applibrary.lsp.route3.ui.Route3ContentCallbacks
import dev.roy.applibrary.lsp.route3.ui.Route3ContentPage
import dev.roy.applibrary.lsp.route3.ui.Route3ContentStrings
import dev.roy.applibrary.lsp.route3.ui.Route3InsetPolicy
import dev.roy.applibrary.lsp.route3.ui.Route3NativeColors
import dev.roy.applibrary.lsp.route3.ui.Route3UiApp
import dev.roy.applibrary.lsp.route3.ui.Route3UiCategory
import dev.roy.applibrary.lsp.route3.ui.Route3UiSnapshot

/** Standalone UI sample. It has no relationship to the current HOME app or installed apps. */
class PreviewActivity : Activity() {
    private var page: Route3ContentPage? = null
    private val back = OnBackInvokedCallback {
        if (page?.handleBack() != true) finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        // Deliberately standalone reference colors, not a runtime read of the Launcher theme.
        val colors = if (night) Route3NativeColors(0xff1e1e1e.toInt(), Color.WHITE) else Route3NativeColors(Color.WHITE, Color.BLACK)
        val samples = sampleSnapshot()
        val labels = samples.apps.associate { it.key to it.label }
        val content = Route3ContentPage(this, Route3ContentStrings(
            searchHint = getString(R.string.search_hint), exitSearch = getString(R.string.exit_search),
            backToCategories = getString(R.string.back_to_categories), empty = getString(R.string.empty),
            loading = getString(R.string.loading), viewAll = getString(R.string.view_all),
        ), callbacks = object : Route3ContentCallbacks {
            override fun onAppPressed(press: Route3AppPress) {
                val label = labels[press.key] ?: return
                Toast.makeText(this@PreviewActivity, getString(R.string.selected, label), Toast.LENGTH_SHORT).show()
            }
        }, insetPolicy = Route3InsetPolicy.ParentManaged, nativeColors = colors)
        page = content
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            setBackgroundColor(colors.surface)
            addView(header(R.string.preview_title, 27f, heading = true, color = colors.text))
            addView(header(R.string.preview_description, 13f, heading = false, color = colors.text))
            addView(content, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            // Insets belong to the Activity wrapper. The reused page only adds visual spacing.
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val keyboard = insets.getInsets(WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))
                insets
            }
        }
        content.submit(samples)
        setContentView(root)
        val lightBars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (night) 0 else lightBars, lightBars)
        root.requestFocus()
        root.requestApplyInsets()
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
    }

    override fun onDestroy() {
        onBackInvokedDispatcher.unregisterOnBackInvokedCallback(back)
        page?.dispose()
        page = null
        super.onDestroy()
    }

    private fun header(caption: Int, size: Float, heading: Boolean, color: Int) = TextView(this).apply {
        setText(caption)
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        isAccessibilityHeading = heading
        setPaddingRelative(dp(20), dp(if (heading) 16 else 4), dp(20), dp(if (heading) 0 else 6))
    }

    private fun sampleSnapshot(): Route3UiSnapshot {
        val utilities = listOf(
            sample(R.string.calendar, android.R.drawable.ic_menu_my_calendar, 0xff3859aa.toInt()),
            sample(R.string.notes, android.R.drawable.ic_menu_edit, 0xff785502.toInt()),
            sample(R.string.clock, android.R.drawable.ic_lock_idle_alarm, 0xff4a4e68.toInt()),
            sample(R.string.files, android.R.drawable.ic_menu_agenda, 0xff286d84.toInt()),
            sample(R.string.settings_sample, android.R.drawable.ic_menu_preferences, 0xff50566a.toInt()),
        )
        val media = listOf(
            sample(R.string.photos, android.R.drawable.ic_menu_gallery, 0xff745898.toInt()),
            sample(R.string.music, android.R.drawable.ic_media_play, 0xffa52c55.toInt()),
            sample(R.string.video, android.R.drawable.ic_menu_slideshow, 0xff843eaa.toInt()),
            sample(R.string.recorder, android.R.drawable.ic_btn_speak_now, 0xff845141.toInt()),
            sample(R.string.camera, android.R.drawable.ic_menu_camera, 0xff146859.toInt()),
        )
        val social = listOf(
            sample(R.string.messages, android.R.drawable.ic_dialog_email, 0xff246452.toInt()),
            sample(R.string.contacts, android.R.drawable.ic_menu_myplaces, 0xff345999.toInt()),
            sample(R.string.mail, android.R.drawable.ic_menu_send, 0xff316799.toInt()),
        )
        val navigation = listOf(
            sample(R.string.maps, android.R.drawable.ic_dialog_map, 0xff266757.toInt()),
            sample(R.string.travel, android.R.drawable.ic_menu_directions, 0xff5e4c99.toInt()),
            sample(R.string.saved_places, android.R.drawable.btn_star_big_on, 0xff735423.toInt()),
        )
        val games = listOf(
            sample(R.string.puzzles, android.R.drawable.ic_menu_sort_by_size, 0xff65408c.toInt()),
            sample(R.string.arcade, android.R.drawable.ic_media_play, 0xff7b475a.toInt()),
        )
        val profile = listOf(
            sample(R.string.work_calendar, android.R.drawable.ic_menu_my_calendar, 0xff3859aa.toInt()),
            sample(R.string.work_notes, android.R.drawable.ic_menu_edit, 0xff785502.toInt()),
        )
        val groups = listOf(
            group("social", R.string.social, social), group("media", R.string.media, media),
            group("utilities", R.string.utilities, utilities), group("navigation", R.string.navigation, navigation),
            group("games", R.string.games, games), group("profile", R.string.other_profiles, profile),
        )
        return Route3UiSnapshot(groups.flatMap { it.second }, groups.map { it.first })
    }

    private fun group(key: String, label: Int, apps: List<Route3UiApp>) =
        Route3UiCategory(key, getString(label), apps.map { it.key }) to apps

    private fun sample(label: Int, glyph: Int, color: Int): Route3UiApp {
        val ground = GradientDrawable().apply { setColor(color); cornerRadius = dp(12).toFloat() }
        val foreground = getDrawable(glyph)?.mutate()?.apply { setTint(Color.WHITE) }
        val icon = if (foreground == null) ground else LayerDrawable(arrayOf(ground, foreground)).apply {
            setLayerInset(1, dp(9), dp(9), dp(9), dp(9))
            // ImageView's FIT_CENTER uses this intrinsic size and preserves equal tiles.
            setLayerSize(0, dp(48), dp(48))
        }
        return Route3UiApp(label, getString(label), icon)
    }

    private fun dp(value: Int) = (resources.displayMetrics.density * value + 0.5f).toInt()
}
