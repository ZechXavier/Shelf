package dev.roy.applibrary.lsp.route3.catalog

/** Platform-neutral source and dispatch seams. Production adapter is the only code touching
 * LauncherApps; tests can drive profile/package churn without Android services or private APIs. */
internal interface CatalogRepositorySource {
    fun visibleProfiles(): List<android.os.UserHandle>
    fun activities(profile: android.os.UserHandle): List<CatalogActivityRecord>
    fun observe(callback: Callback): Registration

    interface Callback {
        fun changed()
        fun failed(failure: CatalogFailure)
    }

    fun interface Registration {
        fun close()
    }
}

internal interface CatalogDispatcher {
    fun execute(task: () -> Unit)
    fun post(task: () -> Unit): Boolean
}

internal fun interface CatalogSnapshotListener {
    fun onSnapshot(snapshot: CatalogSnapshot)
}

/** One repository instance owns one source registration and one generation of snapshots.
 * Requests are coalesced, completed snapshots are published on the callback dispatcher, and
 * close invalidates queued work before unregistering the source. */
internal class CatalogRepository(
    private val source: CatalogRepositorySource,
    private val worker: CatalogDispatcher,
    private val callbacks: CatalogDispatcher,
    private val locale: () -> java.util.Locale,
    listener: CatalogSnapshotListener,
) : AutoCloseable {
    enum class State { Open, Closing, Closed }

    private val lock = Any()
    private var state = State.Open
    private var generation = 0L
    private var requested = false
    private var running = false
    private var latest = CatalogSnapshot(0, CatalogStatus.Unknown, emptyList())
    private var registration: CatalogRepositorySource.Registration? = null
    private var activeListener: CatalogSnapshotListener? = listener

    val snapshot: CatalogSnapshot
        get() = synchronized(lock) { latest }

    val lifecycle: State
        get() = synchronized(lock) { state }

    init {
        var observed = true
        try {
            val observedRegistration = source.observe(object : CatalogRepositorySource.Callback {
                override fun changed() = refresh()
                override fun failed(failure: CatalogFailure) = publishFailure(failure)
            })
            synchronized(lock) { registration = observedRegistration }
        } catch (security: SecurityException) {
            observed = false
            publishFailure(CatalogFailure.Security)
        } catch (error: Exception) {
            observed = false
            publishFailure(CatalogFailure.Source)
        }
        if (observed) refresh()
    }

    fun refresh() {
        val shouldSchedule = synchronized(lock) {
            if (state != State.Open || registration == null) return
            ++generation
            requested = true
            if (running) false else {
                running = true
                true
            }
        }
        if (shouldSchedule) scheduleWorker()
    }

    private fun scheduleWorker() {
        try {
            worker.execute(::drainRefreshes)
        } catch (_: Exception) {
            val failed = synchronized(lock) {
                running = false
                if (state != State.Open) return
                ++generation
                CatalogSnapshot(generation, CatalogStatus.Unknown, emptyList(), CatalogFailure.Source)
                    .also { latest = it }
            }
            publish(failed)
        }
    }

    private fun drainRefreshes() {
        while (true) {
            val currentGeneration = synchronized(lock) {
                if (state != State.Open || !requested) {
                    running = false
                    return
                }
                requested = false
                generation
            }

            val built = try {
                val profiles = source.visibleProfiles().distinct()
                val built = CatalogProjection.build(currentGeneration, profiles, source::activities, locale())
                if (profiles.toSet() != source.visibleProfiles().toSet()) {
                    CatalogSnapshot(currentGeneration, CatalogStatus.Unknown, emptyList(), CatalogFailure.Source)
                } else built
            } catch (_: SecurityException) {
                CatalogSnapshot(currentGeneration, CatalogStatus.Unknown, emptyList(), CatalogFailure.Security)
            } catch (_: Exception) {
                CatalogSnapshot(currentGeneration, CatalogStatus.Unknown, emptyList(), CatalogFailure.Source)
            } catch (_: LinkageError) {
                CatalogSnapshot(currentGeneration, CatalogStatus.Unknown, emptyList(), CatalogFailure.Source)
            }

            val accepted = synchronized(lock) {
                if (state != State.Open || currentGeneration != generation) false
                else {
                    latest = built
                    true
                }
            }
            if (accepted) publish(built)
        }
    }

    private fun publishFailure(failure: CatalogFailure) {
        val snapshot = synchronized(lock) {
            if (state != State.Open) return
            ++generation
            requested = false
            CatalogSnapshot(generation, CatalogStatus.Unknown, emptyList(), failure).also { latest = it }
        }
        publish(snapshot)
    }

    private fun publish(snapshot: CatalogSnapshot) {
        try {
            callbacks.post {
                val target = synchronized(lock) {
                    activeListener.takeIf { state == State.Open && generation == snapshot.generation }
                }
                if (target != null) try { target.onSnapshot(snapshot) } catch (_: Exception) {
                    // A consumer cannot break repository work or bring down its callback handler.
                }
            }
        } catch (_: Exception) {
            // Snapshot stays available for a later UI pull.
        }
    }

    override fun close() {
        val old = synchronized(lock) {
            if (state != State.Open) return
            state = State.Closing
            requested = false
            activeListener = null
            latest = CatalogSnapshot(++generation, CatalogStatus.Unknown, emptyList(), CatalogFailure.Lifecycle)
            registration.also { registration = null }
        }
        try {
            old?.close()
        } catch (_: Exception) {
            // Closing is terminal. The source may already have died, so retain no callbacks.
        } finally {
            synchronized(lock) {
                generation++
                state = State.Closed
            }
        }
    }
}
