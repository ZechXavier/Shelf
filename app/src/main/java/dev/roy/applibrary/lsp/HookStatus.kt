package dev.roy.applibrary.lsp

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Pure mapping from the hook-side install report (STATUS_* keys) to the
 * settings-page status line and dot color. Extracted from SettingsActivity
 * in v1.0.2 so the mapping is unit-testable without Android.
 */
object HookStatus {
    enum class Dot { GREEN, RED, GREY }

    fun text(status: String?, detail: String, timeMillis: Long): String {
        if (status == null) return "桌面端状态：尚未上报（桌面进程未启动，或改动开关后未重启作用域）"
        val timeText = if (timeMillis > 0L) {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(timeMillis))
        } else ""
        val suffix = if (timeText.isNotEmpty()) "（$timeText）" else ""
        return when (status) {
            FeatureConfig.STATUS_INSTALLED -> "桌面端状态：已安装$suffix"
            FeatureConfig.STATUS_DISABLED -> "桌面端状态：开关未开启"
            FeatureConfig.STATUS_UNAVAILABLE -> "桌面端状态：安装失败：$detail$suffix"
            FeatureConfig.STATUS_PREFS_UNAVAILABLE -> "桌面端状态：配置读取失败：$detail$suffix"
            else -> "桌面端状态：尚未上报（桌面进程未启动，或改动开关后未重启作用域）"
        }
    }

    fun dot(status: String?): Dot = when (status) {
        FeatureConfig.STATUS_INSTALLED -> Dot.GREEN
        FeatureConfig.STATUS_UNAVAILABLE,
        FeatureConfig.STATUS_PREFS_UNAVAILABLE -> Dot.RED
        else -> Dot.GREY
    }

    /** Short status word for the hero card (v1.0.2 branding). */
    fun shortText(status: String?): String = when (status) {
        FeatureConfig.STATUS_INSTALLED -> "已安装"
        FeatureConfig.STATUS_DISABLED -> "开关未开启"
        FeatureConfig.STATUS_UNAVAILABLE -> "安装失败"
        FeatureConfig.STATUS_PREFS_UNAVAILABLE -> "配置读取失败"
        else -> "尚未上报"
    }
}
