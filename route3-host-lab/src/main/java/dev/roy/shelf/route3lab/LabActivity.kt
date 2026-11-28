package dev.roy.shelf.route3lab

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageInfo
import android.os.Bundle
import android.os.SystemClock
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.lang.ref.WeakReference
import java.util.UUID

class LabActivity : Activity() {
    private var service: XposedService? = null
    private var sending = false
    private var resumed = false
    private var episode = 0L
    private val settingWriter = java.util.concurrent.Executors.newSingleThreadExecutor()
    private lateinit var status: TextView
    private lateinit var launcherInfo: TextView
    private lateinit var frameworkInfo: TextView
    private lateinit var edgeEntry: CheckBox

    private fun launcherVersion(): PackageInfo? {
        return try {
            packageManager.getPackageInfo(LabRequest.LAUNCHER, 0).also {
                launcherInfo.text = "当前 Launcher ${it.versionName ?: "未知"}（${it.longVersionCode}）\n目标 17.5.4（${LabRequest.VERSION}）"
            }
        } catch (failure: Exception) {
            launcherInfo.text = "无法读取 Launcher 信息\n${failure.javaClass.simpleName}"
            null
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (::launcherInfo.isInitialized) launcherVersion()
        if (::status.isInitialized) {
            getSharedPreferences("last_request", MODE_PRIVATE).getString("status", null)?.let { status.text = it }
        }
    }

    override fun onDestroy() {
        settingWriter.shutdown()
        super.onDestroy()
    }

    override fun onPause() {
        resumed = false
        episode++
        super.onPause()
    }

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
        label("Shelf 桌面 Demo · ${LabRequest.RELEASE}", 25f)
        label("在标准桌面内打开应用资源库，支持分类、搜索、展开文件夹和启动应用。末页滑入开关会独立同步给桌面，启用后可在最后一页继续向左滑入。", 16f)
        label("请先在框架管理器中只启用本实验对系统桌面的作用域，关闭其他桌面模块。保留标准模式。仅匹配 ColorOS Launcher 17.5.4（170050004）。", 15f)
        launcherInfo = label("正在读取 Launcher 信息…", 14f)
        frameworkInfo = label("等待框架服务；服务连接也不证明 Launcher 已加载实验。", 14f)
        status = label("尚未发送桌面实验请求。", 14f)
        button("复制当前诊断") {
            val clipboard = getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText("Shelf Demo 诊断", "Demo ${LabRequest.RELEASE}\n${launcherInfo.text}\n${frameworkInfo.text}\n${status.text}"))
            Toast.makeText(this, "诊断已复制", Toast.LENGTH_SHORT).show()
        }
        button("返回普通桌面（不触发实验）") { send(null) }
        edgeEntry = CheckBox(this).apply {
            text = "启用桌面末页滑入"
            isChecked = getPreferences(MODE_PRIVATE).getBoolean(LabRequest.EDGE, true)
            setOnCheckedChangeListener { _, checked ->
                getPreferences(MODE_PRIVATE).edit().putBoolean(LabRequest.EDGE, checked).apply()
                syncEdgePreference()
            }
            column.addView(this)
        }
        button("打开资源库") {
            armOne()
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
        }.onFailure { frameworkInfo.text = "框架服务不可用，实验不会触发。" }
    }

    private fun acceptService(value: XposedService?) {
        if (isDestroyed) return
        service = value
        frameworkInfo.text = if (value == null) "框架服务断开。" else "设置服务已连接；正在同步末页开关。"
        if (value != null) syncEdgePreference()
    }

    private fun syncEdgePreference() {
        val framework = service ?: return
        val enabled = edgeEntry.isChecked
        settingWriter.execute {
            val saved = runCatching {
                framework.getRemotePreferences(LabRequest.GROUP).edit().putBoolean(LabRequest.EDGE, enabled).commit()
            }
            runOnUiThread {
                if (isDestroyed || service !== framework || edgeEntry.isChecked != enabled) return@runOnUiThread
                frameworkInfo.text = if (saved.getOrNull() == true) {
                    "末页滑入设置已同步 · ${if (enabled) "启用" else "关闭"}"
                } else "末页设置同步失败 · ${saved.exceptionOrNull()?.javaClass?.simpleName ?: "保存被拒绝"}"
            }
        }
    }

    private fun armOne() {
        if (sending || isFinishing || isDestroyed || !resumed) return
        val installed = launcherVersion() ?: run {
            status.text = "读取 Launcher 信息失败，原因见上方。"
            return
        }
        if (installed.longVersionCode != LabRequest.VERSION) {
            status.text = "当前 ${installed.versionName}（${installed.longVersionCode}）与已核对的固件不同。请复制当前诊断发回，以便适配。"
            return
        }
        val framework = service ?: run { status.text = "先在框架管理器启用本实验。"; return }
        status.text = "正在准备一次性请求…"
        val nonce = UUID.randomUUID().toString()
        val issued = SystemClock.uptimeMillis()
        val requestEpisode = episode
        val enableEdge = edgeEntry.isChecked
        getSharedPreferences("last_request", MODE_PRIVATE).edit().putLong("issued", issued)
            .putString("status", "正在准备请求…").apply()
        // The protected remote preference prevents an arbitrary caller from arming via an Intent.
        sending = true
        try { Thread({
            val saved = runCatching {
                framework.getRemotePreferences(LabRequest.GROUP).edit()
                    .putString(LabRequest.NONCE, nonce).putLong(LabRequest.ISSUED, issued)
                    .putBoolean(LabRequest.EDGE, enableEdge).commit()
            }
            runOnUiThread {
                sending = false
                if (isDestroyed || isFinishing) return@runOnUiThread
                val failure = saved.exceptionOrNull()
                when {
                    episode != requestEpisode || !resumed -> status.text = "准备期间已离开实验 App，请返回后重新发起。"
                    failure != null -> status.text = "框架请求同步失败 · ${failure.javaClass.simpleName}"
                    saved.getOrNull() != true -> status.text = "框架拒绝保存请求，请检查实验模块是否启用。"
                    service !== framework -> status.text = "框架服务连接已变化，请重新发起。"
                    !LabRequest.fresh(SystemClock.uptimeMillis(), issued) -> status.text = "请求准备超过六秒，请重新发起。"
                    else -> send(nonce, issued)
                }
            }
        }, "Shelf-lab-request").start() } catch (_: Exception) {
            sending = false
            status.text = "无法准备请求，未发送。"
        }
    }

    internal fun showReply(issued: Long, message: String) {
        if (!isDestroyed && getSharedPreferences("last_request", MODE_PRIVATE).getLong("issued", 0) == issued) status.text = message
    }

    private fun send(nonce: String?, issued: Long = 0) {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            .setPackage(LabRequest.LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (nonce != null) {
            intent.component = ComponentName(LabRequest.LAUNCHER, LabRequest.ACTIVITY)
            intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            intent.putExtra(LabRequest.EXTRA, nonce)
            intent.putExtra(LabRequest.RESULT, LauncherReply(android.os.Handler(mainLooper), this, issued, this).transport())
        }
        try {
            status.text = if (nonce == null) "已请求普通 Home。" else "请求已发送，等待桌面回执。"
            if (nonce != null) getSharedPreferences("last_request", MODE_PRIVATE).edit().putString("status", status.text.toString()).apply()
            startActivity(intent)
            if (nonce != null) {
                val app = applicationContext
                val ref = WeakReference(this)
                android.os.Handler(mainLooper).postDelayed({
                    val prefs = app.getSharedPreferences("last_request", MODE_PRIVATE)
                    if (prefs.getLong("issued", 0) == issued && prefs.getString("status", "") == "请求已发送，等待桌面回执。") {
                        val message = "尚未收到桌面回执，请检查框架中本模块的系统桌面作用域是否已生效。"
                        prefs.edit().putString("status", message).apply()
                        ref.get()?.showReply(issued, message)
                    }
                }, 8_000L)
            }
        } catch (failure: Exception) {
            status.text = "系统未接受请求 · ${failure.javaClass.simpleName}，未自动重试。"
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
}
