package dev.danya.tastebuds.core.takes

import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneOffset

/** The body of `PUT /v1/me/takes/{mediaId}`. Not a data class, because its toString would show the text. */
internal class TakeRequest(
    private val rating: BigDecimal?,
    private val text: String?,
    private val spoiler: Boolean?,
    private val loggedOn: LocalDate?,
) {
    /** The take that this asks to save. Throws [TakeRefused] when it isn't a valid one. */
    fun toTake(): Take {
        val words = text?.trim()?.takeIf { VISIBLE in it }
        if (rating == null && words == null) throw TakeRefused("A take needs a rating or a text.")
        words?.let(::check)
        loggedOn?.let(::check)
        return Take(rating?.let(::halfStep), words, spoiler ?: false, loggedOn)
    }

    private fun halfStep(rating: BigDecimal): BigDecimal =
        RATINGS.find { it.compareTo(rating) == 0 } ?: throw TakeRefused("rating must be 0.5 to 5 in half steps.")

    private fun check(text: String) {
        if (text.codePointCount(0, text.length) > LONGEST_TEXT) throw TakeRefused("text must have at most $LONGEST_TEXT characters.")
        // Postgres can't store the character 0, and half of a surrogate pair is no character.
        if ('\u0000' in text || !Charsets.UTF_8.newEncoder().canEncode(text)) throw TakeRefused("text has invalid characters.")
    }

    private fun check(loggedOn: LocalDate) {
        // Where the day starts first, today is already tomorrow for us.
        val today = LocalDate.now(EARLIEST_ZONE)
        if (loggedOn !in EARLIEST_DATE..today) throw TakeRefused("loggedOn must be between $EARLIEST_DATE and today.")
    }

    private companion object {
        const val LONGEST_TEXT = 4_000

        /** Anything but spaces, control characters and invisible ones such as U+200B. */
        val VISIBLE = Regex("[^\\p{Z}\\p{Cc}\\p{Cf}]")
        val RATINGS = (1..10).map { BigDecimal(it * 5).movePointLeft(1) }
        val EARLIEST_DATE: LocalDate = LocalDate.of(1900, 1, 1)
        val EARLIEST_ZONE: ZoneOffset = ZoneOffset.ofHours(14)
    }
}
