package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.catalog.sources.MediaSource
import dev.danya.tastebuds.core.catalog.sources.SourceAnswer
import dev.danya.tastebuds.core.catalog.sources.SourceOutcome
import dev.danya.tastebuds.observability.WideEvent
import io.micrometer.observation.Observation
import io.micrometer.observation.ObservationRegistry
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Callable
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
    val hash: UUID = text.hash(kinds)
}

/**
 * Searches our database, after asking the sources to fill it. Only the first page of a search asks them, so the pages
 * after it come from the same rows. A search waits [sourcesTimeout] at most. A source that needs longer gets
 * [LONGEST_ANSWER], and what it says is stored for the next search.
 */
internal class MediaSearch(
    private val sources: List<MediaSource>,
    private val store: MediaStore,
    private val sourcesTimeout: Duration,
    private val observations: ObservationRegistry,
) : AutoCloseable {
    private val threads = Executors.newVirtualThreadPerTaskExecutor()
    private val timer = Executors.newSingleThreadScheduledExecutor()

    fun search(
        text: SearchText,
        kinds: Set<MediaKind>,
        cursor: String?,
    ): MediaPage {
        val hash = text.hash(kinds)
        val after = cursor?.let { SearchCursor.decode(it, hash) ?: throw SearchRefused("The cursor doesn't belong to this search.") }
        val anySourceAnswered = after != null || askSources(text, kinds)
        val found = store.search(text, kinds, after, PAGE_SIZE + 1)
        if (found.isEmpty() && !anySourceAnswered) throw SourcesUnavailable()
        val page = found.take(PAGE_SIZE)
        WideEvent.current()?.put("catalog.results", page.size)
        return MediaPage(
            items = page.map { it.media },
            nextCursor = if (found.size > PAGE_SIZE) SearchCursor.encode(hash, page.last().position) else null,
        )
    }

    /** False when no source has answered this search, neither now nor within the last day. */
    private fun askSources(
        text: SearchText,
        kinds: Set<MediaKind>,
    ): Boolean {
        val deadline = System.nanoTime() + sourcesTimeout.toNanos()
        val requests = sources.flatMap { source -> source.requests(kinds).map { SourceRequest(source, it, text) } }
        val (remembered, open) = store.answered(requests).let { answered -> requests.partition { it in answered } }
        val span = observations.currentObservation
        val asked =
            open.distinctBy { it.source.name }.associateWith { request ->
                val answer = threads.submit(Callable { askAndStore(request, text, span) })
                timer.schedule({ answer.cancel(true) }, LONGEST_ANSWER.toNanos(), TimeUnit.NANOSECONDS)
                answer
            }
        val answers = asked.mapValues { (_, answer) -> answer.getUntil(deadline) }
        remembered.forEach { report(it.source, SourceAnswer(SourceOutcome.REMEMBERED)) }
        answers.forEach { (request, answer) -> report(request.source, answer) }
        return remembered.isNotEmpty() || answers.values.any { it.outcome == SourceOutcome.ANSWERED }
    }

    private fun Future<SourceAnswer>.getUntil(deadline: Long): SourceAnswer =
        try {
            get(maxOf(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)
        } catch (_: TimeoutException) {
            SourceAnswer(SourceOutcome.TOO_LATE)
        }

    private fun askAndStore(
        request: SourceRequest,
        text: SearchText,
        parent: Observation?,
    ): SourceAnswer {
        val answer = ask(request, text, parent)
        if (answer.outcome != SourceOutcome.ANSWERED) return answer
        return try {
            store.save(request, answer.found)
            answer
        } catch (e: DataAccessException) {
            // The search may be over, and then nobody else would hear of it.
            log.error("Storing the answer of {} failed", request.source.name, e)
            SourceAnswer(SourceOutcome.FAILED, failure = "its answer could not be stored")
        }
    }

    /** The span says which source and how it went, never what was searched for. */
    private fun ask(
        request: SourceRequest,
        text: SearchText,
        parent: Observation?,
    ): SourceAnswer {
        val span = Observation.createNotStarted("catalog.source", observations).parentObservation(parent)
        span.lowCardinalityKeyValue("catalog.source", request.source.name).start()
        var outcome = SourceOutcome.FAILED
        try {
            return request.source.guard
                .ask { request.source.search(text, request.kinds) }
                .also { outcome = it.outcome }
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

    override fun close() {
        threads.close()
        timer.shutdownNow()
    }

    private companion object {
        const val PAGE_SIZE = 20
        val LONGEST_ANSWER: Duration = Duration.ofSeconds(8)
        val log: Logger = LoggerFactory.getLogger(MediaSearch::class.java)
    }
}
