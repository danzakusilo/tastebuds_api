package dev.danya.tastebuds.core.catalog

import java.lang.Character.UnicodeScript
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import java.util.UUID

/** What somebody searches for. [toString] never shows it, because it must not reach a log or an error message. */
internal class SearchText(
    text: String,
) {
    /** As typed, without control characters and extra spaces. */
    val typed: String = text.replace(CONTROL, " ").trim().replace(SPACES, " ")

    /** Letters, digits and apostrophes only, so none of these words can be an operator in the search of a source. */
    val words: List<String> =
        typed
            .lowercase(Locale.ROOT)
            .replace('’', '\'')
            .split(NOT_IN_WORD)
            .filter { word -> word.any(Char::isLetterOrDigit) }

    /** The form in which titles are compared, see [searchForm]. */
    val normalized: String = searchForm(text)

    /** True when the last word can be the start of a longer one. People see results while they are still typing. */
    val lastWordMayContinue: Boolean =
        words.lastOrNull()?.let { it.length >= SHORTEST_PREFIX && !isWrittenWithoutSpaces(it) } ?: false

    /** True when what is left to compare titles with is too short: "a!" is just "a". */
    val saysTooLittle: Boolean = normalized.codePointCount(0, normalized.length) < SHORTEST

    /** Stands for this text, among [kinds] if they matter, wherever it is remembered: a hash, so it can't be read back. */
    fun hash(kinds: Set<MediaKind> = emptySet()): UUID {
        val search = kinds.sorted().joinToString(",") + "\n" + normalized
        val digest = ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest(search.toByteArray()))
        return UUID(digest.getLong(), digest.getLong())
    }

    override fun toString(): String = "SearchText(<${typed.length} chars>)"

    private companion object {
        const val SHORTEST = 2
        const val SHORTEST_PREFIX = 3
        val NOT_IN_WORD = Regex("[^\\p{L}\\p{M}\\p{N}']+")
    }
}

private val CONTROL = Regex("\\p{Cntrl}")
private val SPACES = Regex("\\s+")
private val ACCENTS = Regex("[\\u0300-\\u036f]")
private val APOSTROPHES = Regex("['’]")
private val NOT_LETTER_OR_DIGIT = Regex("[^\\p{L}\\p{M}\\p{N}]+")
private val BAR_OR_CONTROL = Regex("[|\\p{Cntrl}\\s]+")
private val SCRIPTS_WITHOUT_SPACES =
    setOf(UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA, UnicodeScript.THAI, UnicodeScript.LAO, UnicodeScript.KHMER)

/**
 * Lower case, without accents, and with single spaces instead of punctuation: "Amélie: Part 2" becomes "amelie part 2".
 * Text that has nothing but punctuation keeps it, so that a title like "!!!" can be found. Never contains `|`.
 */
internal fun searchForm(text: String): String {
    val plain =
        Normalizer
            .normalize(Normalizer.normalize(text, Normalizer.Form.NFKD).replace(ACCENTS, ""), Normalizer.Form.NFC)
            .lowercase(Locale.ROOT)
            .replace(APOSTROPHES, "")
    return plain.replace(NOT_LETTER_OR_DIGIT, " ").trim().ifEmpty { plain.replace(BAR_OR_CONTROL, " ").trim() }
}

/** True for a word in a script that puts no spaces between words, where a search has to look inside the "words". */
internal fun isWrittenWithoutSpaces(word: String): Boolean = UnicodeScript.of(word.codePointAt(0)) in SCRIPTS_WITHOUT_SPACES
