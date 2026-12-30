package dev.danya.tastebuds.core.platform

import dev.danya.tastebuds.observability.Outcome
import dev.danya.tastebuds.observability.WideEvent
import dev.danya.tastebuds.observability.WideEventEnricher
import dev.danya.tastebuds.observability.WideEventSink
import org.springframework.stereotype.Component
import java.util.concurrent.TimeUnit

/** Runs the scheduled jobs of the worker, each with one wide event. */
@Component
@ConditionalOnRole(Role.WORKER)
class WorkerJobs(
    private val sink: WideEventSink,
    private val enrichers: List<WideEventEnricher>,
) {
    /** Repeats [step] until it finds nothing more to do, and counts as [counter] what it says it has done. */
    @Suppress("TooGenericExceptionCaught") // the wide event records any failure, and the scheduler logs it
    fun runInSteps(
        name: String,
        counter: String,
        step: () -> Int,
    ) {
        val event = WideEvent("job").put("job.name", name)
        enrichers.forEach { it.enrich(event) }
        val start = System.nanoTime()
        try {
            do {
                val done = step()
                event.increment(counter, done.toLong())
            } while (done > 0)
            event.put(WideEvent.OUTCOME, Outcome.SUCCESS)
        } catch (e: Exception) {
            event.recordError(e).put(WideEvent.OUTCOME, Outcome.ERROR)
            throw e
        } finally {
            event.put(WideEvent.DURATION_MS, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start))
            sink.emit(event)
        }
    }
}
