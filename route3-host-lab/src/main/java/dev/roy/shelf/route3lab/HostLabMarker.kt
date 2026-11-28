package dev.roy.shelf.route3lab

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Handler
import android.os.Process
import android.os.SystemClock
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import dev.roy.applibrary.lsp.route3.Route3ColorOsPaletteRead
import dev.roy.applibrary.lsp.route3.Route3ColorOsSearchGlyphRead
import dev.roy.applibrary.lsp.route3.Route3StandardHostRead
import dev.roy.applibrary.lsp.route3.Route3SurfaceLease
import dev.roy.applibrary.lsp.route3.catalog.Route3CatalogPageBinding
import dev.roy.applibrary.lsp.route3.ui.Route3ContentStrings

/** Explicit, time-limited demo; no OEM event interception, app launch, model or mode writes. */
internal class HostLabPanel private constructor(
    private val activity: Activity,
    private val host: Route3StandardHostRead,
    private val baseline: Route3StandardHostRead.Evidence,
    private val main: Handler,
    private val onClosed: (HostLabPanel) -> Unit,
) {
    private val slot = baseline.slot
    private var panel: Panel? = null
    private var catalog: Route3CatalogPageBinding? = null
    private var deadline = 0L
    private val expiry = Runnable { close() }
    var closed = false
        private set

    private fun current() = !closed && SystemClock.uptimeMillis() < deadline && !activity.isDestroyed &&
        !activity.isFinishing && slot.hasWindowFocus() && slot.isAttachedToWindow && slot.windowToken === baseline.window &&
        activity.window.peekDecorView() === slot.rootView

    private val lease = Route3SurfaceLease(object : Route3SurfaceLease.Slot<Panel> {
        override fun usable() = current() && host.read()?.sameOwnerAndSequence(baseline) == true
        override fun parentOf(view: Panel) = when {
            view.parent === slot -> Route3SurfaceLease.Parent.Slot
            view.parent == null -> Route3SurfaceLease.Parent.Detached
            else -> Route3SurfaceLease.Parent.Other
        }

        override fun attach(view: Panel) = slot.addView(view, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        override fun detach(view: Panel) { if (view.parent === slot) slot.removeView(view) }
        override fun hide(view: Panel) { if (view.parent === slot) view.retire() }
    }, ::current)

    private fun start(resources: Resources): Boolean {
        deadline = SystemClock.uptimeMillis() + LabRequest.VISIBLE_MS
        var mounted = false
        try {
            if (!main.postAtTime(expiry, deadline)) return false
            val ticket = lease.mount {
                val binding = Route3CatalogPageBinding(activity, Process.myUserHandle(),
                    Route3ContentStrings("搜索应用", "取消", "返回分类", "没有匹配的应用", "正在搜索…", "打开分类"),
                    Route3CatalogPageBinding.Labels("没有可见应用", "正在读取应用…", "应用目录不可用", resources),
                    nativeColors = Route3ColorOsPaletteRead.read(activity),
                    nativeSearch = Route3ColorOsSearchGlyphRead.read(activity),
                    onPress = { _, _ -> Toast.makeText(activity, "Demo 暂不启动应用", Toast.LENGTH_SHORT).show() })
                catalog = binding
                Panel(activity, binding, ::close, main).also { panel = it }
            } ?: return false
            if (lease.current(ticket) !== panel || !current()) return false
            // The explicit lab request, not a fake terminal gesture, opens this surface.
            catalog?.onCommitted { current() && panel?.parent === slot }
            mounted = current() && panel?.parent === slot
            return mounted
        } finally { if (!mounted) close() }
    }

    fun close() {
        if (closed) return
        closed = true
        main.removeCallbacks(expiry)
        try { panel?.retire() } finally {
            try { lease.dispose() } finally {
                panel = null
                val old = catalog
                catalog = null
                try { old?.close() } finally { onClosed(this) }
            }
        }
    }

    private class Panel(context: Context, catalog: Route3CatalogPageBinding,
                        private val dismiss: () -> Unit, private val main: Handler) : LinearLayout(context) {
        private val cancel = Runnable(dismiss)
        private var retired = false
        init {
            orientation = VERTICAL
            isFocusableInTouchMode = true
            setBackgroundColor(0xff203a56.toInt())
            val header = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPaddingRelative(dp(context, 16), 0, dp(context, 8), 0)
                addView(TextView(context).apply {
                    text = "Shelf 桌面 Demo"
                    setTextColor(0xffffffff.toInt())
                    textSize = 14f
                }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                addView(Button(context).apply {
                    text = "关闭"
                    minHeight = dp(context, 48)
                    setOnClickListener { dismiss() }
                })
            }
            addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(catalog.view, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
            // Keep input focus away from EditText on open; do not call requestFocus on Launcher.
            descendantFocusability = FOCUS_BEFORE_DESCENDANTS
        }

        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            if (!hasWindowFocus) retireLater()
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            retireLater()
        }

        override fun onConfigurationChanged(newConfig: Configuration) {
            super.onConfigurationChanged(newConfig)
            retireLater()
        }

        private fun retireLater() {
            if (retired) return
            retire()
            main.post(cancel) // Don't remove an ancestor inside framework layout/dispatch.
        }

        fun retire() {
            retired = true
            main.removeCallbacks(cancel)
            visibility = GONE
        }
    }

    companion object {
        fun open(activity: Activity, main: Handler, resources: Resources,
                 onClosed: (HostLabPanel) -> Unit): HostLabPanel? {
            return try {
                val host = Route3StandardHostRead.bindForLab(activity) ?: return null
                val baseline = host.read() ?: return null
                val panel = HostLabPanel(activity, host, baseline, main, onClosed)
                if (panel.start(resources)) panel else null
            } catch (_: Exception) { null } catch (_: LinkageError) { null }
        }

        private fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density + 0.5f).toInt()
    }
}
