package dev.danya.tastebuds.core.catalog.sources

import java.time.Duration
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** What became of asking a source. The names are values of `catalog.source.*` in the wide event. */
internal enum class SourceOutcome {
    ANSWERED,

    /** It answered the same search within the last day, so it wasn't asked. */
    REMEMBERED,

    /** Our limit of requests to it was in use, so it wasn't asked. */
    BUSY,

    /** It refused or failed a moment ago, so it wasn't asked. */
    PAUSED,

    /** It said that we ask too much, or that it is overloaded. */
    REFUSED,
    FAILED,

    /** Whoever searches has sent too many searches on to the sources, so it wasn't asked. */
    OVER_LIMIT,

    /** Like [OVER_LIMIT], but as many as are allowed in a day. */
    OVER_DAILY_LIMIT,

    /** The search went on without it. What it says later is stored for the next one. */
    TOO_LATE,
}

internal data class SourceAnswer(
    val outcome: SourceOutcome,
    val found: Found? = null,
    /** Why the source failed, without anything that was searched for. */
    val failure: String? = null,
    /** With [SourceOutcome.OVER_LIMIT] and [SourceOutcome.OVER_DAILY_LIMIT]: when whoever searches may try again. */
    val retryAfter: Duration? = null,
) {
    /** False means that the source could still have something that we don't know. */
    val isAnswered get() = outcome == SourceOutcome.ANSWERED || outcome == SourceOutcome.REMEMBERED
}

/**
 * Keeps our use of one source gentle: at most [parallelRequests] at once in this process. A source that refuses gets the
 * pause it asks for. One that fails [FAILURES_BEFORE_PAUSE] times in a row gets [PAUSE_AFTER_FAILURES], because otherwise
 * every search would wait for it until the time is up.
 */
internal class SourceGuard(
    parallelRequests: Int,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private val places = Semaphore(parallelRequests)
    private val patience = Semaphore(1)
    private val failuresInARow = AtomicInteger()
    private val pausedUntil = AtomicLong(nanoTime())

    /** Runs [search] unless the source needs a rest, all places are taken, or [refusal] gives an answer in its place. */
    fun ask(
        refusal: () -> SourceAnswer? = { null },
        search: () -> Found,
    ): SourceAnswer =
        when {
            nanoTime() - pausedUntil.get() < 0 -> SourceAnswer(SourceOutcome.PAUSED)
            !places.tryAcquire() -> SourceAnswer(SourceOutcome.BUSY)
            else ->
                try {
                    refusal() ?: askNow(search)
                } finally {
                    places.release()
                }
        }

    /** Like [ask], but keeps trying while the source is busy, for up to [PATIENCE]. Only one search at a time can do that. */
    fun askWhenFree(
        refusal: () -> SourceAnswer? = { null },
        search: () -> Found,
    ): SourceAnswer {
        if (!patience.tryAcquire()) return SourceAnswer(SourceOutcome.BUSY)
        try {
            val end = nanoTime() + PATIENCE.toNanos()
            var answer = ask(refusal, search)
            while (answer.outcome == SourceOutcome.BUSY && nanoTime() < end) {
                Thread.sleep(TRY_AGAIN)
                answer = ask(refusal, search)
            }
            return answer
        } finally {
            patience.release()
        }
    }

    private fun askNow(search: () -> Found): SourceAnswer =
        try {
            SourceAnswer(SourceOutcome.ANSWERED, search()).also { failuresInARow.set(0) }
        } catch (
            // Whatever goes wrong with a source, the search goes on without it.
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            val refusal = e as? SourceRefusal
            if (e !is QueryRefusal) noteFailure(refusal?.retryAfter)
            // Other exceptions can quote the request or the answer, so only their type is safe to report.
            val failure = (e as? SourceFailure)?.message ?: e.javaClass.simpleName
            SourceAnswer(if (refusal != null) SourceOutcome.REFUSED else SourceOutcome.FAILED, failure = failure)
        }

    private fun noteFailure(retryAfter: Duration?) {
        val pause =
            when {
                failuresInARow.incrementAndGet() >= FAILURES_BEFORE_PAUSE -> maxOf(PAUSE_AFTER_FAILURES, retryAfter ?: Duration.ZERO)
                else -> retryAfter ?: return
            }
        val until = nanoTime() + minOf(pause, LONGEST_PAUSE).toNanos()
        pausedUntil.accumulateAndGet(until) { old, new -> if (new - old > 0) new else old }
    }

    companion object {
        const val FAILURES_BEFORE_PAUSE = 3
        val PAUSE_AFTER_FAILURES: Duration = Duration.ofSeconds(30)
        private val LONGEST_PAUSE = Duration.ofMinutes(5)
        private val PATIENCE = Duration.ofSeconds(5)
        private val TRY_AGAIN = Duration.ofMillis(250)
    }
}
