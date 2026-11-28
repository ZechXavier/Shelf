package dev.roy.shelf.route3lab

import android.app.Activity
import android.content.SharedPreferences
import android.content.Intent
import android.app.ComponentCaller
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
    private val gate = LabRequestGate()
    private val edge = HostEdgeEntry()
    private var edgeEnabled = false
    private var mount: HostLabPanel? = null
    private var attempt = 0L
    private var lastSeenRequest: String? = null
    private var preferences: SharedPreferences? = null
    private var configRevision = 0L
    private var moduleProcess = "unreported"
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

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        if (param.packageName != LabRequest.LAUNCHER) return
        log(android.util.Log.INFO, "Shelf", "package ready process=$moduleProcess first=${param.isFirstPackage}")
        if (!installed.compareAndSet(false, true)) return
        val hooks = mutableListOf<XposedInterface.HookHandle>()
        try {
            val owner = param.classLoader.loadClass(LabRequest.ACTIVITY)
            val entry = owner.getDeclaredMethod("onNewIntent", Intent::class.java)
            val create = owner.getDeclaredMethod("onCreate", Bundle::class.java)
            val pause = owner.getDeclaredMethod("onPause")
            val back = owner.getDeclaredMethod("onBackPressed")
            val touch = owner.getDeclaredMethod("dispatchTouchEvent", MotionEvent::class.java)
            check(listOf(entry, create, pause, back).all { it.returnType == Void.TYPE })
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
                if (!edgeEnabled || mount != null || activity == null || event == null) chain.proceed()
                else edge.dispatch(activity, event, { chain.proceed() }) { live ->
                    if (edgeEnabled && mount == null) {
                        mount = HostLabPanel.open(live, Handler(Looper.getMainLooper()), { closed ->
                            if (mount === closed) mount = null
                        }, null)
                    }
                }
            })
            hooks += hook(create).intercept(XposedInterface.Hooker { chain ->
                val result = chain.proceed()
                try {
                    val activity = chain.thisObject as? Activity
                    val intent = activity?.intent
                    if (activity != null && intent?.hasExtra(LabRequest.EXTRA) == true) {
                        maybeRequest(activity, intent) { activity.initialCaller }
                    }
                } catch (failure: Exception) { log(android.util.Log.ERROR, "Shelf", "initial request failed", failure) }
                result
            })
            hooks += hook(entry).intercept(XposedInterface.Hooker { chain ->
                val result = chain.proceed()
                try {
                    val activity = chain.thisObject as? Activity
                    val intent = chain.getArg(0) as? Intent
                    if (activity != null && intent != null) maybeRequest(activity, intent) { activity.currentCaller }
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

    private fun maybeRequest(activity: Activity, intent: Intent, caller: () -> ComponentCaller) {
        if (Looper.myLooper() !== Looper.getMainLooper() || intent.action != Intent.ACTION_MAIN ||
            !intent.hasCategory(Intent.CATEGORY_HOME)) return
        val nonce = intent.getStringExtra(LabRequest.EXTRA)
        if (nonce == null) { attempt++; edge.reset(); closePage(); return }
        if (nonce == lastSeenRequest) return
        val reply = intent.getParcelableExtra(LabRequest.RESULT, ResultReceiver::class.java)
        reply?.send(1, null)
        val trusted = runCatching {
            val identity = caller()
            LabRequest.isShelfCaller(identity.`package`, identity.uid, moduleApplicationInfo.uid)
        }.getOrDefault(false)
        if (!trusted) {
            reply?.send(9, null); return
        }
        val issued = intent.getLongExtra(LabRequest.ISSUED, 0L)
        if (!LabRequest.fresh(SystemClock.uptimeMillis(), issued)) { reply?.send(10, null); return }
        if (!gate.claim(SystemClock.uptimeMillis(), issued, nonce, nonce)) { reply?.send(11, null); return }
        lastSeenRequest = nonce
        val generation = ++attempt
        edge.reset()
        closePage()
        // Only the OS-authenticated module app can set this in the open request.
        edgeEnabled = intent.getBooleanExtra(LabRequest.EDGE, edgeEnabled)
        startPanel(activity, generation, Handler(Looper.getMainLooper()), reply)
    }

    private fun startPanel(activity: Activity, generation: Long, main: Handler, reply: ResultReceiver?) {
        val ref = WeakReference(activity)
        var remaining = 24
        val retry = object : Runnable {
            override fun run() {
                val live = ref.get() ?: return
                if (generation != attempt || live.isFinishing || live.isDestroyed) {
                    reply?.send(12, null)
                    return
                }
                if (mount?.closed == false) return
                if (!live.hasWindowFocus() || Route3StandardHostRead.bindForLab(live) == null) {
                    if (--remaining > 0 && main.postDelayed(this, 100L)) return
                    reply?.send(if (live.hasWindowFocus()) 7 else 6, null)
                    return
                }
                try {
                    val opened = HostLabPanel.open(live, main, { closedPanel ->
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
