package dev.danya.tastebuds.core.vibes

import dev.danya.tastebuds.core.catalog.MediaSummary
import dev.danya.tastebuds.core.platform.BudgetAnswer
import dev.danya.tastebuds.core.platform.ClientAddress
import dev.danya.tastebuds.core.platform.RedisRequestBudget
import dev.danya.tastebuds.core.platform.RequestLimit
import dev.danya.tastebuds.core.vibes.reading.AnthropicProperties
import dev.danya.tastebuds.core.vibes.reading.CallLedger
import dev.danya.tastebuds.core.vibes.reading.CallOutcome
import dev.danya.tastebuds.core.vibes.reading.CallResult
import dev.danya.tastebuds.core.vibes.reading.Claim
import dev.danya.tastebuds.core.vibes.reading.ModelClient
import dev.danya.tastebuds.core.vibes.reading.ReadingProperties
import dev.danya.tastebuds.core.vibes.reading.ReadingStore
import dev.danya.tastebuds.core.vibes.reading.Reservation
import dev.danya.tastebuds.core.vibes.reading.Usage
import dev.danya.tastebuds.observability.WideEvent
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** What somebody has written about a [work]. Not a data class, because its toString would show the text. */
class Note(
    val takeId: UUID,
    val work: MediaSummary,
    val text: String,
)

/** Has a language model read what people write. Every way to spend money on that goes through here. */
@Component
class NoteReader internal constructor(
    private val anthropic: AnthropicProperties,
    private val properties: ReadingProperties,
    private val readings: ReadingStore,
    private val ledger: CallLedger,
    redis: StringRedisTemplate,
) : AutoCloseable {
    private val rubric = VersionedText.load("/vibes/rubric.md")
    private val model = ModelClient(anthropic, rubric.text)

    private val budget = RedisRequestBudget(redis, "reading")
    private val isOn = properties.enabled ?: (anthropic.apiKey != null)

    /** Which rubric counts at the moment. */
    val version: TableVersion = rubric.version

    /**
     * Whether somebody can wait for the reading of the texts of [takes]. Those that nobody has read yet count towards what this
     * [session] and its [addresses] can have read in a day, because each can cost a call. When nobody can count, nothing is read.
     */
    fun accepts(
        takes: Collection<UUID>,
        session: UUID,
        addresses: List<ClientAddress>,
    ): Boolean {
        val unread = if (isOn) takes.size - readings.countRead(takes, "$version") else 0
        val perAddress = RequestLimit(properties.notesPerAddressAndDay, DAY)
        val limits =
            addresses.associate { "address:${it.key}" to perAddress * it.clients } +
                ("session:$session" to RequestLimit(properties.notesPerSessionAndDay, DAY))
        return isOn && (unread == 0 || budget.take(unread, limits) == BudgetAnswer.Granted)
    }

    /**
     * What [notes] say, by the id of the work. A note is missing when nobody could read it before [until], or when it says nothing.
     * Every note is sent once at most.
     */
    fun read(
        notes: List<Note>,
        until: Instant,
    ): Map<UUID, NoteFeel> {
        val answers =
            Executors.newVirtualThreadPerTaskExecutor().use { threads ->
                notes.map { note -> threads.submit(Callable { read(note, until) }) }.map { it.get() }
            }
        WideEvent.current()?.let { report(it, answers) }
        return notes
            .zip(answers)
            .mapNotNull { (note, answer) -> answer.feel?.takeIf(::saysSomething)?.let { note.work.id to it } }
            .toMap()
    }

    private fun saysSomething(feel: NoteFeel) = feel.sureness.any { it > 0 }

    /** [how] is a fixed word for the wide event. The rest is null when no call was made. */
    private class Answer(
        val how: String,
        val feel: NoteFeel? = null,
        val usage: Usage? = null,
        val cost: Long? = null,
        val costOfMonth: Long? = null,
    )

    private fun read(
        note: Note,
        until: Instant,
    ): Answer {
        val key = anthropic.apiKey ?: return Answer("no_key")
        val hash = hashOf(note)
        val call = UUID.randomUUID()
        return when (readings.claim(hash, note.takeId, note.text, "$version", call)) {
            Claim.TEXT_IS_GONE -> Answer("deleted")
            Claim.TAKEN -> waitForOther(hash, until)
            Claim.OURS -> ask(note, key, hash, call, until)
        }
    }

    private fun waitForOther(
        hash: ByteArray,
        until: Instant,
    ): Answer {
        var reading = readings.find(hash)
        while (reading?.isDone == false && Instant.now() < until) {
            Thread.sleep(PAUSE_BETWEEN_LOOKS)
            reading = readings.find(hash)
        }
        return when (reading?.isDone) {
            true -> Answer("known", reading.feel)
            false -> Answer("too_late")
            null -> Answer("other_failed")
        }
    }

    private fun ask(
        note: Note,
        key: String,
        hash: ByteArray,
        call: UUID,
        until: Instant,
    ): Answer {
        val request = model.request(note.work.kind.name, note.work.title, note.text)
        val highestPrice = model.highestPrice(request)
        val refusal =
            if (Instant.now() + properties.callTimeout > until) {
                "too_late"
            } else {
                ledger.reserve(call, anthropic.model, highestPrice).takeIf { it != Reservation.GRANTED }?.name
            }
        if (refusal != null) {
            readings.giveUp(hash, call)
            return Answer(refusal.lowercase())
        }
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

    private fun hashOf(note: Note): ByteArray =
        MessageDigest.getInstance("SHA-256").digest("$version ${note.work.id} ${note.text}".toByteArray())

    private fun report(
        event: WideEvent,
        answers: List<Answer>,
    ) {
        answers.forEach { event.increment("reading.${it.how}") }
        val calls = answers.filter { it.cost != null }
        if (calls.isEmpty()) return
        event.put("llm.model", anthropic.model)
        event.put("llm.calls", calls.size)
        event.put("llm.tokens_in", calls.sumOf { it.usage?.allInput ?: 0 })
        event.put("llm.tokens_out", calls.sumOf { it.usage?.output ?: 0 })
        event.put("llm.cost_usd", dollars(calls.sumOf { it.cost!! }))
        event.put("llm.month_cost_usd", dollars(calls.maxOf { it.costOfMonth!! }))
    }

    private fun dollars(billionths: Long): Double = BigDecimal.valueOf(billionths, CallLedger.DOLLAR_DIGITS).toDouble()

    override fun close() = model.close()

    private companion object {
        val DAY: Duration = Duration.ofDays(1)
        val PAUSE_BETWEEN_LOOKS: Duration = Duration.ofMillis(200)
    }
}
