package dev.danya.tastebuds.core.vibes

import dev.danya.tastebuds.core.catalog.KnownWork
import dev.danya.tastebuds.core.catalog.MediaKind
import dev.danya.tastebuds.core.catalog.searchForm
import java.security.MessageDigest
import java.util.HexFormat

/** Which word table has computed something. Only what has the same version can be compared. */
data class TableVersion(
    /** A higher number replaces what a lower one has computed. Raise it in the table, also when [WordTable.feelOf] changes. */
    val number: Int,
    /** Two tables can get the same number, for example when a change is taken back and another one follows. */
    val checksum: String,
) {
    override fun toString() = "$number-$checksum"
}

/**
 * Computes how a work feels from the words that describe it: its genres and topics, and its description if that is as short as
 * the ones in Wikidata ("2016 film by Barry Jenkins"). `vibes/words.txt` says what each word means on the axes.
 */
internal class WordTable(
    table: String,
    val version: TableVersion,
) {
    private class Meaning(
        val values: Map<VibeAxis, Double>,
        val isHeavy: Boolean,
    ) {
        /** False for a word that says nothing about the feel. */
        val counts = values.isNotEmpty()
    }

    private val meanings: Map<String, Meaning>
    private val musicMeanings: Map<String, Meaning>
    private val compositionMeanings: Map<String, Meaning>

    init {
        val sections = mutableMapOf(GENERAL to mutableListOf<String>())
        var section = GENERAL
        table.lines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }.forEach { line ->
            if (line.startsWith('[')) {
                section = line
                sections[section] = mutableListOf()
            } else {
                sections.getValue(section) += line
            }
        }
        require(sections.keys == SECTIONS) { "the table needs $SECTIONS" }
        meanings = read(sections.getValue(GENERAL) + sections.getValue(NOTHING)) + read(sections.getValue(HEAVY), areHeavy = true)
        compositionMeanings = read(sections.getValue(COMPOSITIONS))
        musicMeanings = meanings + read(sections.getValue(MUSIC)) + compositionMeanings
    }

    private val longestPhrase = musicMeanings.keys.maxOf { it.split(' ').size }

    /** By phrase, in the form of [searchForm]. */
    private fun read(
        lines: List<String>,
        areHeavy: Boolean = false,
    ): Map<String, Meaning> {
        val read = mutableMapOf<String, Meaning>()
        lines.forEach { line ->
            val values = line.substringAfter(':', "").split(',').filter { it.isNotBlank() }
            val meaning = Meaning(values.associate(::value), areHeavy)
            line.substringBefore(':').split('/').map(::searchForm).forEach { phrase ->
                require(read.put(phrase, meaning) == null) { "twice in the table: $phrase" }
            }
        }
        return read
    }

    /** `tension 8`: a name of [VibeAxis] and a value from -10 to 10. */
    private fun value(text: String): Pair<VibeAxis, Double> {
        val (axis, value) = text.trim().split(' ')
        require(value.toInt() in -FULL..FULL) { "not from -$FULL to $FULL: $text" }
        return VibeAxis.valueOf(axis.uppercase()) to value.toDouble() / FULL
    }

    /** Null when the words say too little to compare the work with others. */
    fun feelOf(work: KnownWork): Feel? {
        val weights = weightedMeanings(work)
        val isHeavy = weights.keys.any { it.isHeavy }
        val values =
            VibeAxis.entries.map { axis ->
                val about = weights.filterKeys { axis in it.values }
                val value =
                    about.entries.sumOf { (meaning, weight) -> meaning.values.getValue(axis) * weight } / (about.values.sum() + DOUBT)
                if (isHeavy) value.coerceIn(HEAVY_RANGES[axis] ?: ANY) else value
            }
        val feel = Feel(FloatArray(values.size) { values[it].toFloat() })
        return feel.takeIf { VibeAxis.entries.count { axis -> feel[axis] !in -CLEAR..CLEAR } >= CLEAR_AXES }
    }

    /** What is known about a work, with weights. Each line of the table counts once, and the first tags count most. */
    private fun weightedMeanings(work: KnownWork): Map<Meaning, Double> {
        val known = if (work.summary.kind in MUSIC_KINDS) musicMeanings else meanings
        val weights = LinkedHashMap<Meaning, Double>()
        work.tags.forEachIndexed { place, tag ->
            val words = meaningsIn(tag, known)
            val isUnderstood = null !in words
            val weight = maxOf(LEAST_WEIGHT, 1 - place * WEIGHT_LOST_PER_PLACE)
            words.filterNotNull().filter { isUnderstood || it.isHeavy }.forEach { weights.putIfAbsent(it, weight) }
        }
        val description =
            work.description
                ?.takeIf { it.length <= LONGEST_LABEL }
                ?.let { meaningsIn(it, known) }
                .orEmpty()
        // "American crime film" comes first, and then a name or a sentence, whose words can mean anything.
        val outsideOfTags = (description.takeWhile { it != null } + description.filter { it?.isHeavy == true }).toMutableList()
        // The name of a composition says what it is: a nocturne, a requiem, something in a minor key.
        if (work.summary.kind == MediaKind.MUSIC_WORK) outsideOfTags += meaningsIn(work.summary.title, compositionMeanings)
        outsideOfTags.filterNotNull().forEach { weights.putIfAbsent(it, WEIGHT_OUTSIDE_OF_TAGS) }
        return weights.filterKeys { it.counts }
    }

    /**
     * What the phrases in [text] mean, with null for a word that isn't [known], except for numbers. Of two phrases that start at
     * the same word, it is the longer one.
     */
    private fun meaningsIn(
        text: String,
        known: Map<String, Meaning>,
    ): List<Meaning?> {
        val words = searchForm(text).split(' ')
        val found = mutableListOf<Meaning?>()
        var start = 0
        while (start < words.size) {
            val longest = minOf(longestPhrase, words.size - start)
            val length = (longest downTo 1).find { words.subList(start, start + it).joinToString(" ") in known }
            if (length != null) {
                found += known[words.subList(start, start + length).joinToString(" ")]
            } else if (!NUMBER.matches(words[start])) {
                found += null
            }
            start += length ?: 1
        }
        return found
    }

    companion object {
        /** The value of an axis in the table that means 1. */
        private const val FULL = 10

        /** Pulls an axis that only one word speaks about towards 0. */
        private const val DOUBT = 0.5
        private const val WEIGHT_LOST_PER_PLACE = 0.04
        private const val LEAST_WEIGHT = 0.4
        private const val WEIGHT_OUTSIDE_OF_TAGS = 0.7
        private const val LONGEST_LABEL = 200

        /** Years and decades. */
        private val NUMBER = Regex("""\d+(s|st|nd|rd|th)?""")

        // The headings in the table. What each one means is written there.
        private const val GENERAL = ""
        private const val HEAVY = "[heavy]"
        private const val NOTHING = "[nothing]"
        private const val MUSIC = "[music]"
        private const val COMPOSITIONS = "[compositions]"
        private val SECTIONS = setOf(GENERAL, HEAVY, NOTHING, MUSIC, COMPOSITIONS)
        private val MUSIC_KINDS = setOf(MediaKind.MUSIC_ALBUM, MediaKind.MUSIC_TRACK, MediaKind.MUSIC_WORK)

        private val ANY = -1.0..1.0
        private val ZERO = 0.0..0.0

        /** Whatever else is said about a work with a heavy word, nobody may read that it is warm, funny or a joy. */
        private val HEAVY_RANGES =
            mapOf(
                VibeAxis.WARMTH to ZERO,
                VibeAxis.HUMOR to ZERO,
                VibeAxis.NOSTALGIA to ZERO,
                VibeAxis.ROMANCE to ZERO,
                VibeAxis.VALENCE to -1.0..0.0,
                VibeAxis.TEXTURE to -1.0..0.0,
                VibeAxis.MELANCHOLY to 0.0..1.0,
                VibeAxis.TENSION to 0.0..1.0,
            )

        /** We know enough about a work when this many axes are this far from 0. */
        private const val CLEAR = 0.15
        private const val CLEAR_AXES = 3

        /** `version 3 1f0c21aa`: the number and the checksum of everything below it. */
        private val VERSION = Regex("""version (\d+) ([0-9a-f]{8})""")

        fun load(): WordTable {
            val (firstLine, table) = checkNotNull(WordTable::class.java.getResource("/vibes/words.txt")).readText().split('\n', limit = 2)
            val match = checkNotNull(VERSION.matchEntire(firstLine)) { "words.txt has to begin with its version" }
            val (number, checksum) = match.destructured
            val hash = MessageDigest.getInstance("SHA-256").digest(table.toByteArray())
            val expected = HexFormat.of().formatHex(hash, 0, checksum.length / 2)
            // Without a higher number the worker would leave everything as the old table computed it.
            check(checksum == expected) { "words.txt has changed: raise the number in its first line, and write $expected behind it" }
            return WordTable(table, TableVersion(number.toInt(), checksum))
        }
    }
}
