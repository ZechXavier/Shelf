package dev.roy.shelf.preview

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.WindowInsets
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
        }, insetPolicy = Route3InsetPolicy.ParentManaged)
        page = content
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            addView(header(R.string.preview_title, 27f, heading = true))
            addView(header(R.string.preview_description, 13f, heading = false))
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

    private fun header(caption: Int, size: Float, heading: Boolean) = TextView(this).apply {
        setText(caption)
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
        return Route3UiSnapshot(utilities + media, listOf(
            Route3UiCategory("utilities", getString(R.string.utilities), utilities.map { it.key }),
            Route3UiCategory("media", getString(R.string.media), media.map { it.key }),
        ))
    }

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
