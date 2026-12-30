package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.catalog.sources.CoverId
import dev.danya.tastebuds.core.catalog.sources.CoverSource
import dev.danya.tastebuds.core.catalog.sources.Igdb
import dev.danya.tastebuds.core.catalog.sources.KeyRefusal
import dev.danya.tastebuds.core.catalog.sources.SourceClient
import dev.danya.tastebuds.core.catalog.sources.SourceFailure
import dev.danya.tastebuds.core.catalog.sources.SourceRefusal
import dev.danya.tastebuds.core.catalog.sources.Tmdb
import dev.danya.tastebuds.core.platform.ConditionalOnRole
import dev.danya.tastebuds.core.platform.Role
import dev.danya.tastebuds.core.platform.WorkerJobs
import dev.danya.tastebuds.observability.WideEvent
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Gets the pictures of films and series from TMDB and those of games from IGDB, and deletes them when we may no longer use
 * them. It sends only ids that Wikidata lists. A search never waits for this, and what somebody typed never gets there.
 */
@Component
@ConditionalOnRole(Role.WORKER)
internal class CoversJob(
    private val store: CoverStore,
    private val turns: CoverTurns,
    private val jobs: WorkerJobs,
    client: SourceClient,
    tmdb: TmdbProperties,
    igdb: IgdbProperties,
) : AutoCloseable {
    /** Those that we have a key for. The games are first, because one request is enough for all of them. */
    private val sources: List<CoverSource> =
        listOfNotNull(
            igdb.clientId?.let { Igdb(client, igdb.url, igdb.tokenUrl, it, checkNotNull(igdb.clientSecret)) },
            tmdb.accessToken?.let { Tmdb(client, tmdb.url, it) },
        )
    private val inUse = sources.map { it.service }.toSet()
    private val threads = Executors.newVirtualThreadPerTaskExecutor()

    // At a fixed rate each run has a thread of its own. With a fixed delay, the other jobs would wait for the minutes that this can take.
    @Scheduled(initialDelayString = INTERVAL, fixedRateString = INTERVAL)
    fun fetchCovers() {
        sources.filter { turns.isFree(it.service) && store.isAnythingDue(it.service) }.forEach { source ->
            jobs.runInSteps("fetch_covers", "catalog.covers.answered") { takeTurn(source) }
        }
    }

    @Scheduled(initialDelayString = INTERVAL, fixedRateString = INTERVAL)
    fun deleteCovers() {
        if (!store.isAnythingToDelete(inUse)) return
        jobs.runInSteps("delete_covers", "catalog.covers.deleted") { store.delete(inUse, DELETED_AT_ONCE) }
    }

    /**
     * Asks about the best known works until there is a problem or the time is up. Returns how many it got an answer for. After a
     * problem the service has a pause, so there is no next turn.
     */
    private fun takeTurn(source: CoverSource): Int {
        val turn = turns.take(source.service) ?: return 0
        val end = System.nanoTime() + ASKING_IN_ONE_TURN.toNanos()
        val works = store.due(source.service, WORKS_IN_ONE_TURN)
        val groups = works.entries.chunked(source.idsPerRequest * source.requestsAtOnce).iterator()
        var answered = 0
        var problem: Throwable? = null
        while (problem == null && groups.hasNext() && System.nanoTime() - end < 0) {
            val start = System.nanoTime()
            val answers = ask(source, groups.next())
            answered += answers.works
            problem = answers.problem
            if (problem == null) Thread.sleep(source.interval.minusNanos(System.nanoTime() - start).coerceAtLeast(Duration.ZERO))
        }
        if (works.isNotEmpty()) report(source, problem)
        turns.end(turn, problem?.let(::pauseAfter) ?: Duration.ZERO)
        return answered
    }

    private class Answers(
        /** How many works they are about. */
        val works: Int,
        /** The one that needs the longest pause, if there was one. */
        val problem: Throwable?,
    )

    /** Sends the requests for [works] together and stores the answers. */
    private fun ask(
        source: CoverSource,
        works: List<Map.Entry<UUID, CoverId>>,
    ): Answers {
        val requests = works.chunked(source.idsPerRequest)
        val running = threads.invokeAll(requests.map { Callable { answerTo(it, source) } }, LONGEST_ANSWER.toSeconds(), TimeUnit.SECONDS)
        val (answered, failed) = requests.zip(running).partition { (_, answer) -> answer.state() == Future.State.SUCCESS }
        val covers = answered.flatMap { (_, answer) -> answer.get().entries }.associate { it.toPair() }
        store.save(source.service, works.associate { it.toPair() }, covers)

        val problems = failed.map { (request, answer) -> request to problemOf(answer) }
        // Neither a key nor a limit has to do with the work.
        val suspicious = problems.filter { (_, problem) -> problem !is KeyRefusal && problem !is SourceRefusal }
        store.postpone(suspicious.flatMap { (request, _) -> request.map { it.key } }, AFTER_FAILURE)
        return Answers(covers.size, problems.map { it.second }.maxByOrNull(::pauseAfter))
    }

    /** The address of the picture for each work of [request], or null for one without. */
    private fun answerTo(
        request: List<Map.Entry<UUID, CoverId>>,
        source: CoverSource,
    ): Map<UUID, String?> {
        val covers = source.covers(request.map { it.value.value }.distinct())
        return request.associate { (work, id) -> work to covers[id.value] }
    }

    private fun problemOf(answer: Future<*>): Throwable =
        try {
            answer.get()
            error("There is no problem")
        } catch (e: ExecutionException) {
            e.cause ?: e
        } catch (_: CancellationException) {
            SourceFailure("took longer than ${LONGEST_ANSWER.toSeconds()} s")
        }

    private fun pauseAfter(problem: Throwable): Duration =
        when (problem) {
            is SourceRefusal -> problem.retryAfter
            is KeyRefusal -> AFTER_KEY_REFUSAL
            else -> AFTER_FAILURE_OF_SERVICE
        }

    private fun report(
        source: CoverSource,
        problem: Throwable?,
    ) {
        val event = WideEvent.current() ?: return
        val name = source.service.name.lowercase()
        val outcome =
            when (problem) {
                null -> "answered"
                is KeyRefusal -> "key_refused"
                is SourceRefusal -> "refused"
                else -> "failed"
            }
        event.put("catalog.source.$name", outcome)
        // Other exceptions can quote the request or the answer, so only their type is safe to report.
        problem?.let { event.put("catalog.failure.$name", (it as? SourceFailure)?.message ?: it.javaClass.simpleName) }
    }

    override fun close() = threads.close()

    private companion object {
        const val INTERVAL = "\${tastebuds.covers.interval}"
        const val DELETED_AT_ONCE = 1_000

        /** Finding out which works are due takes long when there are many, so a turn is about more than one group of requests. */
        const val WORKS_IN_ONE_TURN = 500
        val ASKING_IN_ONE_TURN: Duration = Duration.ofMinutes(1)
        val LONGEST_ANSWER: Duration = Duration.ofSeconds(8)

        /** Short enough that a new key works soon. */
        val AFTER_KEY_REFUSAL: Duration = Duration.ofMinutes(10)
        val AFTER_FAILURE_OF_SERVICE: Duration = Duration.ofMinutes(5)
        val AFTER_FAILURE: Duration = Duration.ofHours(1)
    }
}
