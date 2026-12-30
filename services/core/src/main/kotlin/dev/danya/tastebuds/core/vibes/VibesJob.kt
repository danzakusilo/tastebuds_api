package dev.danya.tastebuds.core.vibes

import dev.danya.tastebuds.core.catalog.MediaCatalog
import dev.danya.tastebuds.core.platform.ConditionalOnRole
import dev.danya.tastebuds.core.platform.Role
import dev.danya.tastebuds.core.platform.WorkerJobs
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/** Computes the feel of works that are new or have changed, and of all works when the word table has changed. */
@Component
@ConditionalOnRole(Role.WORKER)
internal class VibesJob(
    private val vibes: Vibes,
    private val store: VibeStore,
    private val catalog: MediaCatalog,
    private val jobs: WorkerJobs,
) {
    @Scheduled(initialDelayString = INTERVAL, fixedDelayString = INTERVAL)
    fun computeVibes() {
        // It looks every few seconds, and an event each time would say nothing.
        if (!store.isAnythingDue(vibes.version)) return
        jobs.runInSteps("compute_vibes", "vibes.computed") {
            store.computeDue(vibes.version, STEP) { ids -> catalog.works(ids).map(vibes::of) }
        }
    }

    private companion object {
        const val INTERVAL = "\${tastebuds.vibes.interval}"
        const val STEP = 500
    }
}
