package dev.roy.applibrary

import android.app.Activity
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import dev.roy.applibrary.lsp.FeatureConfig
import dev.roy.applibrary.lsp.HookStatus
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper

/**
 * Minimal settings page: one switch + explanation. No Compose, no COUI.
 *
 * v1.0.2 root-cause fix: libxposed API 102 RemotePreferences live in the
 * framework daemon's database, NOT in the module app's local shared_prefs
 * XML file (that file is only a cache). v1.0.0/v1.0.1 only wrote the local
 * file, so the hook side (XposedModule.getRemotePreferences) always read
 * "off" and the hook-side status report never reached this page either —
 * both symptoms, one cause. This page now pushes every switch change to
 * the daemon through XposedService.getRemotePreferences("lsp_features")
 * (same group/key/READY/revision handshake as upstream ONEXTBox's
 * ModernXposedPreferenceSync), and reads the hook status + framework-side
 * switch value back from the daemon.
 *
 * v1.0.3: LuckyTool Reborn-style visuals, system light/dark aware (values /
 * values-night, OLED pure black #000000 in dark mode, #F2F2F7 page + white
 * cards in light mode, ~24dp card corners, blue accent). Visual layer only:
 * all copy, switch behaviour, sync and status logic are unchanged from
 * v1.0.2. The hero card keeps the two status lines ("桌面端状态" /
 * "框架侧开关") and the version chip; the small status dot is now the big
 * check circle on the right of the hero card (ring + check coloured by
 * hook status: blue = installed, red = error, grey = not reported yet).
 * Manifest sets android:forceDarkAllowed="false" so the system never
 * force-darks these explicit colours; the activity has no configChanges,
 * so it is recreated on a light/dark switch and re-resolves the night
 * resources.
 *
 * v1.0.2: branded "Shelf" (app label Shelf, adaptive icon, hero status card
 * + Shark-style info rows, #0E0E0E / #1C1C1E palette, 20dp cards). The sync
 * and status logic from v1.0.1 is unchanged, only the presentation.
 *
 * v1.0.1: KernelSU Manager-style dark card UI (hardcoded colors, no
 * night-mode dependency, no CardView/Material dependency). Layout only;
 * all copy and behaviour are unchanged from v1.0.0.
 */
class SettingsActivity : Activity() {
    private lateinit var prefs: SharedPreferences
    private lateinit var statusView: TextView
    private lateinit var heroStatusView: TextView
    private lateinit var hookStatusView: TextView
    private lateinit var statusCircle: TextView
    private lateinit var frameworkSwitchView: TextView
    private lateinit var toggle: Switch

    /** Bound framework service; null until XposedServiceHelper delivers it. */
    @Volatile
    private var xposedService: XposedService? = null

    /** True while refreshStatus() sets the toggle programmatically. */
    private var syncingToggle = false

