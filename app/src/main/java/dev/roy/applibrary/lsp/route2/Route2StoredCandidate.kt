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
        internal data class Evidence(val row: Any, val item: Any, val component: ComponentName, val user: UserHandle)
        internal data class Scan(val result: Result, val evidence: Evidence?)

        internal fun scan(rows: List<*>, store: Any): Scan {
            var found: Evidence? = null
            var currentRow: Any? = null
            val result = inspect(rows, { row ->
                require(rowType.isInstance(row))
                currentRow = row
                when (kind.getInt(row)) {
                    2048, 512 -> emptyList<Any?>()
                    else -> requireNotNull(children.get(row) as? List<*>)
                }
            }) { item ->
                if (!cls.isInstance(item)) return@inspect false
                val c = component.get(item) as? ComponentName ?: return@inspect false
                val u = user.get(item) as? UserHandle ?: return@inspect false
                if (c.packageName.isBlank() || c.className.isBlank() || !matches(item, c, u) ||
                    !matches(lookup.invoke(store, createKey.newInstance(c, u)), c, u)) return@inspect false
                found = Evidence(requireNotNull(currentRow), requireNotNull(item), c, u)
                true
            }
            return Scan(result, found)
        }

        /** Bounded revalidation of the selected item, with one store lookup, never a new search. */
        internal fun valid(evidence: Evidence, rows: List<*>, store: Any): Boolean = try {
            rows.size <= 64 && rows.any { it === evidence.row } &&
                (children.get(evidence.row) as? List<*>)?.let { list ->
                    list.size <= 64 && list.any { it === evidence.item }
                } == true && matches(evidence.item, evidence.component, evidence.user) &&
                matches(lookup.invoke(store, createKey.newInstance(evidence.component, evidence.user)), evidence.component, evidence.user)
        } catch (_: Exception) { false } catch (_: LinkageError) { false }
    }
}
