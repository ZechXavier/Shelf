package dev.roy.applibrary.lsp

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Maps hook-side install & live Binder heartbeat reports to UI status labels.
 */
object HookStatus {
    enum class Dot { GREEN, RED, AMBER, GREY }

    fun text(
        status: String?,
        detail: String,
        timeMillis: Long,
        alive: Boolean = false,
        pid: Int = -1,
        pendingRestart: Boolean = false,
    ): String {
        if (pendingRestart && alive) {
            val pidText = if (pid > 0) " · PID $pid" else ""
            return "桌面端状态：配置已变更，请在 LSPosed / Vector 中手动重启桌面作用域$pidText"
        }
        if (status == null && !alive) {
            return "桌面端状态：等待桌面进程连接；若作用域未加载，请在框架管理器确认配置或手动重启"
        }
        val timeText = if (timeMillis > 0L) {
            SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(timeMillis))
        } else ""
        val pidSuffix = if (alive && pid > 0) " · PID $pid" else ""
        val timeSuffix = if (timeText.isNotEmpty()) " ($timeText)" else ""
        return when (status) {
            FeatureConfig.STATUS_INSTALLED -> "桌面端状态：已激活并运行中$pidSuffix$timeSuffix"
            FeatureConfig.STATUS_DISABLED -> "桌面端状态：模块开关已关闭$pidSuffix"
            FeatureConfig.STATUS_UNAVAILABLE -> "桌面端状态：Hook 异常 ($detail)$timeSuffix"
            FeatureConfig.STATUS_PREFS_UNAVAILABLE -> "桌面端状态：远程配置读取失败 ($detail)$timeSuffix"
            else -> "桌面端状态：等待桌面进程上报$timeSuffix"
        }
    }

    fun dot(status: String?, alive: Boolean = false, pendingRestart: Boolean = false): Dot {
        if (pendingRestart) return Dot.AMBER
        return when (status) {
            FeatureConfig.STATUS_INSTALLED -> if (alive) Dot.GREEN else Dot.AMBER
            FeatureConfig.STATUS_UNAVAILABLE,
            FeatureConfig.STATUS_PREFS_UNAVAILABLE -> Dot.RED
            FeatureConfig.STATUS_DISABLED -> Dot.GREY
            else -> Dot.GREY
        }
    }

    fun shortText(status: String?, alive: Boolean = false, pendingRestart: Boolean = false): String {
        if (pendingRestart) return "待重启生效"
        return when (status) {
            FeatureConfig.STATUS_INSTALLED -> if (alive) "模块已激活" else "已就绪"
            FeatureConfig.STATUS_DISABLED -> "模块未启用"
            FeatureConfig.STATUS_UNAVAILABLE -> "环境不兼容"
            FeatureConfig.STATUS_PREFS_UNAVAILABLE -> "配置未同步"
            else -> "等待作用域"
        }
    }
}
