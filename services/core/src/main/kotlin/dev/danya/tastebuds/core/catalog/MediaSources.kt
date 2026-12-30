package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.catalog.sources.MediaSource
import dev.danya.tastebuds.core.catalog.sources.SourceAnswer
import dev.danya.tastebuds.core.catalog.sources.SourceOutcome
import dev.danya.tastebuds.core.platform.BudgetAnswer
import dev.danya.tastebuds.core.platform.ClientAddress
import dev.danya.tastebuds.core.platform.RequestBudget
import dev.danya.tastebuds.core.platform.RequestLimit
import dev.danya.tastebuds.observability.WideEvent
import io.micrometer.observation.ObservationRegistry
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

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
 * Asks the sources and stores what they find. A search waits for them for [timeout] at most, or not at all. What a source
 * says later is there for the next search.
 */
internal class MediaSources(
    private val sources: List<MediaSource>,
    private val store: MediaStore,
    private val budget: RequestBudget,
    private val underWay: SearchesUnderWay,
    private val perAddressAndDay: Int,
    private val timeout: Duration,
    observations: ObservationRegistry,
) : AutoCloseable {
    private val threads = Executors.newVirtualThreadPerTaskExecutor()
    private val sender = SourceRequests(store, budget, observations, threads)

    /**
     * What became of asking: the answers that are [there], and requests that are [running]. These go on and store what they
     * find, whether somebody waits for them or not. Waiting ends at the [deadline].
     */
    inner class Asked(
        private val there: List<SourceAnswer>,
        private val running: List<RunningRequests> = emptyList(),
        private val deadline: Long = 0,
        private val isUnderWay: () -> Boolean = { false },
    ) {
        /** True when some source was being asked at the start. */
        val isAsking = running.isNotEmpty()

        private val first by lazy {
            running.map { it.first.getUntil(deadline, late = TOO_LATE).also { answer -> report(it.source, answer) } }
        }

        /** True when some source is still being asked, so that the same search finds more in a moment. */
        fun isStillAsking() = isAsking && isUnderWay()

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

    /** Sends the requests and doesn't wait for them. When the same search is under way already, it only follows that one. */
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
        val search = text.hash(kinds)
        return when {
            open.isEmpty() -> Asked(fromMemory)
            underWay.begin(search) -> askNow(search, open, text, caller, fromMemory, deadline)
            underWay.isRunning(search) -> Asked(fromMemory, follow(search, open, deadline), deadline) { underWay.isRunning(search) }
            else -> Asked(fromMemory + open.map { answerAfter(it).also { answer -> report(it.source, answer) } })
        }
    }

    private fun askNow(
        search: UUID,
        requests: List<SourceRequest>,
        text: SearchText,
        caller: SearchCaller,
        fromMemory: List<SourceAnswer>,
        deadline: Long,
    ): Asked {
        val refusal = refusalOf(caller)
        if (refusal != null) {
            underWay.forget(search)
            requests.forEach { report(it.source, refusal) }
            return Asked(fromMemory + refusal)
        }
        val isOver = AtomicBoolean()
        val running =
            sender.run(requests, text, caller) {
                underWay.end(search)
                isOver.set(true)
            }
        return Asked(fromMemory, running, deadline) {
            // Whoever gets a complete answer and searches again wants to try the sources that failed.
            if (isOver.get()) underWay.forget(search)
            !isOver.get()
        }
    }

    /** What becomes of [requests] that the same [search] has sent before, maybe in another instance. */
    private fun follow(
        search: UUID,
        requests: List<SourceRequest>,
        deadline: Long,
    ): List<RunningRequests> =
        requests.map { request ->
            val answer =
                threads.submit(
                    Callable {
                        while (underWay.isRunning(search) && System.nanoTime() < deadline) Thread.sleep(LOOK_AGAIN)
                        if (underWay.isRunning(search)) TOO_LATE else answerAfter(request)
                    },
                )
            RunningRequests(request.source, answer, CompletableFuture.completedFuture(emptyList()))
        }

    /** What became of a request that the same search sent a moment ago. */
    private fun answerAfter(request: SourceRequest) =
        SourceAnswer(if (request in store.answered(listOf(request))) SourceOutcome.REMEMBERED else SourceOutcome.PAUSED)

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

    private fun <T> Future<T>.getUntil(
        deadline: Long,
        late: T,
    ): T =
        try {
            get(maxOf(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)
        } catch (_: TimeoutException) {
            late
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
        private val TOO_LATE = SourceAnswer(SourceOutcome.TOO_LATE)
        private val LOOK_AGAIN = Duration.ofMillis(200)
    }
}
