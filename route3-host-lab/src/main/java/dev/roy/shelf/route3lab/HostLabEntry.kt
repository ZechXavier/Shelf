package dev.roy.shelf.route3lab

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.content.res.Resources
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean

/** Experimental binary only. One OEM callback; ordinary Home never queries remote preferences,
 * resolves a desktop view or schedules work. The original method always runs once, unchanged. */
class HostLabEntry : XposedModule() {
    private val installed = AtomicBoolean()
    private val verifying = AtomicBoolean()
    private val gate = LabRequestGate()
    private data class Proof(val issued: Long, val nonce: String, val resources: Resources)
    private var mount: HostLabPanel? = null
    private var attempt = 0L

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        if (param.packageName != LabRequest.LAUNCHER || Application.getProcessName() != LabRequest.LAUNCHER ||
            !installed.compareAndSet(false, true)) return
        runCatching {
            val owner = param.classLoader.loadClass(LabRequest.ACTIVITY)
            val entry = owner.getDeclaredMethod("onNewIntent", Intent::class.java)
            check(entry.returnType == Void.TYPE)
            hook(entry).intercept(XposedInterface.Hooker { chain ->
                val result = chain.proceed()
                try {
                    val activity = chain.thisObject as? Activity
                    val intent = chain.getArg(0) as? Intent
                    if (activity != null && intent != null) maybeRequest(activity, intent)
                } catch (_: Exception) { } catch (_: LinkageError) { }
                result
            })
        }
    }

    private fun maybeRequest(activity: Activity, intent: Intent) {
        if (Looper.myLooper() !== Looper.getMainLooper() || intent.action != Intent.ACTION_MAIN ||
            !intent.hasCategory(Intent.CATEGORY_HOME) || (intent.component != null && (intent.component?.className != LabRequest.ACTIVITY ||
                intent.component?.packageName != LabRequest.LAUNCHER))) return
        val generation = ++attempt
        mount?.let { try { it.close() } finally { mount = null } }
        val nonce = intent.getStringExtra(LabRequest.EXTRA)?.takeIf { it.length == 36 } ?: return
        if (!verifying.compareAndSet(false, true)) return
        val ref = WeakReference(activity)
        val main = Handler(Looper.getMainLooper())
        try {
            Thread({
                val proof = runCatching {
                    val live = ref.get() ?: return@runCatching null
                    if (live.packageManager.getPackageInfo(LabRequest.LAUNCHER, 0).longVersionCode != LabRequest.VERSION) return@runCatching null
                    val issued = getRemotePreferences(LabRequest.GROUP).all
                    val time = issued[LabRequest.ISSUED] as? Long ?: return@runCatching null
                    val expected = issued[LabRequest.NONCE] as? String ?: return@runCatching null
                    if (expected != nonce || !LabRequest.fresh(SystemClock.uptimeMillis(), time)) return@runCatching null
                    val resources = live.packageManager.getResourcesForApplication(moduleApplicationInfo)
                    Proof(time, expected, resources)
                }.getOrNull()
                if (!main.post {
                    verifying.set(false)
                    val live = ref.get() ?: return@post
                    if (generation == attempt && proof != null && gate.claim(SystemClock.uptimeMillis(), proof.issued, proof.nonce, nonce)) {
                        startPanel(live, proof.issued, generation, main, proof.resources)
                    }
                }) verifying.set(false)
            }, "Shelf-lab-verify").start()
        } catch (failure: Throwable) {
            verifying.set(false)
            throw failure
        }
    }

    private fun startPanel(activity: Activity, issued: Long, generation: Long, main: Handler, resources: Resources) {
        val existing = mount
        if (existing != null && !existing.closed) return
        val ref = WeakReference(activity)
        var remaining = 16
        val retry = object : Runnable {
            override fun run() {
                val live = ref.get() ?: return
                if (generation != attempt || !LabRequest.fresh(SystemClock.uptimeMillis(), issued) || live.isFinishing || live.isDestroyed) return
                if (mount?.closed == false) return
                // Focus is not compositor evidence. This is a separate manual lab surface.
                if (!live.hasWindowFocus()) {
                    if (--remaining > 0) main.postDelayed(this, 100L)
                    return
                }
                val opened = HostLabPanel.open(live, main, resources) { closedPanel ->
                    if (mount === closedPanel) mount = null
                }
                if (opened != null && generation == attempt && !opened.closed && mount == null) mount = opened
                else opened?.close()
            }
        }
        main.post(retry)
    }
}
