package dev.danya.tastebuds.core.vibes.reading

import dev.danya.tastebuds.core.vibes.Note
import dev.danya.tastebuds.core.vibes.NoteFeel
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** What became of a note. [how] is a fixed word for the wide event. The rest is null when no call was made. */
internal class Answer(
    val how: String,
    val feel: NoteFeel? = null,
    val usage: Usage? = null,
    val cost: Long? = null,
    val costOfMonth: Long? = null,
)

/** Asks the model about notes, and keeps the ledger and the readings right whatever comes back. */
internal class NoteCalls(
    private val anthropic: AnthropicProperties,
    private val properties: ReadingProperties,
    private val readings: ReadingStore,
    private val ledger: CallLedger,
    rubric: String,
) : AutoCloseable {
    private val model = ModelClient(anthropic, rubric)
    private val threads = Executors.newVirtualThreadPerTaskExecutor()

    fun highestPrice(note: Note): Long = model.highestPrice(requestFor(note))

    private fun requestFor(note: Note) = model.request(note.work.kind.name, note.work.title, note.text)

    /**
     * Asks the model about [note], if the ledger allows it, and waits for the answer [until] then. The [call] goes on after that,
     * because an answer that is late is still good for the next match.
     */
    fun ask(
        note: Note,
        key: String,
        hash: ByteArray,
        call: UUID,
        until: Instant,
    ): Answer {
        val request = requestFor(note)
        val highestPrice = model.highestPrice(request)
        val refusal =
            if (Instant.now() + SHORTEST_WAIT > until) {
                "too_late"
            } else {
                ledger.reserve(call, anthropic.model, highestPrice).takeIf { it != Reservation.GRANTED }?.name
            }
        if (refusal != null) {
            readings.giveUp(hash, call)
            return Answer(refusal.lowercase())
        }
        val answer = threads.submit(Callable { call(request, key, hash, call, highestPrice) })
        return try {
            answer.get(Duration.between(Instant.now(), until).toMillis(), TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            Answer("slow", cost = highestPrice)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    /** Makes the [call], and stores its price and its answer, also when nobody waits for them any more. */
    private fun call(
        request: ByteArray,
        key: String,
        hash: ByteArray,
        call: UUID,
        highestPrice: Long,
    ): Answer {
        val result = model.send(request, key, properties.callTimeout)
        val cost = result.usage?.let(anthropic.prices::of)
        val costOfMonth = ledger.settle(call, result, cost)
        val isStillThere = keep(hash, call, result)
        val how = if (isStillThere) result.outcome.name.lowercase() else "deleted"
        return Answer(how, result.feel.takeIf { isStillThere }, result.usage, cost ?: highestPrice, costOfMonth)
    }

    /** Also remembers that the model can't read a text, because it would cost money to find that out again. */
    private fun keep(
        hash: ByteArray,
        call: UUID,
        result: CallResult,
    ): Boolean {
        val isAnswered = result.outcome == CallOutcome.READ || result.outcome == CallOutcome.UNUSABLE
        if (isAnswered) return readings.save(hash, call, result.feel)
        readings.giveUp(hash, call)
        return true
    }

    /** A call that is still running stays unfinished in the ledger. It would look like a failure of the model otherwise. */
    override fun close() {
        threads.shutdownNow()
        threads.awaitTermination(1, TimeUnit.SECONDS)
        model.close()
    }

    private companion object {
        /** With less time than this, most answers would come too late for the match. */
        val SHORTEST_WAIT: Duration = Duration.ofSeconds(3)
    }
}
