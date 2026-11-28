package dev.roy.shelf.route3lab

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.lang.ref.WeakReference
import java.util.UUID

class LabActivity : Activity() {
    private var service: XposedService? = null
    private var sending = false
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }
        fun label(value: String, size: Float) = TextView(this).apply {
            text = value; textSize = size; setPadding(0, 0, 0, dp(12)); column.addView(this)
        }
        fun button(value: String, action: () -> Unit) = Button(this).apply {
            text = value; minHeight = dp(48); setOnClickListener { action() }; column.addView(this)
        }
        label("Shelf 桌面 Demo · 0.2.0", 25f)
        label("在标准桌面内手动打开资源库，测试真实可见应用目录、分类、搜索与关闭。不改桌面模式、不接末页手势，也不启动应用。只在可恢复的测试设备使用。", 16f)
        label("请先在框架管理器中只启用本实验对系统桌面的作用域，关闭其他桌面模块。保留标准模式。仅匹配 ColorOS Launcher 17.3.12（170030012）。", 15f)
        status = label("等待框架服务；服务连接也不证明 Launcher 已加载实验。", 14f)
        button("返回普通桌面（不触发实验）") { send(null) }
        button("打开桌面资源库 Demo") {
            AlertDialog.Builder(this).setTitle("手动打开一次桌面 Demo")
                .setMessage("请先确认白条 Home 正常。下一步请求打开最多约 90 秒的实验页面；可点右上角关闭，离开桌面时也会撤除。")
                .setNegativeButton("取消", null).setPositiveButton("发起一次") { _, _ -> armOne() }.show()
        }
        label("恢复：页面会自动撤除；如出现异常，在框架管理器关闭本实验模块／作用域，再按你平时的方式重新进入桌面。不要清除 Launcher 数据。", 15f)
        setContentView(ScrollView(this).apply { addView(column) })
        val ref = WeakReference(this)
        runCatching {
            XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
                override fun onServiceBind(service: XposedService) {
                    ref.get()?.runOnUiThread { ref.get()?.acceptService(service) }
                }
                override fun onServiceDied(service: XposedService) {
                    ref.get()?.runOnUiThread {
                        ref.get()?.let { if (it.service === service) it.acceptService(null) }
                    }
                }
            })
        }.onFailure { status.text = "框架服务不可用，实验不会触发。" }
    }

    private fun acceptService(value: XposedService?) {
        if (isDestroyed) return
        service = value
        status.text = if (value == null) "框架未连接，实验不会触发。" else "框架已连接；仍需手测普通 Home 与页面。"
    }

    private fun armOne() {
        if (sending || isFinishing || isDestroyed) return
        val framework = service ?: run { status.text = "先在框架管理器启用本实验。"; return }
        if (runCatching { packageManager.getPackageInfo(LabRequest.LAUNCHER, 0).longVersionCode }.getOrNull() != LabRequest.VERSION) {
            status.text = "Launcher 版本不匹配，未发送请求。"
            return
        }
        status.text = "正在准备一次性请求…"
        val nonce = UUID.randomUUID().toString()
        val issued = SystemClock.uptimeMillis()
        // The protected remote preference prevents an arbitrary caller from arming via an Intent.
        sending = true
        try { Thread({
            val saved = runCatching {
                framework.getRemotePreferences(LabRequest.GROUP).edit()
                    .putString(LabRequest.NONCE, nonce).putLong(LabRequest.ISSUED, issued).commit()
            }.getOrDefault(false)
            runOnUiThread {
                sending = false
                if (isDestroyed || isFinishing || !hasWindowFocus()) return@runOnUiThread
                if (!saved || service !== framework || !LabRequest.fresh(SystemClock.uptimeMillis(), issued)) {
                    status.text = "一次性请求同步失败或已过期，未发送。"
                } else send(nonce)
            }
        }, "Shelf-lab-request").start() } catch (_: Exception) {
            sending = false
            status.text = "无法准备请求，未发送。"
        }
    }

    private fun send(nonce: String?) {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            .setPackage(LabRequest.LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (nonce != null) {
            intent.component = ComponentName(LabRequest.LAUNCHER, LabRequest.ACTIVITY)
            intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            intent.putExtra(LabRequest.EXTRA, nonce)
        }
        try {
            startActivity(intent)
            status.text = if (nonce == null) "已请求普通 Home。" else "已发送请求，是否显示以桌面实际画面为准。"
        } catch (_: Exception) {
            status.text = "系统未接受该请求，未自动重试。"
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
}
