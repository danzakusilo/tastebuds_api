package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.catalog.sources.Found
import dev.danya.tastebuds.core.catalog.sources.MediaSource
import dev.danya.tastebuds.core.catalog.sources.SourceAnswer
import dev.danya.tastebuds.core.catalog.sources.SourceFailure
import dev.danya.tastebuds.core.catalog.sources.SourceOutcome
import dev.danya.tastebuds.core.platform.ClientAddress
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
    val addresses: List<ClientAddress>,
)

/**
 * Asks the sources and stores what they find. A search waits [timeout] at most. A source that needs longer gets
 * [LONGEST_ANSWER], and what it says is stored for the next search.
 */
internal class MediaSources(
    private val sources: List<MediaSource>,
    private val store: MediaStore,
    private val budget: RequestBudget,
    private val perAddressAndDay: Int,
    private val timeout: Duration,
    private val observations: ObservationRegistry,
) : AutoCloseable {
    private val threads = Executors.newVirtualThreadPerTaskExecutor()

    /** What became of asking: the answers that are [there], and those that can still come until the [deadline]. */
    inner class Asked(
        private val there: List<SourceAnswer>,
        private val toCome: List<Future<List<SourceAnswer>>> = emptyList(),
        private val deadline: Long = 0,
    ) {
        /** One answer for each request that this search needs, now or from memory. */
        fun waitForAll(): List<SourceAnswer> = there + toCome.flatMap { it.getUntil(deadline, late = listOf(TOO_LATE)) }
    }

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
            open.isEmpty() -> Asked(fromMemory)
            refusal == null -> askOpen(open, text, caller, fromMemory, deadline)
            else -> {
                open.forEach { report(it.source, refusal) }
                Asked(fromMemory + refusal)
            }
        }
    }

    /** Not null when [caller] has sent as many searches on to the sources as one person may, in this minute or today. */
    private fun refusalOf(caller: SearchCaller): SourceAnswer? {
        val perDay = RequestLimit(perAddressAndDay, Duration.ofDays(1))
        val ofTheDay = caller.addresses.associate { "day:${it.key}" to perDay * it.clients }
        val ofTheMinute =
            mapOf("session:${caller.session}" to PER_SESSION) +
                caller.addresses.associate { "address:${it.key}" to PER_ADDRESS * it.clients }
        // The first one that has too few left gives the answer. When it is the one of the day, "in a moment" would be wrong.
        return when (val answer = budget.take(1, ofTheDay + ofTheMinute)) {
            BudgetAnswer.Granted -> null
            is BudgetAnswer.Refused if answer.name in ofTheDay -> SourceAnswer(SourceOutcome.OVER_DAILY_LIMIT, retryAfter = answer.wait)
            is BudgetAnswer.Refused -> SourceAnswer(SourceOutcome.OVER_LIMIT, retryAfter = answer.wait)
            BudgetAnswer.Unavailable -> SourceAnswer(SourceOutcome.BUSY)
        }
    }

    /** Not null when all of us have sent [source] as many requests as we may, or this [caller] as many as one address may. */
    private fun refusalOf(
        source: MediaSource,
        caller: SearchCaller,
    ): SourceAnswer? {
        val shares = caller.addresses.associate { "address:${it.key}:${source.name}" to shareOf(source) * it.clients }
        return when (val answer = budget.take(source.requestsPerSearch, shares + (source.name to source.limit))) {
            BudgetAnswer.Granted -> null
            is BudgetAnswer.Refused if answer.name in shares -> SourceAnswer(SourceOutcome.OVER_LIMIT, retryAfter = answer.wait)
            else -> SourceAnswer(SourceOutcome.BUSY)
        }
    }

    /** Half of what the source allows in a minute, rounded up to whole searches. */
    private fun shareOf(source: MediaSource): RequestLimit {
        val perMinute = source.limit.requests * MINUTE.toMillis() / source.limit.window.toMillis()
        val searches = ceil(perMinute / 2.0 / source.requestsPerSearch).toInt()
        return RequestLimit(searches * source.requestsPerSearch, MINUTE)
    }

    private fun askOpen(
        open: List<SourceRequest>,
        text: SearchText,
        caller: SearchCaller,
        fromMemory: List<SourceAnswer>,
        deadline: Long,
    ): Asked {
        val span = observations.currentObservation
        val asked =
            open.groupBy { it.source }.mapValues { (_, itsRequests) ->
                val first = threads.submit(Callable { askAndStore(itsRequests.first(), text, caller, span, patiently = false) })
                val rest =
                    threads.submit(
                        Callable {
                            val isOpen = first.get().outcome == SourceOutcome.BUSY
                            val left = if (isOpen) itsRequests else itsRequests.drop(1)
                            left.map { askAndStore(it, text, caller, span, patiently = true) }
                        },
                    )
                first to rest
            }
        val answers = asked.mapValues { (_, it) -> it.first.getUntil(deadline, late = TOO_LATE) }
        answers.forEach(::report)
        // A request that had no turn is tried again with the rest, so that is where its answer comes from.
        val there = fromMemory + answers.values.filter { it.outcome != SourceOutcome.BUSY }
        return Asked(there, asked.values.map { it.second }, deadline)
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
