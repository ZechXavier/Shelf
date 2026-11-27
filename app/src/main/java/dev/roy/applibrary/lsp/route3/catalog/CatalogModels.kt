package dev.roy.applibrary.lsp.route3.catalog

import android.content.ComponentName
import android.os.UserHandle
import java.text.Collator
import java.util.Collections
import java.util.Locale

/** Stable identity for one native launcher component in one visible Android profile. */
internal data class CatalogAppKey(val component: ComponentName, val user: UserHandle)

internal data class CatalogActivityRecord(val component: ComponentName, val user: UserHandle, val label: String, val category: CatalogCategory)
internal data class CatalogEntry(val key: CatalogAppKey, val label: String, val category: CatalogCategory)

internal enum class CatalogStatus { Ready, Empty, Unknown }
internal enum class CatalogFailure { Security, Source, Lifecycle }

internal data class CatalogSnapshot(
    val generation: Long,
    val status: CatalogStatus,
    val entries: List<CatalogEntry>,
    val failure: CatalogFailure? = null,
)

internal object CatalogProjection {
    fun build(generation: Long, profiles: Iterable<UserHandle>,
              activities: (UserHandle) -> Iterable<CatalogActivityRecord>, locale: Locale): CatalogSnapshot {
        val records = ordered(profiles, activities, CatalogActivityRecord::user,
            CatalogActivityRecord::component, ComponentName::flattenToString, ::displayLabel, locale)
        val entries = records.map { CatalogEntry(CatalogAppKey(it.component, it.user), displayLabel(it), it.category) }
        return CatalogSnapshot(generation, if (entries.isEmpty()) CatalogStatus.Empty else CatalogStatus.Ready,
            Collections.unmodifiableList(entries))
    }

    /** Opaque identities allow this exact projection to be exercised without Android runtime stubs. */
    fun <P, C, R> ordered(profiles: Iterable<P>, activities: (P) -> Iterable<R>,
                          profileOf: (R) -> P, componentOf: (R) -> C, componentOrder: (C) -> String,
                          label: (R) -> String, locale: Locale): List<R> {
        val profileOrder = profiles.distinct().withIndex().associate { it.value to it.index }
        val byKey = LinkedHashMap<Pair<P, C>, R>()
        for (profile in profileOrder.keys) {
            for (record in activities(profile)) {
                // A record returned for a different profile never inherits this query's authority.
                if (profileOf(record) == profile) byKey.putIfAbsent(profile to componentOf(record), record)
            }
        }
        val collator = Collator.getInstance(locale).apply { strength = Collator.TERTIARY }
        return byKey.values.sortedWith { left, right ->
            collator.compare(label(left), label(right)).takeIf { it != 0 }
                ?: componentOrder(componentOf(left)).compareTo(componentOrder(componentOf(right))).takeIf { it != 0 }
                ?: profileOrder.getValue(profileOf(left)).compareTo(profileOrder.getValue(profileOf(right)))
        }
    }

    private fun displayLabel(record: CatalogActivityRecord): String =
        record.label.trim().ifEmpty { record.component.className.substringAfterLast('.') }
}
