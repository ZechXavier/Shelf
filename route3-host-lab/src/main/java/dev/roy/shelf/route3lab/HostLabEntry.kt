package dev.roy.shelf.route3lab

import android.app.Activity
import android.content.SharedPreferences
import android.content.Intent
import android.content.res.Resources
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.os.SystemClock
import android.view.MotionEvent
import dev.roy.applibrary.lsp.route3.Route3StandardHostRead
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean

/** Hooks only the matched Launcher's entry/lifetime boundaries. Every ordinary native call
 * executes once. A page is created only for a fresh, authenticated, explicit open request. */
class HostLabEntry : XposedModule() {
    private val installed = AtomicBoolean()
    private val verifying = AtomicBoolean()
    private val gate = LabRequestGate()
    private data class Proof(val issued: Long, val nonce: String, val resources: Resources, val edge: Boolean)
    private val edge = HostEdgeEntry()
    private var edgeEnabled = false
    private var edgeResources: Resources? = null
    private var mount: HostLabPanel? = null
    private var attempt = 0L
    private var lastSeenRequest: String? = null
    private var preferences: SharedPreferences? = null
    private var configRevision = 0L
    private var moduleProcess = "unreported"
    private var resourceLookup = false
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == LabRequest.EDGE || key == null) {
            Handler(Looper.getMainLooper()).post { refreshConfiguration() }
        }
    }

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        moduleProcess = param.processName
        log(android.util.Log.INFO, "Shelf", "module loaded ${LabRequest.RELEASE} process=$moduleProcess")
        if (param.isSystemServer) return
        try {
            preferences = getRemotePreferences(LabRequest.GROUP).also {
                it.registerOnSharedPreferenceChangeListener(preferenceListener)
            }
            Handler(Looper.getMainLooper()).post { refreshConfiguration() }
        } catch (failure: Exception) {
            log(android.util.Log.ERROR, "Shelf", "configuration unavailable", failure)
        }
    }

    private fun refreshConfiguration() {
        val source = preferences ?: return
        val revision = ++configRevision
        Thread({
            val enabled = runCatching { source.getBoolean(LabRequest.EDGE, false) }.getOrElse {
                log(android.util.Log.ERROR, "Shelf", "configuration read failed", it)
                false
            }
            Handler(Looper.getMainLooper()).post {
                if (configRevision == revision) {
                    edgeEnabled = enabled
                    if (!enabled) edge.reset()
                    log(android.util.Log.INFO, "Shelf", "edge configuration enabled=$enabled")
                }
            }
        }, "Shelf-configuration").start()
    }

    private fun prepareResources(activity: Activity) {
        if (edgeResources != null || resourceLookup) return
        resourceLookup = true
        val app = activity.applicationContext
        Thread({
            val resources = runCatching { app.packageManager.getResourcesForApplication(moduleApplicationInfo) }
                .onFailure { log(android.util.Log.ERROR, "Shelf", "resource lookup failed", it) }.getOrNull()
            Handler(Looper.getMainLooper()).post {
                resourceLookup = false
                if (resources != null) edgeResources = resources
            }
        }, "Shelf-resources").start()
    }

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        if (param.packageName != LabRequest.LAUNCHER) return
        log(android.util.Log.INFO, "Shelf", "package ready process=$moduleProcess first=${param.isFirstPackage}")
        if (!installed.compareAndSet(false, true)) return
        val hooks = mutableListOf<XposedInterface.HookHandle>()
        try {
            val owner = param.classLoader.loadClass(LabRequest.ACTIVITY)
            val entry = owner.getDeclaredMethod("onNewIntent", Intent::class.java)
            val create = owner.getDeclaredMethod("onCreate", Bundle::class.java)
            val resume = owner.getDeclaredMethod("onResume")
            val pause = owner.getDeclaredMethod("onPause")
            val back = owner.getDeclaredMethod("onBackPressed")
            val touch = owner.getDeclaredMethod("dispatchTouchEvent", MotionEvent::class.java)
            check(listOf(entry, create, resume, pause, back).all { it.returnType == Void.TYPE })
            hooks += hook(pause).intercept(XposedInterface.Hooker { chain ->
                val activity = chain.thisObject as? Activity
                if (Looper.myLooper() === Looper.getMainLooper()) {
                    attempt++
                    edge.reset()
                    if (activity != null && mount?.owns(activity) == true) closePage()
                }
                chain.proceed()
            })
            hooks += hook(back).intercept(XposedInterface.Hooker { chain ->
                val activity = chain.thisObject as? Activity
                val page = mount
                val handled = try {
                    activity != null && Looper.myLooper() === Looper.getMainLooper() &&
                        page?.owns(activity) == true && page.handleBack()
                } catch (_: Exception) { closePage(); false } catch (_: LinkageError) { closePage(); false }
                if (handled) null else chain.proceed()
            })
            hooks += hook(touch).intercept(XposedInterface.Hooker { chain ->
                val activity = chain.thisObject as? Activity
                val event = chain.getArg(0) as? MotionEvent
                val resources = edgeResources
                if (!edgeEnabled || resources == null || mount != null || activity == null || event == null) chain.proceed()
                else edge.dispatch(activity, event, { chain.proceed() }) { live ->
                    if (edgeEnabled && mount == null && edgeResources === resources) {
                        mount = HostLabPanel.open(live, Handler(Looper.getMainLooper()), resources, { closed ->
                            if (mount === closed) mount = null
                        }, null)
                    }
                }
            })
            for (lifetime in listOf(create, resume)) {
                hooks += hook(lifetime).intercept(XposedInterface.Hooker { chain ->
                    val result = chain.proceed()
                    try {
                        val activity = chain.thisObject as? Activity
                        if (activity != null) prepareResources(activity)
                        val intent = activity?.intent
                        if (activity != null && intent?.hasExtra(LabRequest.EXTRA) == true) maybeRequest(activity, intent)
                    } catch (failure: Exception) { log(android.util.Log.ERROR, "Shelf", "request reception failed", failure) }
                    catch (failure: LinkageError) { log(android.util.Log.ERROR, "Shelf", "request reception failed", failure) }
                    result
                })
            }
            hooks += hook(entry).intercept(XposedInterface.Hooker { chain ->
                val result = chain.proceed()
                try {
                    val activity = chain.thisObject as? Activity
                    val intent = chain.getArg(0) as? Intent
                    if (activity != null && intent != null) maybeRequest(activity, intent)
                } catch (_: Exception) { } catch (_: LinkageError) { }
                result
            })
            log(android.util.Log.INFO, "Shelf", "Launcher entry installed ${LabRequest.RELEASE}")
        } catch (failure: Exception) {
            hooks.forEach { runCatching { it.unhook() } }
            installed.set(false)
            log(android.util.Log.ERROR, "Shelf", "Launcher entry installation failed", failure)
        } catch (failure: LinkageError) {
            hooks.forEach { runCatching { it.unhook() } }
            installed.set(false)
            log(android.util.Log.ERROR, "Shelf", "Launcher entry installation failed", failure)
        }
    }

    private fun closePage() {
        val page = mount
        mount = null
        try { page?.close() } catch (_: Exception) { } catch (_: LinkageError) { }
    }

    private fun maybeRequest(activity: Activity, intent: Intent) {
        if (Looper.myLooper() !== Looper.getMainLooper() || intent.action != Intent.ACTION_MAIN ||
            !intent.hasCategory(Intent.CATEGORY_HOME) || (intent.component != null &&
                (intent.component?.className != LabRequest.ACTIVITY || intent.component?.packageName != LabRequest.LAUNCHER))) return
        val nonce = intent.getStringExtra(LabRequest.EXTRA)?.takeIf { it.length == 36 }
        if (nonce != null && nonce == lastSeenRequest) return
        val generation = ++attempt
        edge.reset()
        closePage()
        if (nonce == null) return
        lastSeenRequest = nonce
        val reply = intent.getParcelableExtra(LabRequest.RESULT, ResultReceiver::class.java)
        reply?.send(1, null)
        if (!verifying.compareAndSet(false, true)) { reply?.send(5, null); return }
        val ref = WeakReference(activity)
        val main = Handler(Looper.getMainLooper())
        try {
            Thread({
                val proof = runCatching {
                    val live = ref.get() ?: return@runCatching null
                    if (live.packageManager.getPackageInfo(LabRequest.LAUNCHER, 0).longVersionCode != LabRequest.VERSION) {
                        reply?.send(4, null)
                        return@runCatching null
                    }
                    val issued = getRemotePreferences(LabRequest.GROUP).all
                    val time = issued[LabRequest.ISSUED] as? Long ?: return@runCatching null
                    val expected = issued[LabRequest.NONCE] as? String ?: return@runCatching null
                    if (expected != nonce || !LabRequest.fresh(SystemClock.uptimeMillis(), time)) return@runCatching null
                    Proof(time, expected, live.packageManager.getResourcesForApplication(moduleApplicationInfo), issued[LabRequest.EDGE] == true)
                }.getOrNull()
                if (!main.post {
                    verifying.set(false)
                    val live = ref.get() ?: return@post
                    if (generation == attempt && proof != null && gate.claim(SystemClock.uptimeMillis(), proof.issued, proof.nonce, nonce)) {
                        edgeEnabled = proof.edge
                        edgeResources = proof.resources
                        startPanel(live, proof.issued, generation, main, proof.resources, reply)
                    } else reply?.send(5, null)
                }) verifying.set(false)
            }, "Shelf-request").start()
        } catch (_: Exception) {
            verifying.set(false)
            reply?.send(8, null)
        }
    }

    private fun startPanel(activity: Activity, issued: Long, generation: Long, main: Handler,
                           resources: Resources, reply: ResultReceiver?) {
        val ref = WeakReference(activity)
        var remaining = 24
        val retry = object : Runnable {
            override fun run() {
                val live = ref.get() ?: return
                if (generation != attempt || !LabRequest.fresh(SystemClock.uptimeMillis(), issued) || live.isFinishing || live.isDestroyed) {
                    reply?.send(5, null)
                    return
                }
                if (mount?.closed == false) return
                if (!live.hasWindowFocus() || Route3StandardHostRead.bindForLab(live) == null) {
                    if (--remaining > 0 && main.postDelayed(this, 100L)) return
                    reply?.send(if (live.hasWindowFocus()) 7 else 6, null)
                    return
                }
                try {
                    val opened = HostLabPanel.open(live, main, resources, { closedPanel ->
                        if (mount === closedPanel) mount = null
                    }, reply)
                    if (opened != null && generation == attempt && !opened.closed && mount == null) {
                        mount = opened
                        reply?.send(2, null)
                    } else {
                        opened?.close()
                        reply?.send(7, null)
                    }
                } catch (_: Exception) { closePage(); reply?.send(8, null) }
                catch (_: LinkageError) { closePage(); reply?.send(8, null) }
            }
        }
        if (!main.post(retry)) reply?.send(8, null)
    }
}
