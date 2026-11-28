package dev.roy.applibrary

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import dev.roy.applibrary.lsp.FeatureConfig
import dev.roy.applibrary.lsp.route2.DrawerDemoPreferences
import dev.roy.applibrary.lsp.HookStatus
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.io.File
import java.util.concurrent.Executors

/**
 * Shelf Manager UI — Redesigned to strictly follow LuckyTool Reborn / KernelSU / Shark design specs:
 *
 * 1. Top Toolbar:
 *    - Right-aligned Power icon (`ic_power`, restart `com.android.launcher` scope via root/su)
 *      and Info icon (`ic_info_circle`, module & license dialog).
 *    - Large bold header title "Shelf" below the action bar row.
 * 2. Hero Status Card (24dp corner radius, clipped container):
 *    - Tonal background fill (`#D8DCE3` in Light, `#1B2230` in Dark, `#111824` in OLED Black when active).
 *    - Left column: Large bold status title ("模块已激活"), followed by Version, Root/Framework source,
 *      and live desktop process status (PID & Binder heartbeat via `ShelfStatusProvider`).
 *    - Bottom-right watermark: Oversized (104dp) thick-stroke Circle + Checkmark partially clipped by
 *      the card's bottom-right rounded corner, matching LuckyTool Reborn's signature hero card.
 * 3. Device & Environment Card (LuckyTool Reborn style):
 *    - Borderless rows with 24dp outline icon on the left + bold title + secondary subtitle:
 *      型号 (Device Model & Market Name), 系统 (Android SDK & ColorOS version), 版本 (Build ID / Display),
 *      plus expandable "更多设备与模块信息" revealing 模块包名, 作用域, 架构.
 * 4. Feature & Folder Return Threshold Card:
 *    - Master toggle switch ("启用仿 iOS 资源库").
 *    - Configurable Subfolder Return Time Threshold slider ("子文件夹回退时间阈值", 0s – 15s, default 5s):
 *      within threshold returns to open subfolder; beyond threshold closes subfolder and animates back
 *      to the outer category folder card.
 * 5. Theme & Appearance Card:
 *    - In-app Theme Mode selector (跟随系统 / 浅色模式 / 深色模式) + dedicated "深色模式 OLED 纯黑" toggle.
 */
class SettingsActivity : Activity() {

    private data class Palette(
        val isDark: Boolean,
        val isOled: Boolean,
        val pageBg: Int,
        val cardBg: Int,
        val heroActiveBg: Int,
        val heroPendingBg: Int,
        val heroInactiveBg: Int,
        val heroWatermarkStroke: Int,
        val textPrimary: Int,
        val textSecondary: Int,
        val divider: Int,
        val accent: Int,
        val danger: Int,
        val warning: Int,
        val pillBg: Int,
    )

    private lateinit var prefs: SharedPreferences
    private lateinit var palette: Palette
    private val uiHandler = Handler(Looper.getMainLooper())
    private val rootExecutor = Executors.newSingleThreadExecutor()
    private val debugExecutor = Executors.newSingleThreadExecutor()
    private var debugBusy = false
    private var pendingDebugExport: String? = null

    private companion object {
        const val DEBUG_EXPORT = 812
        const val DEBUG_EXPORT_STATE = "debug_export_pending"
    }

    // Views that update dynamically on status refresh
    private lateinit var heroCardContainer: FrameLayout
    private lateinit var heroStatusView: TextView
    private lateinit var heroVersionView: TextView
    private lateinit var heroRootFrameworkView: TextView
    private lateinit var heroDesktopStatusView: TextView
    private lateinit var heroWatermarkView: HeroCheckWatermarkView
    private lateinit var toggle: Switch
    private lateinit var saveHintView: TextView
    private lateinit var thresholdValueText: TextView
    private lateinit var thresholdSeekBar: SeekBar

    @Volatile
    private var xposedService: XposedService? = null
    private var syncingToggle = false
    private var syncFailed = false
    private var cachedRootSource: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingDebugExport = savedInstanceState?.getString(DEBUG_EXPORT_STATE)
        prefs = getSharedPreferences(FeatureConfig.GROUP, MODE_PRIVATE)
        palette = resolvePalette()
        applyWindowSystemBars(palette)
        buildContentView()

