package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.catalog.sources.Found
import dev.danya.tastebuds.core.catalog.sources.MediaSource
import dev.danya.tastebuds.core.catalog.sources.SourceAnswer
import dev.danya.tastebuds.core.catalog.sources.SourceFailure
import dev.danya.tastebuds.core.catalog.sources.SourceOutcome
import dev.danya.tastebuds.core.platform.BudgetAnswer
import dev.danya.tastebuds.core.platform.RequestBudget
import dev.danya.tastebuds.core.platform.RequestLimit
import io.micrometer.observation.Observation
import io.micrometer.observation.ObservationRegistry
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.sql.SQLException
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil

/** The requests to one [source]: the [first], and then the [rest]. */
internal class RunningRequests(
    val source: MediaSource,
    val first: Future<SourceAnswer>,
    val rest: Future<List<SourceAnswer>>,
)

/** Sends requests to the sources within their limits, and stores the answers. A source may take [LONGEST_ANSWER]. */
internal class SourceRequests(
    private val store: MediaStore,
    private val budget: RequestBudget,
    private val observations: ObservationRegistry,
    private val threads: ExecutorService,
) {
    /** Calls [whenOver] when no source is being asked any more, before the last of the answers is there. */
    fun run(
        requests: List<SourceRequest>,
        text: SearchText,
        caller: SearchCaller,
        whenOver: () -> Unit,
    ): List<RunningRequests> {
        val span = observations.currentObservation
        val bySource = requests.groupBy { it.source }
        val left = AtomicInteger(bySource.size)

        fun sourceIsDone() {
            if (left.decrementAndGet() == 0) whenOver()
        }
        return bySource.map { (source, itsRequests) ->
            val isOnlyOne = itsRequests.size == 1
            val first =
                threads.submit(
                    Callable {
                        askAndStore(itsRequests.first(), text, caller, span, patiently = false)
                            .also { if (isOnlyOne && it.outcome != SourceOutcome.BUSY) sourceIsDone() }
                    },
                )
            val rest =
                threads.submit(
                    Callable {
                        val isOpen = first.get().outcome == SourceOutcome.BUSY
                        val others = if (isOpen) itsRequests else itsRequests.drop(1)
                        others
                            .map { askAndStore(it, text, caller, span, patiently = true) }
                            .also { if (others.isNotEmpty()) sourceIsDone() }
                    },
                )
            RunningRequests(source, first, rest)
        }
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

    private companion object {
        val MINUTE: Duration = Duration.ofMinutes(1)
        val LONGEST_ANSWER: Duration = Duration.ofSeconds(8)
        const val MAX_CAUSES = 16
        val log: Logger = LoggerFactory.getLogger(SourceRequests::class.java)
    }
}
