package dev.danya.tastebuds.core.vibes

import dev.danya.tastebuds.core.catalog.MediaSummary
import dev.danya.tastebuds.core.platform.BudgetAnswer
import dev.danya.tastebuds.core.platform.ClientAddress
import dev.danya.tastebuds.core.platform.RedisRequestBudget
import dev.danya.tastebuds.core.platform.RequestLimit
import dev.danya.tastebuds.core.vibes.reading.Answer
import dev.danya.tastebuds.core.vibes.reading.AnthropicProperties
import dev.danya.tastebuds.core.vibes.reading.CallLedger
import dev.danya.tastebuds.core.vibes.reading.Claim
import dev.danya.tastebuds.core.vibes.reading.NoteCalls
import dev.danya.tastebuds.core.vibes.reading.ReadingProperties
import dev.danya.tastebuds.core.vibes.reading.ReadingStore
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
    private val calls = NoteCalls(anthropic, properties, readings, ledger, rubric.text)
    private val budget = RedisRequestBudget(redis, "reading")

    private val isOn = properties.enabled ?: (anthropic.apiKey != null)

    /** Which rubric counts at the moment. */
    val version: TableVersion = rubric.version

    /**
     * Whether somebody can wait for the reading of [notes]. Those that nobody has read yet count towards what this [session] and its
     * [addresses] can have read in a day, because each can cost a call. When no call can be made now, or when nobody can count, nothing
     * is read and nothing counts. The caller has to hold the texts, or one could be read that wasn't counted.
     */
    fun accepts(
        notes: List<Note>,
        session: UUID,
        addresses: List<ClientAddress>,
    ): Boolean {
        if (!isOn) return false
        val read = readings.readOf(notes.map { it.takeId }, "$version")
        val unread = notes.filter { it.takeId !in read }
        val perAddress = RequestLimit(properties.notesPerAddressAndDay, DAY)
        val limits =
            addresses.associate { "address:${it.key}" to perAddress * it.clients } +
                ("session:$session" to RequestLimit(properties.notesPerSessionAndDay, DAY))
        return unread.isEmpty() ||
            ledger.hasRoomFor(unread.sumOf { calls.highestPrice(it) }) &&
            budget.take(unread.size, limits) == BudgetAnswer.Granted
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
            Claim.OURS -> calls.ask(note, key, hash, call, until)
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

    private fun hashOf(note: Note): ByteArray =
        MessageDigest.getInstance("SHA-256").digest("$version ${note.work.id} ${note.text}".toByteArray())

    private fun report(
        event: WideEvent,
        answers: List<Answer>,
    ) {
        answers.forEach { event.increment("reading.${it.how}") }
        val paid = answers.filter { it.cost != null }
        if (paid.isEmpty()) return
        event.put("llm.model", anthropic.model)
        event.put("llm.calls", paid.size)
        event.put("llm.tokens_in", paid.sumOf { it.usage?.allInput ?: 0 })
        event.put("llm.tokens_out", paid.sumOf { it.usage?.output ?: 0 })
        event.put("llm.cost_usd", dollars(paid.sumOf { it.cost!! }))
        paid.mapNotNull { it.costOfMonth }.maxOrNull()?.let { event.put("llm.month_cost_usd", dollars(it)) }
    }

    private fun dollars(billionths: Long): Double = BigDecimal.valueOf(billionths, CallLedger.DOLLAR_DIGITS).toDouble()

    override fun close() = calls.close()

    private companion object {
        val DAY: Duration = Duration.ofDays(1)
        val PAUSE_BETWEEN_LOOKS: Duration = Duration.ofMillis(200)
    }
}
