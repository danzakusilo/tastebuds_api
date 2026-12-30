package dev.danya.tastebuds.core.takes

import dev.danya.tastebuds.core.platform.ConditionalOnRole
import dev.danya.tastebuds.core.platform.Role
import dev.danya.tastebuds.observability.Outcome
import dev.danya.tastebuds.observability.WideEvent
import dev.danya.tastebuds.observability.WideEventEnricher
import dev.danya.tastebuds.observability.WideEventSink
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.concurrent.TimeUnit

/** Deletes the takes of sessions that have ended. Several workers can do it at the same time. */
@Component
@ConditionalOnRole(Role.WORKER)
internal class EndedTakesJob(
    private val takes: TakeStore,
    private val sink: WideEventSink,
    private val enrichers: List<WideEventEnricher>,
) {
    @Scheduled(initialDelay = 5, fixedDelay = 60, timeUnit = TimeUnit.MINUTES)
    @Suppress("TooGenericExceptionCaught") // the wide event records any failure, and the scheduler logs it
    fun deleteEndedTakes() {
        val event = WideEvent("job").put("job.name", "delete_ended_takes")
        enrichers.forEach { it.enrich(event) }
        val start = System.nanoTime()
        try {
            do {
                val deleted = takes.deleteEnded(most = STEP)
                event.increment("takes.deleted", deleted.toLong())
            } while (deleted >= STEP)
            event.put(WideEvent.OUTCOME, Outcome.SUCCESS)
        } catch (e: Exception) {
            event.recordError(e).put(WideEvent.OUTCOME, Outcome.ERROR)
            throw e
        } finally {
            event.put(WideEvent.DURATION_MS, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start))
            sink.emit(event)
        }
    }

    private companion object {
        /** Small enough to stay far below the time limit of a statement. */
        const val STEP = 1_000
    }
}
