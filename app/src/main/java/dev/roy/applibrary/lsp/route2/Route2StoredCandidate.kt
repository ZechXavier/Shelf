package dev.roy.applibrary.lsp.route2

import android.content.ComponentName
import android.content.Intent
import android.os.UserHandle

/** Proof of one eligible stored candidate only, never proof of a complete list or actual launch. */
internal object Route2StoredCandidate {
    enum class Result { Present, NoRealItems, StaleOrRestricted, Unknown }

    /** Bound the number of host objects examined. Exhaustion or unreadable metadata is not emptiness. */
    fun <Row, Item> inspect(rows: List<Row>, items: (Row) -> List<Item>, eligible: (Item) -> Boolean): Result {
        var visits = 0
        var any = false
        return try {
            for (row in rows) {
                if (++visits > 64) return Result.Unknown
                for (item in items(row)) {
                    if (++visits > 64) return Result.Unknown
                    any = true
                    if (eligible(item)) return Result.Present
                }
            }
            if (any) Result.StaleOrRestricted else Result.NoRealItems
        } catch (_: Exception) { Result.Unknown } catch (_: LinkageError) { Result.Unknown }
    }

    /** Methods/fields belong to the Launcher classloader, not the module's classloader. */
    class Reader(loader: ClassLoader, store: Any) {
        private val cls = loader.loadClass("com.android.launcher3.model.data.AppInfo")
        private val key = loader.loadClass("com.android.launcher3.util.ComponentKey")
        private val createKey = key.getConstructor(ComponentName::class.java, UserHandle::class.java)
        private val lookup = store.javaClass.getMethod("getApp", key)
        private val component = cls.getField("componentName")
        private val user = cls.getField("user")
        private val intent = cls.getField("intent")
        private val nonInstalled = cls.getMethod("isNonInstalledApp")
        private val limited = cls.getField("mLimitedStart")
        private val rowType = loader.loadClass("com.android.launcher3.allapps.BaseAllAppsAdapter\$CategoryAdapterItem")
        private val children = rowType.getField("itemInfoList")
        private val kind = rowType.getField("viewType")
        private fun matches(item: Any?, c: ComponentName, u: UserHandle): Boolean = cls.isInstance(item) &&
            component.get(item) == c && user.get(item) == u && (intent.get(item) as? Intent)?.component == c &&
            nonInstalled.invoke(item) == false && limited.getBoolean(item).not()
        fun read(rows: List<*>, store: Any): Result = inspect(rows, { row ->
            require(rowType.isInstance(row))
            when (kind.getInt(row)) {
                2048, 512 -> emptyList<Any?>() // OEM empty/header/footer decoration.
                else -> (children.get(row) as? List<*>) ?: emptyList<Any?>()
            }
        }) { item ->
            if (!cls.isInstance(item)) return@inspect false
            val c = component.get(item) as? ComponentName ?: return@inspect false
            val u = user.get(item) as? UserHandle ?: return@inspect false
            c.packageName.isNotBlank() && c.className.isNotBlank() && matches(item,c,u) &&
                matches(lookup.invoke(store,createKey.newInstance(c,u)),c,u)
        }
    }
}
