package dev.danya.tastebuds.core.matching

import dev.danya.tastebuds.core.catalog.MediaKind
import dev.danya.tastebuds.core.vibes.Feel
import dev.danya.tastebuds.core.vibes.VibeAxis
import kotlin.math.abs

/** What we call one end of an axis. */
internal class Wording(
    /** Fits into "the same slow, warm feel". */
    val adjective: String,
    /** A half sentence of its own, true for a novel as well as for a song. */
    val clause: String,
    /** The word on its own, next to a pick. */
    val chip: String = adjective,
    /** The same for music, where a word for stories would be odd. */
    val musicChip: String = chip,
    /** How much this tells somebody, compared with the others. Hardly anybody loves a work because it is serious. */
    val interest: Double = 1.0,
)

private val HIGH =
    mapOf(
        VibeAxis.ENERGY to Wording("lively", "it's full of energy", "energetic", interest = 0.8),
        VibeAxis.PACE to Wording("fast", "it moves fast", "fast-paced", "fast", interest = 0.8),
        VibeAxis.VALENCE to Wording("joyful", "it leaves you lighter"),
        VibeAxis.TENSION to Wording("tense", "it keeps you on edge"),
        VibeAxis.MELANCHOLY to Wording("aching", "there's an ache in it", "melancholic", interest = 1.2),
        VibeAxis.WARMTH to Wording("warm", "there's warmth in it"),
        VibeAxis.DENSITY to Wording("layered", "there's a lot in it to think about", interest = 0.8),
        VibeAxis.TEXTURE to Wording("lush", "it's rich in detail", interest = 0.8),
        VibeAxis.STRUCTURE to Wording("fragmented", "you put the pieces together yourself", interest = 0.8),
        VibeAxis.FANTASY to Wording("otherworldly", "it takes you to another world", "fantastical", "otherworldly", interest = 0.8),
        VibeAxis.SCALE to Wording("epic", "it's bigger than any one person", interest = 0.8),
        VibeAxis.HUMOR to Wording("funny", "it makes you laugh", musicChip = "playful"),
        VibeAxis.ROMANCE to Wording("romantic", "there's love at the heart of it"),
        VibeAxis.STRANGENESS to Wording("strange", "nothing is quite what it seems", interest = 1.2),
        VibeAxis.NOSTALGIA to Wording("nostalgic", "it looks back"),
        VibeAxis.CRAFT to Wording("inventive", "how it's made matters as much as what it says", interest = 0.6),
    )

/** An end that is missing here is nothing that somebody would say about a work. */
private val LOW =
    mapOf(
        VibeAxis.ENERGY to Wording("quiet", "it stays quiet"),
        VibeAxis.PACE to Wording("slow", "it takes its time", "slow-burn", "slow"),
        VibeAxis.VALENCE to Wording("dark", "it goes to dark places", "bleak", "dark"),
        VibeAxis.TENSION to Wording("calm", "it lets you breathe"),
        VibeAxis.MELANCHOLY to Wording("light", "it doesn't weigh on you", "light-hearted", interest = 0.7),
        VibeAxis.WARMTH to Wording("cold", "it keeps its distance", interest = 0.8),
        VibeAxis.DENSITY to Wording("simple", "it keeps things simple", interest = 0.6),
        VibeAxis.TEXTURE to Wording("spare", "nothing in it is too much", interest = 0.8),
        VibeAxis.FANTASY to Wording("down-to-earth", "it stays close to real life", interest = 0.5),
        VibeAxis.SCALE to Wording("intimate", "it stays small and close"),
        VibeAxis.HUMOR to Wording("serious", "it's serious about its subject", interest = 0.4),
        VibeAxis.STRANGENESS to Wording("familiar", "it feels familiar at once", interest = 0.4),
    )

/** An axis has to be this far from 0 before we say something about it. */
private const val CLEAR = 0.25

private const val MAX_CHIPS = 3

private fun wordingOf(
    axis: VibeAxis,
    feel: Feel,
): Wording? = (if (feel[axis] > 0) HIGH else LOW)[axis].takeIf { abs(feel[axis]) >= CLEAR }

/** What two feels have in common, the most telling first. */
internal fun shared(
    one: Feel,
    other: Feel,
): List<Wording> =
    VibeAxis.entries
        .filter { one[it] * other[it] > 0 && wordingOf(it, other) != null }
        .mapNotNull { axis -> wordingOf(axis, one)?.let { it to it.interest * one[axis] * other[axis] } }
        .sortedByDescending { it.second }
        .map { it.first }

/** Up to three words for the feel of a pick: first what it shares with a favourite, then what else stands out. */
internal fun vibeWords(candidate: Candidate): List<String> {
    val feel = candidate.vibe.feel ?: return emptyList()
    val own = VibeAxis.entries.mapNotNull { axis -> wordingOf(axis, feel)?.let { it to it.interest * abs(feel[axis]) } }
    val wordings = candidate.common + own.sortedByDescending { it.second }.map { it.first }
    return wordings.distinct().take(MAX_CHIPS).map { if (candidate.vibe.kind in MUSIC) it.musicChip else it.chip }
}

private val MUSIC = setOf(MediaKind.MUSIC_ALBUM, MediaKind.MUSIC_TRACK, MediaKind.MUSIC_WORK)

/** Says for each pick of a match why it is there, in different words for each as long as there are any. */
internal class Reasons {
    private val used = mutableSetOf<String>()

    fun explain(candidate: Candidate): String {
        // Without a close feel only the people are a reason, and "the same dark feel" would promise too much.
        if (!candidate.isClose) return "loved by people who love what you love"
        val possible = sentences(candidate.common.take(MOST_WORDINGS))
        return (possible.find { it !in used } ?: possible.first()).also(used::add)
    }

    /** From the most to the least telling one. */
    private fun sentences(common: List<Wording>): List<String> {
        val pairs = common.indices.flatMap { second -> (0 until second).map { common[it] to common[second] } }
        val aboutTwo =
            pairs.flatMap { (first, second) ->
                val simple = listOf("the same ${first.adjective}, ${second.adjective} feel", "${first.clause}, and ${second.clause}")
                if (pairs.indexOf(first to second) % 2 == 0) simple else simple.reversed()
            }
        return aboutTwo.ifEmpty { common.map { it.clause } }
    }

    private companion object {
        const val MOST_WORDINGS = 4
    }
}