    /** True when the last push to the daemon failed (shown in the status area). */
    private var syncFailed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(FeatureConfig.GROUP, MODE_PRIVATE)
        window.decorView.setBackgroundColor(resColor(R.color.shelf_page_bg))

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(16))
        }

        // 1. Page title (outside any card, LuckyTool-style): Shelf + subtitle.
        root.addView(text(getString(R.string.app_name), 28f, bold = true))
        root.addView(text(getString(R.string.settings_subtitle), 13f, textColor = resColor(R.color.shelf_text_secondary)).apply {
            val lp = layoutParams as LinearLayout.LayoutParams
            lp.topMargin = dp(2)
            lp.bottomMargin = dp(16)
            layoutParams = lp
        })

        // 2. Hero status card: big status word + version chip on the left,
        // hook detail + framework-side switch below, big check circle right.
        val heroLeft = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val heroTitleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        heroStatusView = text("", 24f, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val versionChip = TextView(this).apply {
            text = "v" + BuildConfig.VERSION_NAME
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(resColor(R.color.shelf_accent))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpF(12)
                setStroke(dp(1), resColor(R.color.shelf_accent))
            }
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        heroTitleRow.addView(heroStatusView)
        heroTitleRow.addView(versionChip)
        hookStatusView = text("", 13f, textColor = resColor(R.color.shelf_text_secondary))
        frameworkSwitchView = text("", 13f, textColor = resColor(R.color.shelf_text_secondary))
        heroLeft.addView(heroTitleRow)
        heroLeft.addView(hookStatusView)
        heroLeft.addView(frameworkSwitchView)
        statusCircle = TextView(this).apply {
            text = "\u2713"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(64), dp(64)).apply {
                marginStart = dp(12)
            }
            background = ringDrawable(resColor(R.color.shelf_grey))
            setTextColor(resColor(R.color.shelf_grey))
        }
        val heroCard = card().apply {
            val row = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(heroLeft)
            row.addView(statusCircle)
            addView(row)
        }
        root.addView(heroCard)

        // 3. Info card (LuckyTool-style icon rows: icon + bold label, value
        // below it, hairline dividers).
        val infoRows = card().apply {
            val rows = listOf(
                Triple(R.drawable.ic_info_package, "模块包名", "dev.roy.applibrary"),
                Triple(R.drawable.ic_info_version, "版本", BuildConfig.VERSION_NAME),
                Triple(R.drawable.ic_info_scope, "作用域", "com.android.launcher"),
                Triple(R.drawable.ic_info_framework, "框架", "Vector · API 102"),
                Triple(R.drawable.ic_info_source, "来源", "ONEXTBox（GPL-3.0）"),
            )
            rows.forEachIndexed { index, (icon, label, value) ->
                addView(infoRow(icon, label, value))
                if (index < rows.size - 1) addView(divider())
            }
        }
        root.addView(infoRows)

        // 4. Switch card: title + subtitle on the left, Switch on the right.
        val switchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val switchText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        switchText.addView(text(getString(R.string.settings_toggle), 16f))
        switchText.addView(text(getString(R.string.settings_intro), 13f, textColor = resColor(R.color.shelf_text_secondary)))
        toggle = Switch(this).apply {
            isChecked = prefs.getBoolean(FeatureConfig.KEY, false)
            tintSwitch(this)
            setOnCheckedChangeListener { _, checked ->
                if (!syncingToggle) save(checked)
            }
        }
        switchRow.addView(switchText)
        switchRow.addView(toggle)
        statusView = text("", 13f, textColor = resColor(R.color.shelf_text_secondary)).apply {
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            lp.topMargin = dp(10)
            layoutParams = lp
        }
        val switchCard = card().apply {
            addView(switchRow)
            addView(statusView)
        }
        root.addView(switchCard)

        // 5. About card (LuckyTool "支持开发"-style: heart icon + bold title,
        // then scope + restart notes + GPL attribution).
        val aboutCard = card().apply {
            val headerRow = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val heart = ImageView(this@SettingsActivity).apply {
                setImageResource(R.drawable.ic_heart)
                imageTintList = ColorStateList.valueOf(resColor(R.color.shelf_text_primary))
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                    marginEnd = dp(10)
                }
            }
            headerRow.addView(heart)
            headerRow.addView(text("关于本模块", 16f, bold = true).apply {
                val lp = layoutParams as LinearLayout.LayoutParams
                lp.topMargin = 0
                layoutParams = lp
            })
            addView(headerRow)
            addView(text(getString(R.string.settings_scope), 13f, textColor = resColor(R.color.shelf_text_secondary)))
            addView(text(getString(R.string.settings_restart), 13f, textColor = resColor(R.color.shelf_text_secondary)))
            addView(text(getString(R.string.settings_about), 13f, textColor = resColor(R.color.shelf_text_secondary)))
        }
        root.addView(aboutCard)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(resColor(R.color.shelf_page_bg))
            addView(root)
        }
        setContentView(scroll)

        // Framework service binding (v1.0.2). XposedServiceHelper replays an
        // already-bound service to a newly registered listener, so this also
        // fires immediately when the service is already connected. Callbacks
        // may arrive on a binder thread — hop to the UI thread.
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
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        // Idempotent re-push: covers "switch flipped before the service bound".
        pushToFramework()
        refreshStatus()
    }

    private fun save(checked: Boolean) {
        // 1. Local file first (cache + READY/revision handshake, as before).
        val revision = prefs.getLong(FeatureConfig.REVISION_KEY, 0L) + 1
        val ok = prefs.edit()
            .putBoolean(FeatureConfig.KEY, checked)
            .putBoolean(FeatureConfig.READY_KEY, true)
            .putLong(FeatureConfig.REVISION_KEY, revision)
            .commit()
        statusView.text = if (ok) {
            getString(if (checked) R.string.settings_saved_on else R.string.settings_saved_off)
        } else {
            getString(R.string.settings_save_failed)
        }
        // 2. Push the same values to the framework daemon (v1.0.2). The
        // local write alone never reaches the hook side — a failed push is
        // shown, never silently swallowed.
        if (!pushToFramework()) {
            syncFailed = true
        }
        refreshStatus()
    }

    /**
     * Push the local switch value to the framework daemon's RemotePreferences
     * database (v1.0.2). Returns false when the service is not bound yet or
     * the commit fails; also records the outcome for the status area.
     * Idempotent: re-pushing the same values is a no-op for the hook side.
     */
    private fun pushToFramework(): Boolean {
        val service = xposedService ?: run {
            syncFailed = true
            return false
        }
        val pushed = runCatching {
            val remote = service.getRemotePreferences(FeatureConfig.GROUP)
            val editor = remote.edit()
            FeatureConfig.pushEntries(
                prefs.getBoolean(FeatureConfig.KEY, false),
                prefs.getLong(FeatureConfig.REVISION_KEY, 0L),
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

    /** Daemon RemotePreferences when the service is connected, else null. */
    private fun remotePrefsOrNull(): SharedPreferences? {
        val service = xposedService ?: return null
        return runCatching { service.getRemotePreferences(FeatureConfig.GROUP) }.getOrNull()
    }

    private fun refreshStatus() {
        val remote = remotePrefsOrNull()
        // Framework value wins when the service is connected; local file is
        // the fallback (and the only source before first bind).
        val on = remote?.getBoolean(FeatureConfig.KEY, false)
            ?: prefs.getBoolean(FeatureConfig.KEY, false)
        syncingToggle = true
        try {
            toggle.isChecked = on
        } finally {
            syncingToggle = false
        }
        var saveStatus = getString(if (on) R.string.settings_saved_on else R.string.settings_saved_off)
        if (syncFailed) saveStatus += "\n" + getString(R.string.settings_sync_failed)
        statusView.text = saveStatus
        // Hook status: prefer the daemon copy (the hook side writes there);
        // fall back to the local file.
        val statusPrefs = remote ?: prefs
        val hookStatus = statusPrefs.getString(FeatureConfig.STATUS_KEY, null)
        heroStatusView.text = HookStatus.shortText(hookStatus)
        hookStatusView.text = HookStatus.text(
            hookStatus,
            statusPrefs.getString(FeatureConfig.STATUS_DETAIL_KEY, "") ?: "",
            statusPrefs.getLong(FeatureConfig.STATUS_TIME_KEY, 0L),
        )
        // Hero check circle: blue = installed, red = error, grey = not
        // reported yet (v1.0.3 replaces the v1.0.2 status dot).
        val circleColor = when (HookStatus.dot(hookStatus)) {
            HookStatus.Dot.GREEN -> resColor(R.color.shelf_accent)
            HookStatus.Dot.RED -> resColor(R.color.shelf_danger)
            HookStatus.Dot.GREY -> resColor(R.color.shelf_grey)
        }
        statusCircle.background = ringDrawable(circleColor)
        statusCircle.setTextColor(circleColor)
        frameworkSwitchView.text = frameworkSwitchText(remote)
    }

    /** "框架侧开关：开 / 关 / 未知" — read straight from the daemon. */
    private fun frameworkSwitchText(remote: SharedPreferences?): String {
        if (remote == null) return getString(R.string.settings_framework_unknown)
        return runCatching {
            if (!remote.contains(FeatureConfig.KEY)) {
                getString(R.string.settings_framework_unknown_empty)
            } else if (remote.getBoolean(FeatureConfig.KEY, false)) {
                getString(R.string.settings_framework_on)
            } else {
                getString(R.string.settings_framework_off)
            }
        }.getOrDefault(getString(R.string.settings_framework_unknown))
    }

    // ---- UI helpers (LuckyTool-style cards; colours from values-night) ----

    private fun resColor(id: Int): Int = getColor(id)

    /** A rounded-rectangle card: card_bg, 24dp corners, 16dp padding, 12dp gap below. */
    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(resColor(R.color.shelf_card_bg))
            cornerRadius = dpF(24)
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        lp.bottomMargin = dp(12)
        layoutParams = lp
        setPadding(dp(16), dp(16), dp(16), dp(16))
    }

    /** Ring (transparent fill, 2dp stroke) for the hero check circle. */
    private fun ringDrawable(ringColor: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setStroke(dp(2), ringColor)
        setColor(Color.TRANSPARENT)
    }

    /** LuckyTool-style icon row: icon + bold label, value below the label. */
    private fun infoRow(iconRes: Int, label: String, value: String): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(10))
            val icon = ImageView(this@SettingsActivity).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(resColor(R.color.shelf_text_primary))
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                    marginEnd = dp(12)
                }
            }
            val textCol = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            textCol.addView(TextView(this@SettingsActivity).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(resColor(R.color.shelf_text_primary))
                setTypeface(typeface, Typeface.BOLD)
            })
            textCol.addView(TextView(this@SettingsActivity).apply {
                text = value
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(resColor(R.color.shelf_text_secondary))
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
                lp.topMargin = dp(2)
                layoutParams = lp
            })
            addView(icon)
            addView(textCol)
        }

    /** Hairline divider between info rows. */
    private fun divider(): View = View(this).apply {
        setBackgroundColor(resColor(R.color.shelf_divider))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(1),
        )
    }

    private fun text(
        s: String,
        sizeSp: Float,
        bold: Boolean = false,
        textColor: Int = resColor(R.color.shelf_text_primary),
    ): TextView = TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(textColor)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        lp.topMargin = dp(4)
        layoutParams = lp
    }

    /** Blue-accent switch thumb/track tint (v1.0.3; was KernelSU green). */
    private fun tintSwitch(sw: Switch) {
        val accent = resColor(R.color.shelf_accent)
        val states = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf(-android.R.attr.state_checked),
        )
        sw.thumbTintList = ColorStateList(
            states,
            intArrayOf(accent, resColor(R.color.shelf_grey)),
        )
        sw.trackTintList = ColorStateList(
            states,
            intArrayOf(withAlpha(accent, 102), resColor(R.color.shelf_divider)),
        )
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun dpF(v: Int): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics)
}
