package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.catalog.sources.Found
import dev.danya.tastebuds.core.catalog.sources.MediaSource
import dev.danya.tastebuds.core.catalog.sources.SourceAnswer
import dev.danya.tastebuds.core.catalog.sources.SourceFailure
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
import kotlin.math.ceil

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
 * Asks the sources and stores what they find. A search waits for them for [timeout] at most, or not at all. A source may
 * take [LONGEST_ANSWER], and what it says then is there for the next search.
 */
internal class MediaSources(
    private val sources: List<MediaSource>,
    private val store: MediaStore,
    private val budget: RequestBudget,
    private val timeout: Duration,
    private val observations: ObservationRegistry,
) : AutoCloseable {
    private val threads = Executors.newVirtualThreadPerTaskExecutor()

    /** The requests to one [source]: the [first], and then the [rest]. */
    class Running(
        val source: MediaSource,
        val first: Future<SourceAnswer>,
        val rest: Future<List<SourceAnswer>>,
    )

    /**
     * What became of asking: the answers that are [there], and requests that are [running]. These go on and store what they
     * find, whether somebody waits for them or not. Waiting ends at the [deadline].
     */
    inner class Asked(
        private val there: List<SourceAnswer>,
        private val running: List<Running>,
        private val deadline: Long,
    ) {
        private val first by lazy {
            running.map { it.first.getUntil(deadline, late = TOO_LATE).also { answer -> report(it.source, answer) } }
        }

        /** Waits for the first request to each source. */
        fun waitForFirst() {
            first
        }

        /** One answer for each request that this search needs, now or from memory. */
        fun waitForAll(): List<SourceAnswer> {
            // A request that had no turn is tried again with the rest, so that is where its answer comes from.
            val answers = there + first.filter { it.outcome != SourceOutcome.BUSY }
            return answers + running.flatMap { it.rest.getUntil(deadline, late = listOf(TOO_LATE)) }
        }
    }

    /** Sends the requests and doesn't wait for them. */
    fun ask(
        text: SearchText,
        kinds: Set<MediaKind>,
        caller: SearchCaller,
    ): Asked {
        val deadline = System.nanoTime() + timeout.toNanos()
        val requests = sources.flatMap { source -> source.requests(text, kinds).map { SourceRequest(source, it, text) } }
        val (remembered, open) = store.answered(requests).let { answered -> requests.partition { it in answered } }
        val fromMemory = remembered.map { SourceAnswer(SourceOutcome.REMEMBERED) }
        remembered.zip(fromMemory).forEach { (request, answer) -> report(request.source, answer) }
        val refusal = if (open.isEmpty()) null else refusalOf(caller)
        return when {
            open.isEmpty() -> Asked(fromMemory, emptyList(), deadline)
            refusal == null -> Asked(fromMemory, run(open, text, caller), deadline)
            else -> {
                open.forEach { report(it.source, refusal) }
                Asked(fromMemory + refusal, emptyList(), deadline)
            }
        }
    }

    /** Not null when [caller] has sent as many searches on to the sources as one person may. */
    private fun refusalOf(caller: SearchCaller): SourceAnswer? {
        val limits = mapOf("session:${caller.session}" to PER_SESSION, "address:${caller.address}" to PER_ADDRESS)
        return when (val answer = budget.take(1, limits)) {
            BudgetAnswer.Granted -> null
            is BudgetAnswer.Refused -> SourceAnswer(SourceOutcome.OVER_LIMIT, retryAfter = answer.wait)
            BudgetAnswer.Unavailable -> SourceAnswer(SourceOutcome.BUSY)
        }
    }

    /** Not null when all of us have sent [source] as many requests as we may, or this [caller] as many as one address may. */
    private fun refusalOf(
        source: MediaSource,
        caller: SearchCaller,
    ): SourceAnswer? {
        val share = "address:${caller.address}:${source.name}"
        return when (val answer = budget.take(source.requestsPerSearch, mapOf(share to shareOf(source), source.name to source.limit))) {
            BudgetAnswer.Granted -> null
            is BudgetAnswer.Refused if answer.name == share -> SourceAnswer(SourceOutcome.OVER_LIMIT, retryAfter = answer.wait)
            else -> SourceAnswer(SourceOutcome.BUSY)
        }
    }

    /** Half of what the source allows in a minute, rounded up to whole searches. */
    private fun shareOf(source: MediaSource): RequestLimit {
        val perMinute = source.limit.requests * MINUTE.toMillis() / source.limit.window.toMillis()
        val searches = ceil(perMinute / 2.0 / source.requestsPerSearch).toInt()
        return RequestLimit(searches * source.requestsPerSearch, MINUTE)
    }

    private fun run(
        requests: List<SourceRequest>,
        text: SearchText,
        caller: SearchCaller,
    ): List<Running> {
        val span = observations.currentObservation
        return requests.groupBy { it.source }.map { (source, itsRequests) ->
            val first = threads.submit(Callable { askAndStore(itsRequests.first(), text, caller, span, patiently = false) })
            val rest =
                threads.submit(
                    Callable {
                        val isOpen = first.get().outcome == SourceOutcome.BUSY
                        val left = if (isOpen) itsRequests else itsRequests.drop(1)
                        left.map { askAndStore(it, text, caller, span, patiently = true) }
                    },
                )
            Running(source, first, rest)
        }
    }

    private fun <T> Future<T>.getUntil(
        deadline: Long,
        late: T,
    ): T =
        try {
            get(maxOf(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)
        } catch (_: TimeoutException) {
            late
        }

    private fun askAndStore(
        request: SourceRequest,
        text: SearchText,
        caller: SearchCaller,
        parent: Observation?,
        patiently: Boolean,
    ): SourceAnswer =
        try {
            ask(request, text, caller, parent, patiently).also { answer -> answer.found?.let { store.save(request, it) } }
        } catch (
            // Whatever goes wrong with one source, the search goes on without it.
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            val type = e.javaClass.name
            // Only the type and the SQL state, because the message of a failed insert has the values in it.
            val causes = generateSequence<Throwable>(e) { it.cause }.take(MAX_CAUSES)
            val sqlState = causes.firstNotNullOfOrNull { (it as? SQLException)?.sqlState }
            log.error("The answer of {} is lost: {}, SQL state {}", request.source.name, type, sqlState)
            SourceAnswer(SourceOutcome.FAILED, failure = type.substringAfterLast('.'))
        }

    /** The span says which source and how it went, never what was searched for. */
    private fun ask(
        request: SourceRequest,
        text: SearchText,
        caller: SearchCaller,
        parent: Observation?,
        patiently: Boolean,
    ): SourceAnswer {
        val span = Observation.createNotStarted("catalog.source", observations).parentObservation(parent)
        span.lowCardinalityKeyValue("catalog.source", request.source.name).start()
        var outcome = SourceOutcome.FAILED
        try {
            val source = request.source
            val refusal = { refusalOf(source, caller) }
            val search = { inTime { source.search(text, request.kinds) } }
            val answer = if (patiently) source.guard.askWhenFree(refusal, search) else source.guard.ask(refusal, search)
            outcome = answer.outcome
            return answer
        } finally {
            span.lowCardinalityKeyValue("catalog.outcome", outcome.name.lowercase()).stop()
        }
    }

    /** Ends [search] after [LONGEST_ANSWER]. Neither the wait for a turn nor the storing of the answer counts. */
    private fun inTime(search: () -> Found): Found {
        val answer = threads.submit(search)
        return try {
            answer.get(LONGEST_ANSWER.toNanos(), TimeUnit.NANOSECONDS)
        } catch (_: TimeoutException) {
            answer.cancel(true)
            throw SourceFailure("took longer than ${LONGEST_ANSWER.toSeconds()} s")
        } catch (e: ExecutionException) {
            throw e.cause as? Exception ?: e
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
        private val MINUTE = Duration.ofMinutes(1)
        private val TOO_LATE = SourceAnswer(SourceOutcome.TOO_LATE)
        private val LONGEST_ANSWER = Duration.ofSeconds(8)
        private const val MAX_CAUSES = 16
        private val log: Logger = LoggerFactory.getLogger(MediaSources::class.java)
    }
}
