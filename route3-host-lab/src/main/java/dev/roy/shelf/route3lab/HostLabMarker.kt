package dev.roy.shelf.route3lab

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import dev.roy.applibrary.lsp.route3.catalog.CatalogCategory
import android.os.Handler
import android.os.Process
import android.content.pm.LauncherApps
import android.os.ResultReceiver
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import dev.roy.applibrary.lsp.route3.Route3AppLaunch
import dev.roy.applibrary.lsp.route3.Route3Session
import dev.roy.applibrary.lsp.route3.catalog.CatalogAppKey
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

/** Explicit page lifetime. Native Launcher retains navigation and workspace ownership. */
internal class HostLabPanel private constructor(
    private val activity: Activity,
    private val host: Route3StandardHostRead,
    private val baseline: Route3StandardHostRead.Evidence,
    private val main: Handler,
    private val onClosed: (HostLabPanel) -> Unit,
    private val reply: ResultReceiver?,
) {
    private val slot = baseline.slot
    private var panel: Panel? = null
    private var catalog: Route3CatalogPageBinding? = null
    private var launching = false
    var closed = false
        private set

    private fun current() = !closed && !activity.isDestroyed &&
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

    private fun start(): Boolean {
        var mounted = false
        try {
            val ticket = lease.mount {
                val binding = Route3CatalogPageBinding(activity, Process.myUserHandle(),
                    Route3ContentStrings("搜索应用", "取消", "返回分类", "没有匹配的应用", "正在搜索…", "打开分类"),
                    Route3CatalogPageBinding.Labels("没有可见应用", "正在读取应用…", "应用目录不可用") { category ->
                        when (category) {
                            CatalogCategory.Social -> "社交"
                            CatalogCategory.Media -> "影像与影音"
                            CatalogCategory.Productivity -> "效率工具"
                            CatalogCategory.Navigation -> "地图与导航"
                            CatalogCategory.News -> "新闻"
                            CatalogCategory.Games -> "游戏"
                            CatalogCategory.Accessibility -> "无障碍"
                            CatalogCategory.Other -> "其他应用"
                            CatalogCategory.OtherProfiles -> "其他资料空间"
                        }
                    },
                    nativeColors = Route3ColorOsPaletteRead.read(activity),
                    nativeSearch = Route3ColorOsSearchGlyphRead.read(activity),
                    onPress = { tap, _ -> launch(tap) })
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

    fun owns(owner: Activity) = activity === owner && !closed

    fun handleBack(): Boolean {
        if (!current()) return false
        val insets = activity.window.peekDecorView()?.rootWindowInsets ?: return false
        if (insets.isVisible(WindowInsets.Type.ime())) {
            activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(baseline.window as android.os.IBinder, 0)
            return true
        }
        when (catalog?.handleBack()) {
            Route3Session.Navigation.CloseSearch, Route3Session.Navigation.CloseFolder -> Unit
            else -> close()
        }
        return true
    }

    private fun launch(tap: Route3AppLaunch.Tap<CatalogAppKey>) {
        val authority = tap.takeAuthority() ?: return
        if (launching || !current()) return
        val launcher = activity.getSystemService(LauncherApps::class.java) ?: return
        launching = true
        try {
            if (!authority() || !current()) return
            val key = tap.key
            launcher.startMainActivity(key.component, key.user, null, null)
            close()
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(activity, "应用已不可用，请刷新资源库", Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            Toast.makeText(activity, "系统拒绝打开该应用或用户资料", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            close()
        } finally { launching = false }
    }

    fun close() {
        if (closed) return
        closed = true
        try { panel?.retire() } finally {
            try { lease.dispose() } finally {
                panel = null
                val old = catalog
                catalog = null
                try { old?.close() } finally {
                    reply?.send(3, null)
                    onClosed(this)
                }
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
            val colors = Route3ColorOsPaletteRead.read(context)
            setBackgroundColor(colors?.surface ?: 0xff202124.toInt())
            val header = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPaddingRelative(dp(context, 16), 0, dp(context, 8), 0)
                addView(TextView(context).apply {
                    text = "应用资源库"
                    setTextColor(colors?.text ?: 0xffffffff.toInt())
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
            if (retired) return
            retired = true
            main.removeCallbacks(cancel)
            val focused = findFocus()
            if (focused != null) {
                if (hasWindowFocus()) context.getSystemService(InputMethodManager::class.java)
                    ?.hideSoftInputFromWindow(windowToken, 0)
                focused.clearFocus()
            }
            visibility = GONE
        }
    }

    companion object {
        fun open(activity: Activity, main: Handler,
                 onClosed: (HostLabPanel) -> Unit, reply: ResultReceiver?): HostLabPanel? {
            return try {
                val host = Route3StandardHostRead.bindForLab(activity) ?: return null
                val baseline = host.read() ?: return null
                val panel = HostLabPanel(activity, host, baseline, main, onClosed, reply)
                if (panel.start()) panel else null
            } catch (_: Exception) { null } catch (_: LinkageError) { null }
        }

        private fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density + 0.5f).toInt()
    }
}
