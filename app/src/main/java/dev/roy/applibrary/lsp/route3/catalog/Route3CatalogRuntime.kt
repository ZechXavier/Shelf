package dev.roy.applibrary.lsp.route3.catalog

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.Locale
import java.util.concurrent.Executors

/** Page-local Android dispatchers. Nothing registers or starts a thread until open/execute. */
internal class Route3CatalogRuntime(context: Context) : AutoCloseable {
    private val app = requireNotNull(context.applicationContext)
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor { job ->
        Thread(job, "Shelf-route3-catalog").apply { isDaemon = true }
    }
    @Volatile private var closed = false
    private var opened = false

    private val dispatch = object : CatalogDispatcher {
        override fun execute(task: () -> Unit) {
            executor.execute { if (!closed) task() }
        }
        override fun post(task: () -> Unit): Boolean = this@Route3CatalogRuntime.post(task)
    }

    fun post(task: () -> Unit): Boolean = !closed && main.post { if (!closed) task() }

    fun open(listener: CatalogSnapshotListener): CatalogRepository {
        check(Looper.myLooper() === Looper.getMainLooper())
        check(!opened && !closed)
        opened = true
        return CatalogRepository(LauncherAppsCatalogSource(app, main), dispatch, dispatch, {
            val locales = app.resources.configuration.locales
            if (locales.isEmpty) Locale.getDefault() else locales[0]
        }, listener)
    }

    override fun close() {
        check(Looper.myLooper() === Looper.getMainLooper())
        if (closed) return
        closed = true
        main.removeCallbacksAndMessages(null) // only this page's Handler instance
        executor.shutdownNow()
    }
}
