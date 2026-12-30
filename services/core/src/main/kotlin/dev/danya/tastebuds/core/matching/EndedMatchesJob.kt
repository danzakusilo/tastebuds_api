package dev.danya.tastebuds.core.matching

import dev.danya.tastebuds.core.platform.ConditionalOnRole
import dev.danya.tastebuds.core.platform.Role
import dev.danya.tastebuds.core.platform.WorkerJobs
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.concurrent.TimeUnit

/** Deletes the matches of sessions that have ended. */
@Component
@ConditionalOnRole(Role.WORKER)
internal class EndedMatchesJob(
    private val matches: QuickMatchStore,
    private val jobs: WorkerJobs,
) {
    @Scheduled(initialDelay = 6, fixedDelay = 60, timeUnit = TimeUnit.MINUTES)
    fun deleteEndedMatches() = jobs.runInSteps("delete_ended_matches", "matching.deleted") { matches.deleteEnded(most = STEP) }

    private companion object {
        /** Small enough to stay far below the time limit of a statement. */
        const val STEP = 1_000
    }
}
