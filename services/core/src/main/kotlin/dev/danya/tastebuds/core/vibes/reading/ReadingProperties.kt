package dev.danya.tastebuds.core.vibes.reading

import org.springframework.boot.context.properties.ConfigurationProperties
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.URI
import java.time.Duration

/** The language model that reads what people write. Not a data class, because its toString would show the key. */
@ConfigurationProperties("tastebuds.anthropic")
class AnthropicProperties(
    apiKey: String?,
    val url: URI,
    val model: String,
    val prices: Prices,
) {
    /** Null when there is none, and then nothing is sent. */
    internal val apiKey: String? = apiKey?.trim()?.takeIf { it.isNotEmpty() }

    init {
        // The HTTP client would quote a key that it can't send in its error message.
        require(this.apiKey?.all { it in '!'..'~' } != false) { "tastebuds.anthropic.api-key has characters that no key has" }
    }

    /** In dollars for a million tokens. */
    class Prices(
        input: BigDecimal,
        cacheWrite: BigDecimal,
        cacheRead: BigDecimal,
        output: BigDecimal,
    ) {
        private val input = forOneToken(input)
        private val cacheWrite = forOneToken(cacheWrite)
        private val cacheRead = forOneToken(cacheRead)
        private val output = forOneToken(output)

        /** In billionths of a dollar, like every price here. */
        internal fun of(usage: Usage): Long =
            usage.input * input + usage.cacheWrites * cacheWrite + usage.cacheReads * cacheRead + usage.output * output

        internal fun highestOf(
            input: Int,
            output: Int,
        ): Long = input * maxOf(this.input, cacheWrite, cacheRead) + output * this.output

        private fun forOneToken(dollarsPerMillion: BigDecimal): Long {
            require(dollarsPerMillion.signum() > 0) { "a price under tastebuds.anthropic.prices is missing" }
            return dollarsPerMillion
                .movePointRight(
                    CallLedger.DOLLAR_DIGITS - MILLION_DIGITS,
                ).setScale(0, RoundingMode.CEILING)
                .longValueExact()
        }

        private companion object {
            const val MILLION_DIGITS = 6
        }
    }
}

@ConfigurationProperties("tastebuds.reading")
class ReadingProperties(
    /** Whether matches wait for the reading of a text. Without a value, they do when this process has a key itself. */
    val enabled: Boolean?,
    /** For everything together, in a calendar month (UTC). */
    val dollarsPerMonth: BigDecimal,
    /** The same for a day, so that nobody can spend the whole month at once. */
    val dollarsPerDay: BigDecimal,
    val notesPerSessionAndDay: Int,
    val notesPerAddressAndDay: Int,
    /**
     * For one call to the model, from the start to the last byte. A match doesn't wait that long. The call goes on without it, because
     * a call that is slow is no failure, and the next match can use the answer.
     */
    val callTimeout: Duration,
) {
    init {
        require(minOf(dollarsPerMonth, dollarsPerDay).signum() >= 0) { "the dollars of tastebuds.reading must not be negative" }
        require(minOf(notesPerSessionAndDay, notesPerAddressAndDay) >= 0) { "the limits of tastebuds.reading must not be negative" }
    }
}

/** The tokens of one call, as the model counts them. */
internal class Usage(
    /** Without those that were written to the cache or came from it. */
    val input: Long,
    val cacheWrites: Long,
    val cacheReads: Long,
    val output: Long,
) {
    val allInput = input + cacheWrites + cacheReads

    companion object {
        val NONE = Usage(0, 0, 0, 0)
    }
}
