package dev.roy.applibrary.lsp.route3.catalog

import android.content.Context
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import dev.roy.applibrary.lsp.route3.ui.Route3IconProvider
import dev.roy.applibrary.lsp.route3.ui.Route3IconRequest
import dev.roy.applibrary.lsp.route3.ui.Route3OwnedIcon
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Page-local adapter to the platform's badged launcher icon. Not an OEM themed icon lookup.
 * Use application context, no installed-app enumeration beyond the exact requested package/user. */
internal class Route3PlatformIcons(
    context: Context,
    private val authority: (CatalogAppKey) -> (() -> Boolean)?,
) : Route3IconProvider, AutoCloseable {
    private val app = requireNotNull(context.applicationContext)
    private val densityDpi = context.resources.displayMetrics.densityDpi
    private val sizePx = (48f * context.resources.displayMetrics.density).toInt().coerceIn(1, 192)
    private val ui = Handler(Looper.getMainLooper())
    private val requests = Route3VisibleIcons(Worker(), ui::post, ::load, Route3OwnedIcon<Drawable>::close)

    override fun request(key: Any, result: (Route3OwnedIcon<Drawable>?) -> Unit): Route3IconRequest? {
        checkMain()
        val identity = key as? CatalogAppKey ?: return null
        val current = authority(identity) ?: return null
        val work = requests.request(identity, current, result) ?: return null
        return Route3IconRequest { checkMain(); work.cancel() }
    }

    private fun load(key: CatalogAppKey): Route3OwnedIcon<Drawable>? {
        val service = app.getSystemService(LauncherApps::class.java) ?: return null
        if (key.user !in service.profiles) return null
        val activity = service.getActivityList(key.component.packageName, key.user)
            .firstOrNull { it.componentName == key.component && it.user == key.user } ?: return null
        if (Thread.currentThread().isInterrupted) return null
        val icon = activity.getBadgedIcon(densityDpi) ?: return null
        if (Thread.currentThread().isInterrupted || key.user !in service.profiles) return null
        // Flatten to a bounded bitmap; never cache a live OEM/theme drawable or retain a model.
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        var transferred = false
        try {
            icon.setBounds(0, 0, sizePx, sizePx)
            icon.draw(Canvas(bitmap))
            if (Thread.currentThread().isInterrupted) return null
            val result = Route3OwnedIcon<Drawable>(BitmapDrawable(app.resources, bitmap)) { _, published ->
                if (!published) bitmap.recycle()
            }
            transferred = true
            return result
        } finally { if (!transferred) bitmap.recycle() }
    }

    override fun close() { checkMain(); requests.close() }
    private fun checkMain() = check(Looper.myLooper() === Looper.getMainLooper())

    private class Worker : Route3VisibleIcons.Work {
        private val executor = ThreadPoolExecutor(1, 1, 10L, TimeUnit.SECONDS, ArrayBlockingQueue(32)) { job ->
            Thread(job, "Shelf-visible-icons").apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }

        override fun submit(task: Runnable): Route3VisibleIcons.Cancel {
            val job = FutureTask(task, Unit)
            executor.execute(job)
            return Route3VisibleIcons.Cancel {
                job.cancel(true)
                executor.remove(job)
            }
        }

        override fun close() { executor.shutdownNow() }
    }
}
