package dev.danya.tastebuds.core.takes

import dev.danya.tastebuds.core.platform.ConditionalOnRole
import dev.danya.tastebuds.core.platform.Role
import dev.danya.tastebuds.core.platform.WorkerJobs
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.concurrent.TimeUnit

/** Deletes the takes of sessions that have ended. Several workers can do it at the same time. */
@Component
@ConditionalOnRole(Role.WORKER)
internal class EndedTakesJob(
    private val takes: TakeStore,
    private val jobs: WorkerJobs,
) {
    @Scheduled(initialDelay = 5, fixedDelay = 60, timeUnit = TimeUnit.MINUTES)
    fun deleteEndedTakes() = jobs.runInSteps("delete_ended_takes", "takes.deleted") { takes.deleteEnded(most = STEP) }

    private companion object {
        /** Small enough to stay far below the time limit of a statement. */
        const val STEP = 1_000
    }
}