        runCatching {
            XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
                override fun onServiceBind(service: XposedService) {
                    xposedService = service
                    runOnUiThread {
                        pushToFramework()
                        refreshStatus()
                    }
                }

                override fun onServiceDied(service: XposedService) {
                    if (xposedService === service) xposedService = null
                    runOnUiThread { refreshStatus() }
                }
            })
        }
        detectRootSourceAsync()
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        pushToFramework()
        refreshStatus()
    }

    override fun onDestroy() {
        super.onDestroy()
        uiHandler.removeCallbacksAndMessages(null)
        debugExecutor.shutdown()
    }

    private fun resolvePalette(): Palette {
        val themeMode = prefs.getInt(FeatureConfig.KEY_THEME_MODE, 0) // 0=System, 1=Light, 2=Dark
        val oledBlack = prefs.getBoolean(FeatureConfig.KEY_OLED_BLACK, true)
        val nightMask = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val systemDark = nightMask == Configuration.UI_MODE_NIGHT_YES
        val isDark = when (themeMode) {
            1 -> false
            2 -> true
            else -> systemDark
        }
        return if (!isDark) {
            // Light mode — exact LuckyTool Reborn palette
            Palette(
                isDark = false,
                isOled = false,
                pageBg = Color.parseColor("#F5F6F8"),
                cardBg = Color.parseColor("#ECEEF2"),
                heroActiveBg = Color.parseColor("#D4D7DC"),
                heroPendingBg = Color.parseColor("#E5DEC9"),
                heroInactiveBg = Color.parseColor("#E2E4E9"),
                heroWatermarkStroke = Color.parseColor("#2B2E33"),
                textPrimary = Color.parseColor("#18191C"),
                textSecondary = Color.parseColor("#5E636B"),
                divider = Color.parseColor("#DCDFE6"),
                accent = Color.parseColor("#2563EB"),
                danger = Color.parseColor("#DC2626"),
                warning = Color.parseColor("#D97706"),
                pillBg = Color.parseColor("#E0E3E9"),
            )
        } else if (oledBlack) {
            // Dark mode with OLED Pure Black (#000000) enabled
            Palette(
                isDark = true,
                isOled = true,
                pageBg = Color.parseColor("#000000"),
                cardBg = Color.parseColor("#121316"),
                heroActiveBg = Color.parseColor("#1C2026"),
                heroPendingBg = Color.parseColor("#262116"),
                heroInactiveBg = Color.parseColor("#16171A"),
                heroWatermarkStroke = Color.parseColor("#D0D5DD"),
                textPrimary = Color.parseColor("#F3F4F6"),
                textSecondary = Color.parseColor("#9CA3AF"),
                divider = Color.parseColor("#23262D"),
                accent = Color.parseColor("#60A5FA"),
                danger = Color.parseColor("#F87171"),
                warning = Color.parseColor("#FBBF24"),
                pillBg = Color.parseColor("#1F2229"),
            )
        } else {
            // Standard Dark mode (KernelSU / Shark dark slate surface)
            Palette(
                isDark = true,
                isOled = false,
                pageBg = Color.parseColor("#0F1115"),
                cardBg = Color.parseColor("#1A1D24"),
                heroActiveBg = Color.parseColor("#252A34"),
                heroPendingBg = Color.parseColor("#2E281B"),
                heroInactiveBg = Color.parseColor("#20232B"),
                heroWatermarkStroke = Color.parseColor("#E2E8F0"),
                textPrimary = Color.parseColor("#F3F4F6"),
                textSecondary = Color.parseColor("#9CA3AF"),
                divider = Color.parseColor("#2B303C"),
                accent = Color.parseColor("#60A5FA"),
                danger = Color.parseColor("#F87171"),
                warning = Color.parseColor("#FBBF24"),
                pillBg = Color.parseColor("#282D38"),
            )
        }
    }

    private fun applyWindowSystemBars(p: Palette) {
        window.statusBarColor = p.pageBg
        window.navigationBarColor = p.pageBg
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        window.decorView.setBackgroundColor(p.pageBg)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val controller = window.insetsController
            val appearance = if (p.isDark) 0 else (
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                )
            controller?.setSystemBarsAppearance(
                appearance,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            )
        }
    }

    private fun rebuildTheme() {
        palette = resolvePalette()
        applyWindowSystemBars(palette)
        buildContentView()
        refreshStatus()
    }

    private fun buildContentView() {
        val p = palette
        // Read actual status bar height + display cutout inset so the top-right
        // Power & Info buttons never overlap the phone's status bar (Screenshot 2434 fix).
        val statusBarResId = resources.getIdentifier("status_bar_height", "dimen", "android")
        val fallbackStatusInset = if (statusBarResId > 0) resources.getDimensionPixelSize(statusBarResId) else dp(36)
        val topSafePadding = maxOf(fallbackStatusInset, dp(32)) + dp(10)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), topSafePadding, dp(18), dp(28))
            setOnApplyWindowInsetsListener { v, windowInsets ->
                val statusTop = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    windowInsets.getInsets(
                        android.view.WindowInsets.Type.statusBars() or
                            android.view.WindowInsets.Type.displayCutout()
                    ).top
                } else {
                    @Suppress("DEPRECATION")
                    windowInsets.systemWindowInsetTop
                }
                val navBottom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    windowInsets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
                } else {
                    @Suppress("DEPRECATION")
                    windowInsets.systemWindowInsetBottom
                }
                val resolvedTop = maxOf(statusTop, fallbackStatusInset, dp(32)) + dp(10)
                val resolvedBottom = maxOf(navBottom, dp(16)) + dp(20)
                v.setPadding(dp(18), resolvedTop, dp(18), resolvedBottom)
                windowInsets
            }
        }

        // 1. Top Action Bar Row (Right-aligned Power Button + Info Button, LuckyTool Reborn style)
        val topActionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(44),
            )
        }
        val powerBtn = createTopActionButton(R.drawable.ic_home, "打开系统桌面") {
            openSystemDesktop()
        }
        val infoBtn = createTopActionButton(R.drawable.ic_info_circle, "关于与说明") {
            showAboutDialog()
        }
        topActionRow.addView(powerBtn)
        topActionRow.addView(infoBtn)
        root.addView(topActionRow)

        // 2. Large Page Title ("Shelf")
        val pageTitle = TextView(this).apply {
            text = getString(R.string.app_name)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            setTextColor(p.textPrimary)
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(2)
                bottomMargin = dp(14)
                marginStart = dp(4)
            }
        }
        root.addView(pageTitle)

        // 3. Hero Status Banner Card (LuckyTool Reborn signature card with bottom-right clipped check circle)
        heroCardContainer = FrameLayout(this).apply {
            background = roundedRect(p.heroActiveBg, dpF(22))
            clipToOutline = true
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(14)
            }
        }

        val heroTextColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(92), dp(18))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        heroStatusView = TextView(this).apply {
            text = "模块已激活"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
            setTextColor(p.textPrimary)
            setTypeface(typeface, Typeface.BOLD)
        }
        heroVersionView = TextView(this).apply {
            text = "版本: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(p.textPrimary)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
        }
        heroRootFrameworkView = TextView(this).apply {
            text = "框架版本: Xposed API 102"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(p.textPrimary)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(2) }
        }
        heroDesktopStatusView = TextView(this).apply {
            text = "桌面作用域: 检测中..."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(p.textPrimary)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(2) }
        }

        heroTextColumn.addView(heroStatusView)
        heroTextColumn.addView(heroVersionView)
        heroTextColumn.addView(heroRootFrameworkView)
        heroTextColumn.addView(heroDesktopStatusView)

        heroWatermarkView = HeroCheckWatermarkView(this, p.heroWatermarkStroke).apply {
            layoutParams = FrameLayout.LayoutParams(dp(106), dp(106), Gravity.BOTTOM or Gravity.END).apply {
                rightMargin = -dp(14)
                bottomMargin = -dp(18)
            }
        }

        heroCardContainer.addView(heroTextColumn)
        heroCardContainer.addView(heroWatermarkView)
        root.addView(heroCardContainer)

        // 4. Device & System Info Card (LuckyTool Reborn style: borderless icon rows + expandable details)
        val deviceCard = createCardContainer()
        val marketName = getSystemProp("ro.vendor.oplus.market.name")
            .ifEmpty { getSystemProp("ro.oppo.market.name") }
        val modelText = if (marketName.isNotEmpty() && !marketName.equals(Build.MODEL, ignoreCase = true)) {
            "${Build.BRAND} ${Build.MODEL} $marketName"
        } else {
            "${Build.BRAND} ${Build.MODEL}"
        }
        val colorOsVer = getSystemProp("ro.build.version.oplusrom")
            .ifEmpty { getSystemProp("ro.build.version.opporom") }
            .ifEmpty { "ColorOS 17" }
        val systemText = "Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT}) · $colorOsVer"
        val buildDisplay = Build.DISPLAY.ifEmpty { Build.ID }

        deviceCard.addView(createLuckyInfoRow(R.drawable.ic_device_phone, "型号", modelText))
        deviceCard.addView(createLuckyInfoRow(R.drawable.ic_info_framework, "系统", systemText))
        deviceCard.addView(createLuckyInfoRow(R.drawable.ic_info_version, "版本", buildDisplay))

        // Expandable extra rows container
        val extraInfoContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        extraInfoContainer.addView(createLuckyInfoRow(R.drawable.ic_info_package, "模块包名", BuildConfig.APPLICATION_ID))
        extraInfoContainer.addView(createLuckyInfoRow(R.drawable.ic_info_scope, "作用域", AppLibraryModule.LAUNCHER_PACKAGE))
        extraInfoContainer.addView(createLuckyInfoRow(R.drawable.ic_info_source, "指令集与衍生来源", "${Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a"} · ONEXTBox (GPL-3.0)"))
        deviceCard.addView(extraInfoContainer)

        val expandHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(12), dp(4), dp(4))
            background = selectableItemBg()
            isClickable = true
        }
        val expandLabel = TextView(this).apply {
            text = "更多设备与模块信息"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(p.textSecondary)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val expandChevron = ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_down)
            imageTintList = ColorStateList.valueOf(p.textSecondary)
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
        }
        expandHeader.addView(expandLabel)
        expandHeader.addView(expandChevron)
        expandHeader.setOnClickListener {
            val expanding = extraInfoContainer.visibility != View.VISIBLE
            extraInfoContainer.visibility = if (expanding) View.VISIBLE else View.GONE
            expandLabel.text = if (expanding) "收起更多信息" else "更多设备与模块信息"
            expandChevron.animate().rotation(if (expanding) 180f else 0f).setDuration(180).start()
        }
        deviceCard.addView(expandHeader)
        root.addView(deviceCard)

        // 5. Feature Settings Card (Enable App Library + Subfolder Return Threshold Slider)
        val featureCard = createCardContainer()
        val switchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(8))
        }
        val switchIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_info_scope)
            imageTintList = ColorStateList.valueOf(p.textPrimary)
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                marginEnd = dp(14)
            }
        }
        val switchTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        switchTextCol.addView(TextView(this).apply {
            text = when {
                BuildConfig.ROUTE2_LIBRARY_BUILD -> "末页分类入口已隔离"
                BuildConfig.DRAWER_DEMO -> "开启一轮原生抽屉演示"
                else -> getString(R.string.settings_toggle)
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(p.textPrimary)
            setTypeface(typeface, Typeface.BOLD)
        })
        switchTextCol.addView(TextView(this).apply {
            text = when {
                BuildConfig.ROUTE2_LIBRARY_BUILD -> "这是无桌面 Hook 的隔离包，不提供末页入口；原有设置不会启用实验功能。"
                BuildConfig.DRAWER_DEMO -> "仅供你已自行选择的抽屉模式测试。先确认白条能正常回桌面，再加载作用域并关闭、开启此开关。只尝试 OEM 默认抽屉；分类、跟手、文件夹和返场尚未实现。历史版本曾导致无法回桌面，本版尚待真机验证。"
                else -> getString(R.string.settings_intro)
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(p.textSecondary)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(2) }
        })
        toggle = Switch(this).apply {
            isEnabled = !BuildConfig.ROUTE2_LIBRARY_BUILD
            isChecked = isEnabled && prefs.getBoolean(featurePreferenceKey(), false)
            tintSwitch(this, p)
            setOnCheckedChangeListener { _, checked ->
                if (!syncingToggle) saveFeatureState(checked)
            }
        }
        switchRow.addView(switchIcon)
        switchRow.addView(switchTextCol)
        switchRow.addView(toggle)
        featureCard.addView(switchRow)

        featureCard.addView(createHairlineDivider())

        // Subfolder Return Threshold setting row + SeekBar (0s - 15s)
        val currentThresholdMs = prefs.getLong(
            FeatureConfig.KEY_FOLDER_THRESHOLD_MS,
            FeatureConfig.DEFAULT_FOLDER_RETURN_THRESHOLD_MS,
        ).coerceIn(0L, 15_000L)
        val currentSec = (currentThresholdMs / 1000L).toInt()

        val thresholdHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(4))
        }
        val timerIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_timer)
            imageTintList = ColorStateList.valueOf(p.textPrimary)
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                marginEnd = dp(14)
            }
        }
        val thresholdTitleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        thresholdTitleCol.addView(TextView(this).apply {
            text = if (BuildConfig.DRAWER_DEMO) "子文件夹功能未接入此演示" else "子文件夹回退时间阈值"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            setTextColor(p.textPrimary)
            setTypeface(typeface, Typeface.BOLD)
        })
        thresholdTitleCol.addView(TextView(this).apply {
            text = if (BuildConfig.DRAWER_DEMO) "此演示不改变分类、文件夹、应用返场、Home 或概览。" else "阈值内退出应用回退至展开的子文件夹；超过阈值自动收起子文件夹并回退至外层分类卡片"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(p.textSecondary)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(2) }
        })
        thresholdValueText = TextView(this).apply {
            text = formatThresholdLabel(currentSec)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(p.accent)
            setTypeface(typeface, Typeface.BOLD)
            background = roundedRect(p.pillBg, dpF(10))
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        thresholdHeader.addView(timerIcon)
        thresholdHeader.addView(thresholdTitleCol)
        thresholdHeader.addView(thresholdValueText)
        featureCard.addView(thresholdHeader)

        thresholdSeekBar = SeekBar(this).apply {
            isEnabled = !BuildConfig.ROUTE2_LIBRARY_BUILD && !BuildConfig.DRAWER_DEMO
            max = 15
            progress = currentSec
            thumbTintList = ColorStateList.valueOf(p.accent)
            progressTintList = ColorStateList.valueOf(p.accent)
            progressBackgroundTintList = ColorStateList.valueOf(p.divider)
            setPadding(dp(36), dp(6), dp(12), dp(6))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    thresholdValueText.text = formatThresholdLabel(progress)
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {}

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    val sec = seekBar?.progress ?: 5
                    saveThresholdMs(sec * 1000L)
                }
            })
        }
        featureCard.addView(thresholdSeekBar)
        featureCard.addView(createHairlineDivider())
        featureCard.addView(TextView(this).apply {
            text = when {
                BuildConfig.ROUTE2_LIBRARY_BUILD -> "交互日志不可用（此包不注入桌面）"
                BuildConfig.ROUTE2_OBSERVE_ONLY -> "路线二原生观察 · 开始 / 导出（不接管滑动）"
                else -> "交互调试日志 · 开始 / 导出"
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(p.accent)
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(48)
            if (!BuildConfig.ROUTE2_LIBRARY_BUILD) setOnClickListener { showInteractionDebug() }
        })

        saveHintView = TextView(this).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(p.textSecondary)
            setPadding(dp(36), dp(4), 0, dp(2))
        }
        featureCard.addView(saveHintView)
        root.addView(featureCard)

        // 6. Theme & OLED Pure Black Card
        val themeCard = createCardContainer()
        val themeHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(10))
        }
        val themeIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_theme_palette)
            imageTintList = ColorStateList.valueOf(p.textPrimary)
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                marginEnd = dp(14)
            }
        }
        val themeTitleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        themeTitleCol.addView(TextView(this).apply {
            text = "界面主题与深色模式"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            setTextColor(p.textPrimary)
            setTypeface(typeface, Typeface.BOLD)
        })
        val currentThemeMode = prefs.getInt(FeatureConfig.KEY_THEME_MODE, 0)
        val segGroup = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = roundedRect(p.pillBg, dpF(12))
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        val modes = listOf(0 to "跟随系统", 1 to "浅色", 2 to "深色")
        for ((modeVal, modeLabel) in modes) {
            val selected = currentThemeMode == modeVal
            val chip = TextView(this).apply {
                text = modeLabel
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(if (selected) p.textPrimary else p.textSecondary)
                if (selected) setTypeface(typeface, Typeface.BOLD)
                background = if (selected) roundedRect(p.cardBg, dpF(10)) else null
                setPadding(dp(10), dp(5), dp(10), dp(5))
                setOnClickListener {
                    if (currentThemeMode != modeVal) {
                        prefs.edit().putInt(FeatureConfig.KEY_THEME_MODE, modeVal).apply()
                        rebuildTheme()
                    }
                }
            }
            segGroup.addView(chip)
        }
        themeHeaderRow.addView(themeIcon)
        themeHeaderRow.addView(themeTitleCol)
        themeHeaderRow.addView(segGroup)
        themeCard.addView(themeHeaderRow)

        themeCard.addView(createHairlineDivider())

        val oledRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(36), dp(10), 0, dp(2))
        }
        val oledTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        oledTextCol.addView(TextView(this).apply {
            text = "深色模式使用 OLED 纯黑背景"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTextColor(p.textPrimary)
            setTypeface(typeface, Typeface.BOLD)
        })
        oledTextCol.addView(TextView(this).apply {
            text = "在深色模式下将页面背景设为 #000000 纯黑，搭配高对比度暗灰卡片"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(p.textSecondary)
        })
        val oledSwitch = Switch(this).apply {
            isChecked = prefs.getBoolean(FeatureConfig.KEY_OLED_BLACK, true)
            tintSwitch(this, p)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean(FeatureConfig.KEY_OLED_BLACK, checked).apply()
                if (palette.isDark) rebuildTheme()
            }
        }
        oledRow.addView(oledTextCol)
        oledRow.addView(oledSwitch)
        themeCard.addView(oledRow)
        root.addView(themeCard)

        // 7. Support & Attribution Card (LuckyTool Reborn "支持开发" style)
        val supportCard = createCardContainer().apply {
            isClickable = true
            setOnClickListener { showAboutDialog() }
        }
        val supportRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        val heartIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_heart)
            imageTintList = ColorStateList.valueOf(p.textPrimary)
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                marginEnd = dp(14)
            }
        }
        val supportCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        supportCol.addView(TextView(this).apply {
            text = "关于与开源致谢"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(p.textPrimary)
            setTypeface(typeface, Typeface.BOLD)
        })
        supportCol.addView(TextView(this).apply {
            text = "ZechXavier / Shelf · 衍生自 MiToverG422/ONEXTBox (GPL-3.0)"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(p.textSecondary)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(2) }
        })
        val rightChevron = ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_right)
            imageTintList = ColorStateList.valueOf(p.textSecondary)
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
        }
        supportRow.addView(heartIcon)
        supportRow.addView(supportCol)
        supportRow.addView(rightChevron)
        supportCard.addView(supportRow)
        root.addView(supportCard)

        // 8. Footer Note
        val footerText = TextView(this).apply {
            text = if (BuildConfig.DRAWER_DEMO) "作用域仅限 com.android.launcher\n演示只允许已由用户选择的抽屉模式；先确认普通白条 Home 可用。" else "作用域仅限 com.android.launcher（系统桌面）\n支持 ColorOS 17 标准模式与抽屉模式"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(p.textSecondary)
            gravity = Gravity.CENTER_HORIZONTAL
            setLineSpacing(dpF(2), 1.0f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(8)
                bottomMargin = dp(12)
            }
        }
        root.addView(footerText)

        val scrollView = ScrollView(this).apply {
            setBackgroundColor(p.pageBg)
            isVerticalScrollBarEnabled = false
            addView(root)
        }
        setContentView(scrollView)
    }

    private fun formatThresholdLabel(seconds: Int): String =
        if (seconds <= 0) "立即收起 (0s)" else "${seconds} 秒"

    private fun showInteractionDebug() {
        if (debugBusy) return
        AlertDialog.Builder(this)
            .setTitle("交互调试日志")
            .setMessage("默认关闭。开始后回桌面复现问题，再回来点「停止并导出」。录制最多 5 分钟，仅保留最近 512 条交互事件；桌面进程重启会丢失。不录屏，不记录应用名、搜索内容，也不会自动上传。重新开始会覆盖上次记录。")
            .setPositiveButton("开始新录制") { _, _ -> runDebugAction(start = true) }
            .setNeutralButton("停止并导出") { _, _ -> runDebugAction(start = false) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun runDebugAction(start: Boolean) {
        if (debugBusy) return
        debugBusy = true
        debugExecutor.execute {
            val result = runCatching {
                if (start) { ShelfStatusProvider.startDebugCapture(); null }
                else ShelfStatusProvider.stopDebugCapture()
            }
            runOnUiThread {
                debugBusy = false
                if (isDestroyed || isFinishing) return@runOnUiThread
                result.onSuccess { report ->
                    if (start) Toast.makeText(this, "录制已开始，完成后回来导出", Toast.LENGTH_LONG).show()
                    else if (report != null && !report.contains("capture=0 ")) {
                        pendingDebugExport = report
                        try {
                            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                type = "text/plain"
                                addCategory(Intent.CATEGORY_OPENABLE)
                                putExtra(Intent.EXTRA_TITLE, "Shelf-interaction-debug.txt")
                            }, DEBUG_EXPORT)
                        } catch (_: android.content.ActivityNotFoundException) {
                            pendingDebugExport = null
                            Toast.makeText(this, "没有可用的文件保存界面", Toast.LENGTH_LONG).show()
                        }
                    } else Toast.makeText(this, "当前桌面进程没有录制记录", Toast.LENGTH_LONG).show()
                }.onFailure {
                    val message = when (it) {
                        is ShelfStatusProvider.MissingHeartbeat -> "尚无可用的桌面诊断连接；这不能判断 Home 窗口是否正常。"
                        is android.os.DeadObjectException -> "诊断连接在调用中断开。"
                        is ShelfStatusProvider.CommandRejected -> "桌面端未接受录制请求，可能功能已关闭或两端版本不同。"
                        else -> "诊断请求失败，不能据此判断桌面作用域未加载。"
                    }
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingDebugExport?.let { outState.putString(DEBUG_EXPORT_STATE, it) }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != DEBUG_EXPORT) return
        val report = pendingDebugExport
        pendingDebugExport = null
        val uri = data?.data
        if (resultCode != RESULT_OK || uri?.scheme != "content" || report == null) return
        debugExecutor.execute {
            val saved = runCatching {
                requireNotNull(contentResolver.openOutputStream(uri, "wt")).bufferedWriter(Charsets.UTF_8).use { it.write(report) }
            }.isSuccess
            runOnUiThread {
                if (!isDestroyed) Toast.makeText(this, if (saved) "调试日志已保存" else "未能保存日志，可重新导出", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun featurePreferenceKey() = if (BuildConfig.DRAWER_DEMO) DrawerDemoPreferences.ENABLED else FeatureConfig.KEY

    private fun saveFeatureState(checked: Boolean) {
        val revision = prefs.getLong(FeatureConfig.REVISION_KEY, 0L) + 1
        val editor = prefs.edit().putBoolean(featurePreferenceKey(), checked)
        if (BuildConfig.DRAWER_DEMO) {
            // Every explicit enable emits a new invitation. Replaying preferences never increments it.
            if (checked) editor.putLong(DrawerDemoPreferences.ARM, prefs.getLong(DrawerDemoPreferences.ARM, 0L) + 1L)
        } else editor.putBoolean(FeatureConfig.READY_KEY, true).putLong(FeatureConfig.REVISION_KEY, revision)
        editor.commit()
        if (!pushToFramework()) {
            syncFailed = true
        }
        if (BuildConfig.DRAWER_DEMO && !checked) Toast.makeText(this,
            "已请求关闭本轮。仍在运行的旧版注入不会因更新卸载；必要时到框架重新加载作用域。", Toast.LENGTH_LONG).show()
        refreshStatus()
    }

    private fun saveThresholdMs(thresholdMs: Long) {
        val revision = prefs.getLong(FeatureConfig.REVISION_KEY, 0L) + 1
        prefs.edit()
            .putLong(FeatureConfig.KEY_FOLDER_THRESHOLD_MS, thresholdMs)
            .putBoolean(FeatureConfig.READY_KEY, true)
            .putLong(FeatureConfig.REVISION_KEY, revision)
            .commit()
        if (!pushToFramework()) {
            syncFailed = true
        }
        Toast.makeText(
            this,
            "回退阈值已设为 ${thresholdMs / 1000L} 秒",
            Toast.LENGTH_SHORT,
        ).show()
        refreshStatus()
    }

    private fun pushToFramework(): Boolean {
        // Never re-send a persisted enabled=true to an older host process during recovery.
        if (BuildConfig.ROUTE2_LIBRARY_BUILD) return false
        val service = xposedService ?: run {
            syncFailed = true
            return false
        }
        val pushed = runCatching {
            val remote = service.getRemotePreferences(if (BuildConfig.DRAWER_DEMO) DrawerDemoPreferences.GROUP else FeatureConfig.GROUP)
            val editor = remote.edit()
            if (BuildConfig.DRAWER_DEMO) {
                editor.putBoolean(DrawerDemoPreferences.ENABLED, prefs.getBoolean(DrawerDemoPreferences.ENABLED, false))
                    .putLong(DrawerDemoPreferences.ARM, prefs.getLong(DrawerDemoPreferences.ARM, 0L))
                return@runCatching editor.commit()
            }
            FeatureConfig.pushEntries(
                checked = prefs.getBoolean(FeatureConfig.KEY, false),
                revision = prefs.getLong(FeatureConfig.REVISION_KEY, 0L),
                thresholdMs = prefs.getLong(
                    FeatureConfig.KEY_FOLDER_THRESHOLD_MS,
                    FeatureConfig.DEFAULT_FOLDER_RETURN_THRESHOLD_MS,
                ),
            ).forEach { (key, value) ->
                when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Long -> editor.putLong(key, value)
                    else -> error("Unsupported push value type: ${value.javaClass.name}")
                }
            }
            editor.commit()
        }.getOrDefault(false)
        syncFailed = !pushed
        return pushed
    }

    private fun remotePrefsOrNull(): SharedPreferences? {
        val service = xposedService ?: return null
        return runCatching { service.getRemotePreferences(if (BuildConfig.DRAWER_DEMO) DrawerDemoPreferences.GROUP else FeatureConfig.GROUP) }.getOrNull()
    }

    private fun refreshStatus() {
        val p = palette
        if (BuildConfig.ROUTE2_LIBRARY_BUILD) {
            // This is a binary property. A framework link or cached binder cannot prove Home works,
            // nor establish which module code an already running launcher loaded before an update.
            heroCardContainer.background = roundedRect(p.heroInactiveBg, dpF(22))
            heroWatermarkView.updateStrokeColor(withAlpha(p.textSecondary, 110))
            heroStatusView.text = "路线二已隔离"
            heroVersionView.text = "版本: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
            heroRootFrameworkView.text = "本包不注册任何桌面 Hook"
            heroDesktopStatusView.text = "不监测桌面心跳；此页面不能确认旧进程是否已退出或 Home 是否恢复。"
            saveHintView.text = "已保存的偏好保持不变，不向框架同步。"
            return
        }
        if (BuildConfig.DRAWER_DEMO) {
            val remote = remotePrefsOrNull()
            val requested = prefs.getBoolean(DrawerDemoPreferences.ENABLED, false)
            syncingToggle = true
            try { if (::toggle.isInitialized) toggle.isChecked = requested } finally { syncingToggle = false }
            val snapshot = ShelfStatusProvider.querySnapshotBundle()
            heroCardContainer.background = roundedRect(p.heroPendingBg, dpF(22))
            heroWatermarkView.updateStrokeColor(withAlpha(p.warning, 110))
            heroStatusView.text = "抽屉模式单轮演示 · 尚未验收"
            heroVersionView.text = "版本: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
            heroRootFrameworkView.text = "仅请求 OEM 默认抽屉；标准模式不自动切换"
            val detail = snapshot.getString(ShelfStatusProvider.EXTRA_DETAIL, "").orEmpty()
            heroDesktopStatusView.text = if (snapshot.getBoolean(ShelfStatusProvider.EXTRA_ALIVE) &&
                snapshot.getString(ShelfStatusProvider.EXTRA_STATUS) == "drawer_demo") detail else
                "尚无本演示的有效诊断上报；安装替换不等于旧进程已重载。"
            saveHintView.text = when {
                !requested -> "本轮关闭；旧版已注入作用域仍须在框架中重新加载。"
                syncFailed || remote == null -> "邀请尚未确认同步，请检查框架连接；不据此报告激活。"
                else -> "已发送单轮邀请。若作用域刚重新加载，先关闭再开启；界面不证明首次 Home 或画面呈现。"
            }
            return
        }
        val remote = remotePrefsOrNull()
        val serviceBound = xposedService != null
        val switchOn = remote?.getBoolean(FeatureConfig.KEY, prefs.getBoolean(FeatureConfig.KEY, false))
            ?: prefs.getBoolean(FeatureConfig.KEY, false)

        syncingToggle = true
        try {
            if (::toggle.isInitialized) toggle.isChecked = switchOn
        } finally {
            syncingToggle = false
        }

        // Query live Binder heartbeat from ShelfStatusProvider
        val snapshot = ShelfStatusProvider.querySnapshotBundle()
        val launcherAlive = snapshot.getBoolean(ShelfStatusProvider.EXTRA_ALIVE, false)
        val launcherPid = snapshot.getInt(ShelfStatusProvider.EXTRA_PID, -1)
        val liveStatus = snapshot.getString(ShelfStatusProvider.EXTRA_STATUS, null)
            ?: remote?.getString(FeatureConfig.STATUS_KEY, null)
            ?: prefs.getString(FeatureConfig.STATUS_KEY, null)
        val liveDetail = snapshot.getString(ShelfStatusProvider.EXTRA_DETAIL, "")
            ?.takeIf { it.isNotEmpty() }
            ?: remote?.getString(FeatureConfig.STATUS_DETAIL_KEY, "")
            ?: prefs.getString(FeatureConfig.STATUS_DETAIL_KEY, "")
            ?: ""
        val liveTime = snapshot.getLong(ShelfStatusProvider.EXTRA_TIME, 0L)
            .takeIf { it > 0L }
            ?: remote?.getLong(FeatureConfig.STATUS_TIME_KEY, 0L)
            ?: prefs.getLong(FeatureConfig.STATUS_TIME_KEY, 0L)
        val activeLauncherEnabled = snapshot.getBoolean(ShelfStatusProvider.EXTRA_ENABLED, switchOn)

        // Determine if switch changed since launcher process last initialized
        val pendingRestart = launcherAlive && (
            (switchOn && liveStatus == FeatureConfig.STATUS_DISABLED) ||
                (!switchOn && liveStatus == FeatureConfig.STATUS_INSTALLED) ||
                (activeLauncherEnabled != switchOn)
            )

        // Effective status: if XposedService is bound and switch is on, module is active in framework
        val effectiveStatus = when {
            liveStatus != null -> liveStatus
            serviceBound && switchOn -> FeatureConfig.STATUS_INSTALLED
            serviceBound && !switchOn -> FeatureConfig.STATUS_DISABLED
            else -> null
        }

        val dotState = HookStatus.dot(effectiveStatus, alive = launcherAlive || serviceBound, pendingRestart = pendingRestart)
        val heroBgColor = when (dotState) {
            HookStatus.Dot.GREEN -> p.heroActiveBg
            HookStatus.Dot.AMBER -> p.heroPendingBg
            HookStatus.Dot.RED -> p.heroPendingBg
            HookStatus.Dot.GREY -> p.heroInactiveBg
        }
        heroCardContainer.background = roundedRect(heroBgColor, dpF(22))

        val frameworkName = runCatching { xposedService?.frameworkName }.getOrNull() ?: "Vector / LSPosed"
        val apiVer = runCatching { xposedService?.apiVersion }.getOrNull() ?: 102
        val rootInfo = cachedRootSource ?: "Root / Xposed"

        heroStatusView.text = when {
            pendingRestart -> "待重启作用域"
            effectiveStatus == FeatureConfig.STATUS_INSTALLED && launcherAlive -> "模块已激活"
            effectiveStatus == FeatureConfig.STATUS_INSTALLED && serviceBound -> "模块已激活"
            effectiveStatus == FeatureConfig.STATUS_DISABLED -> "模块未启用"
            effectiveStatus == FeatureConfig.STATUS_UNAVAILABLE -> "环境不兼容"
            serviceBound -> "模块已就绪"
            else -> "模块未激活"
        }
        heroVersionView.text = "版本: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
        heroRootFrameworkView.text = "Root与框架: $rootInfo · $frameworkName (API $apiVer)"
        heroDesktopStatusView.text = when {
            pendingRestart && launcherAlive -> "桌面作用域: 配置已更改；若需重新加载，请在 LSPosed / Vector 中手动重启作用域 (PID $launcherPid)"
            launcherAlive && effectiveStatus == FeatureConfig.STATUS_INSTALLED -> "桌面作用域: 运行中 (PID $launcherPid · 实时心跳正常)"
            launcherAlive && effectiveStatus == FeatureConfig.STATUS_DISABLED -> "桌面作用域: 已连接 (PID $launcherPid · 开关关闭)"
            serviceBound && switchOn -> "桌面作用域: 框架已就绪；右上角仅发送系统 HOME 请求"
            !switchOn -> "桌面作用域: 资源库开关未开启"
            else -> HookStatus.text(effectiveStatus, liveDetail, liveTime, launcherAlive, launcherPid, pendingRestart)
        }

        val watermarkColor = when (dotState) {
            HookStatus.Dot.GREEN -> p.heroWatermarkStroke
            HookStatus.Dot.AMBER -> p.warning
            HookStatus.Dot.RED -> p.danger
            HookStatus.Dot.GREY -> withAlpha(p.textSecondary, 110)
        }
        heroWatermarkView.updateStrokeColor(watermarkColor)

        var saveStatus = getString(if (switchOn) R.string.settings_saved_on else R.string.settings_saved_off)
        if (syncFailed && !serviceBound) {
            saveStatus += "\n" + getString(R.string.settings_sync_failed)
        }
        saveHintView.text = saveStatus
    }

    /**
     * Detect Root manager (KernelSU / APatch / Magisk) asynchronously without blocking the UI thread.
     */
    private fun detectRootSourceAsync() {
        rootExecutor.execute {
            val ksuVer = getSystemProp("ro.ksu.version")
            val detected = when {
                ksuVer.isNotEmpty() -> "KernelSU ($ksuVer)"
                File("/data/adb/ksu").exists() -> "KernelSU"
                File("/data/adb/ap").exists() -> "APatch"
                File("/data/adb/magisk").exists() -> "Magisk"
                else -> {
                    val suVer = runCatching {
                        val proc = ProcessBuilder("su", "-v").redirectErrorStream(true).start()
                        val out = proc.inputStream.bufferedReader().readLine()?.trim().orEmpty()
                        proc.waitFor()
                        out
                    }.getOrDefault("")
                    when {
                        suVer.contains("KernelSU", ignoreCase = true) -> suVer
                        suVer.contains("MAGISK", ignoreCase = true) -> suVer
                        suVer.isNotEmpty() -> "Root ($suVer)"
                        else -> "Root (su)"
                    }
                }
            }
            cachedRootSource = detected
            uiHandler.post { refreshStatus() }
        }
    }

    /** Sends Android's regular HOME intent. A successful call only means the request was sent. */
    private fun openSystemDesktop() {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        when (SystemHomeAction.send { startActivity(homeIntent) }) {
            SystemHomeAction.Result.REQUEST_SENT -> Toast.makeText(
                this,
                "已发送系统 HOME 请求；这不代表原生桌面窗口已就绪。若需管理或重启 LSPosed / Vector 作用域，请到框架管理器手动操作。",
                Toast.LENGTH_LONG,
            ).show()
            SystemHomeAction.Result.LAUNCH_FAILED -> Toast.makeText(
                this, "系统 HOME 请求未能启动。", Toast.LENGTH_LONG,
            ).show()
        }
    }


    private fun showAboutDialog() {
        val msg = buildString {
            appendLine("Shelf v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("包名：${BuildConfig.APPLICATION_ID}")
            appendLine("作用域：${AppLibraryModule.LAUNCHER_PACKAGE}")
            appendLine()
            appendLine(if (BuildConfig.DRAWER_DEMO) "1. 此包仅在用户已经选择的抽屉模式下，做一轮末页手势之后的 OEM 默认抽屉请求。" else "1. 桌面最后一页继续左滑即可进入仿 iOS 资源库，同时支持标准模式与抽屉模式。")
            appendLine(if (BuildConfig.DRAWER_DEMO) "2. 首次 Home、实际呈现和稳定性尚待验证；分类、文件夹与返场未接入。历史功能原型曾导致无法回桌面，关闭后旧作用域仍须由框架重新加载。" else "2. 支持子文件夹动态回退时间阈值：阈值内退出应用回退至展开的子文件夹；超时自动收起子文件夹并回退至外层分类卡片。")
            appendLine("3. 许可证与来源：独立衍生自 MiToverG422/ONEXTBox (GPL-3.0, commit 0e7eaaa)。")
        }
        AlertDialog.Builder(this)
            .setTitle("关于 Shelf")
            .setMessage(msg.trim())
            .setPositiveButton("确定", null)
            .show()
    }

    // ---- UI Component Helpers ----

    private fun createTopActionButton(iconRes: Int, contentDesc: String, onClick: () -> Unit): FrameLayout {
        val p = palette
        return FrameLayout(this).apply {
            contentDescription = contentDesc
            isClickable = true
            isFocusable = true
            background = RippleDrawable(
                ColorStateList.valueOf(withAlpha(p.textPrimary, 28)),
                null,
                roundedRect(Color.WHITE, dpF(20)),
            )
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                marginStart = dp(6)
            }
            val icon = ImageView(this@SettingsActivity).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(p.textPrimary)
                layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
            }
            addView(icon)
            setOnClickListener { onClick() }
        }
    }

    private fun createCardContainer(): LinearLayout {
        val p = palette
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedRect(p.cardBg, dpF(22))
            setPadding(dp(18), dp(14), dp(18), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(14)
            }
        }
    }

    private fun createLuckyInfoRow(iconRes: Int, label: String, value: String): LinearLayout {
        val p = palette
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(9), dp(2), dp(9))
            val icon = ImageView(this@SettingsActivity).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(p.textPrimary)
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                    marginEnd = dp(16)
                }
            }
            val textCol = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            textCol.addView(TextView(this@SettingsActivity).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                setTextColor(p.textPrimary)
                setTypeface(typeface, Typeface.BOLD)
            })
            textCol.addView(TextView(this@SettingsActivity).apply {
                text = value
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setTextColor(p.textSecondary)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(2) }
            })
            addView(icon)
            addView(textCol)
        }
    }

    private fun createHairlineDivider(): View = View(this).apply {
        setBackgroundColor(palette.divider)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(1),
        ).apply {
            topMargin = dp(6)
            bottomMargin = dp(6)
        }
    }

    private fun roundedRect(fillColor: Int, radiusPx: Float): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(fillColor)
    }

    private fun selectableItemBg(): RippleDrawable = RippleDrawable(
        ColorStateList.valueOf(withAlpha(palette.textPrimary, 20)),
        null,
        roundedRect(Color.WHITE, dpF(12)),
    )

    private fun tintSwitch(sw: Switch, p: Palette) {
        val states = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf(-android.R.attr.state_checked),
        )
        sw.thumbTintList = ColorStateList(
            states,
            intArrayOf(p.accent, p.textSecondary),
        )
        sw.trackTintList = ColorStateList(
            states,
            intArrayOf(withAlpha(p.accent, 110), p.divider),
        )
    }

    private fun getSystemProp(key: String): String = runCatching {
        val clazz = Class.forName("android.os.SystemProperties")
        val getMethod = clazz.getDeclaredMethod("get", String::class.java, String::class.java)
        (getMethod.invoke(null, key, "") as? String)?.trim().orEmpty()
    }.getOrDefault("")

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun dpF(v: Int): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics)

    /**
     * Custom canvas view drawing LuckyTool Reborn's signature thick-stroke Circle + Checkmark
     * partially clipped at the bottom-right corner of the Hero Status Card.
     */
    private class HeroCheckWatermarkView(context: Context, initialColor: Int) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = initialColor
        }
        private val checkPath = Path()

        fun updateStrokeColor(newColor: Int) {
            if (paint.color != newColor) {
                paint.color = newColor
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val stroke = w * 0.082f
            paint.strokeWidth = stroke
            val cx = w * 0.52f
            val cy = h * 0.52f
            val radius = (minOf(w, h) - stroke * 1.6f) * 0.44f
            canvas.drawCircle(cx, cy, radius, paint)

            checkPath.reset()
            checkPath.moveTo(cx - radius * 0.42f, cy + radius * 0.02f)
            checkPath.lineTo(cx - radius * 0.10f, cy + radius * 0.34f)
            checkPath.lineTo(cx + radius * 0.46f, cy - radius * 0.26f)
            canvas.drawPath(checkPath, paint)
        }
    }
}
