package dev.danya.tastebuds.core.platform

import dev.danya.tastebuds.observability.Outcome
import dev.danya.tastebuds.observability.WideEvent
import dev.danya.tastebuds.observability.WideEventEnricher
import dev.danya.tastebuds.observability.WideEventSink
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.springframework.stereotype.Component
import java.util.concurrent.TimeUnit

/** Runs the scheduled jobs of the worker and what messages ask for, each with one wide event. */
@Component
@ConditionalOnRole(Role.WORKER)
class WorkerJobs(
    private val sink: WideEventSink,
    private val enrichers: List<WideEventEnricher>,
) {
    /**
     * Repeats [step] until it finds nothing more to do, and counts as [counter] what it says it has done. The event is the
     * current one meanwhile, so a step can add to it.
     */
    fun runInSteps(
        name: String,
        counter: String,
        step: () -> Int,
    ) {
        val event = WideEvent("job").put("job.name", name)
        run(event) {
            do {
                val done = step()
                event.increment(counter, done.toLong())
            } while (done > 0)
        }
    }

    /** Does the [work] that [message] asks for. When it throws, the message comes again. */
    fun handle(
        message: ConsumerRecord<*, *>,
        work: () -> Unit,
    ) = run(WideEvent("message").put("kafka.topic", message.topic()), work)

    @Suppress("TooGenericExceptionCaught") // the wide event records any failure, and the caller gets it too
    private fun run(
        event: WideEvent,
        work: () -> Unit,
    ) {
        enrichers.forEach { it.enrich(event) }
        val start = System.nanoTime()
        try {
            WideEvent.within(event, work)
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
