package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.catalog.sources.MediaSource
import dev.danya.tastebuds.core.catalog.sources.SourceAnswer
import dev.danya.tastebuds.core.catalog.sources.SourceOutcome
import dev.danya.tastebuds.observability.WideEvent
import io.micrometer.observation.Observation
import io.micrometer.observation.ObservationRegistry
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.sql.SQLException
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** One request to one source, for the [kinds] that it covers. */
internal class SourceRequest(
    val source: MediaSource,
    val kinds: Set<MediaKind>,
    text: SearchText,
) {
    val hash: UUID = text.hash()
}

/** Who searches. Both values identify people, so they are only for counting. */
internal class SearchCaller(
    val session: UUID,
    val address: String,
)

/**
 * Asks the sources and stores what they find. A search waits [timeout] at most. A source that needs longer gets
 * [LONGEST_ANSWER], and what it says is stored for the next search.
 */
internal class MediaSources(
    private val sources: List<MediaSource>,
    private val store: MediaStore,
    private val budget: RequestBudget,
    private val timeout: Duration,
    private val observations: ObservationRegistry,
) : AutoCloseable {
    private val threads = Executors.newVirtualThreadPerTaskExecutor()

    /** What became of asking. */
    inner class Asked(
        /** False when a source should have answered, but none did, neither now nor within the last day. */
        val answered: Boolean,
        private val rest: List<Future<Boolean>> = emptyList(),
        private val deadline: Long = 0,
    ) {
        /** Waits for the requests that had no turn yet, for what is left of the time. True when one of them was answered. */
        fun waitForRest(): Boolean = rest.any { it.getUntil(deadline, late = false) }
    }

    fun ask(
        text: SearchText,
        kinds: Set<MediaKind>,
        caller: SearchCaller,
    ): Asked {
        val deadline = System.nanoTime() + timeout.toNanos()
        val requests = sources.flatMap { source -> source.requests(text, kinds).map { SourceRequest(source, it, text) } }
        val (remembered, open) = store.answered(requests).let { answered -> requests.partition { it in answered } }
        remembered.forEach { report(it.source, SourceAnswer(SourceOutcome.REMEMBERED)) }
        return when {
            open.isEmpty() -> Asked(answered = true)
            mayAsk(caller) -> askOpen(open, text, remembered.isNotEmpty(), deadline)
            else -> {
                open.forEach { report(it.source, SourceAnswer(SourceOutcome.OVER_LIMIT)) }
                Asked(answered = remembered.isNotEmpty())
            }
        }
    }

    private fun askOpen(
        open: List<SourceRequest>,
        text: SearchText,
        anyRemembered: Boolean,
        deadline: Long,
    ): Asked {
        val span = observations.currentObservation
        val asked =
            open.groupBy { it.source }.mapValues { (_, itsRequests) ->
                val first = threads.submit(Callable { askAndStore(itsRequests.first(), text, span, patiently = false) })
                first to threads.submit(Callable { askRest(first.get(), itsRequests, text, span) })
            }
        val answers = asked.mapValues { (_, it) -> it.first.getUntil(deadline, late = SourceAnswer(SourceOutcome.TOO_LATE)) }
        answers.forEach(::report)
        val answered = anyRemembered || answers.values.any { it.outcome == SourceOutcome.ANSWERED }
        return Asked(answered, asked.values.map { it.second }, deadline)
    }

    private fun mayAsk(caller: SearchCaller) =
        budget.take("session:${caller.session}", 1, PER_SESSION) && budget.take("address:${caller.address}", 1, PER_ADDRESS)

    private fun <T> Future<T>.getUntil(
        deadline: Long,
        late: T,
    ): T =
        try {
            get(maxOf(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)
        } catch (_: TimeoutException) {
            late
        }

    /** What the first request left open: the requests after it, and itself when it had no turn. */
    private fun askRest(
        first: SourceAnswer,
        requests: List<SourceRequest>,
        text: SearchText,
        parent: Observation?,
    ): Boolean {
        val open = if (first.outcome == SourceOutcome.BUSY) requests else requests.drop(1)
        return open.map { askAndStore(it, text, parent, patiently = true) }.any { it.outcome == SourceOutcome.ANSWERED }
    }

    private fun askAndStore(
        request: SourceRequest,
        text: SearchText,
        parent: Observation?,
        patiently: Boolean,
    ): SourceAnswer =
        try {
            val answer = askInTime { ask(request, text, parent, patiently) }
            if (answer.outcome == SourceOutcome.ANSWERED) store.save(request, answer.found)
            answer
        } catch (
            // Whatever goes wrong with one source, the search goes on without it.
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            val causes = generateSequence<Throwable>(e) { it.cause }.take(MAX_CAUSES).toList()
            val type = causes.first { it !is ExecutionException }.javaClass.name
            // Only the type and the SQL state, because the message of a failed insert has the values in it.
            val sqlState = causes.firstNotNullOfOrNull { (it as? SQLException)?.sqlState }
            log.error("The answer of {} is lost: {}, SQL state {}", request.source.name, type, sqlState)
            SourceAnswer(SourceOutcome.FAILED, failure = type.substringAfterLast('.'))
        }

    /** Ends [ask] after [LONGEST_ANSWER]. It is only the request that is interrupted, never the storing of its answer. */
    private fun askInTime(ask: () -> SourceAnswer): SourceAnswer {
        val answer = threads.submit(ask)
        return try {
            answer.get(LONGEST_ANSWER.toNanos(), TimeUnit.NANOSECONDS)
        } catch (_: TimeoutException) {
            answer.cancel(true)
            SourceAnswer(SourceOutcome.FAILED, failure = "took longer than $LONGEST_ANSWER")
        }
    }

    /** The span says which source and how it went, never what was searched for. */
    private fun ask(
        request: SourceRequest,
        text: SearchText,
        parent: Observation?,
        patiently: Boolean,
    ): SourceAnswer {
        val span = Observation.createNotStarted("catalog.source", observations).parentObservation(parent)
        span.lowCardinalityKeyValue("catalog.source", request.source.name).start()
        var outcome = SourceOutcome.FAILED
        try {
            val guard = request.source.guard
            val search = { request.source.search(text, request.kinds) }
            return (if (patiently) guard.askWhenFree(search) else guard.ask(search)).also { outcome = it.outcome }
        } finally {
            span.lowCardinalityKeyValue("catalog.outcome", outcome.name.lowercase()).stop()
        }
    }

    private fun report(
        source: MediaSource,
        answer: SourceAnswer,
    ) {
        WideEvent.current()?.put("catalog.source.${source.name}", answer.outcome)
        answer.failure?.let { WideEvent.current()?.put("catalog.failure.${source.name}", it) }
    }

    override fun close() = threads.close()

    companion object {
        /** Searches a minute that may reach a source. Somebody who types makes several, and many people can share an address. */
        val PER_SESSION = RequestLimit(20, Duration.ofMinutes(1))
        private val PER_ADDRESS = RequestLimit(40, Duration.ofMinutes(1))
        private val LONGEST_ANSWER = Duration.ofSeconds(8)
        private const val MAX_CAUSES = 16
        private val log: Logger = LoggerFactory.getLogger(MediaSources::class.java)
    }
}
