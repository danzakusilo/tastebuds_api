package dev.danya.tastebuds.core.matching

import dev.danya.tastebuds.core.catalog.MediaKind
import dev.danya.tastebuds.core.takes.AlsoLoved
import dev.danya.tastebuds.core.vibes.Feel
import dev.danya.tastebuds.core.vibes.WorkVibe

/** The favourites that somebody asks with, as far as they matter for comparing. */
internal class Favourites(
    val kinds: Set<MediaKind>,
    /** Of those that we know enough about. */
    val feels: List<Feel>,
)

/** A work that could become a pick. [loved] is null when too few people are behind it, and then it says nothing about them. */
internal class Candidate(
    val vibe: WorkVibe,
    loved: AlsoLoved?,
    favourites: Favourites,
) {
    val people = loved?.people ?: 0

    /** From -1 to 1 for each favourite. */
    private val closeness: List<Double> = vibe.feel?.let { feel -> favourites.feels.map(feel::closenessTo) }.orEmpty()

    /** What this work shares with the favourite that it is closest to, the most telling first. */
    val common: List<Wording> =
        vibe.feel?.let { feel -> favourites.feels.maxByOrNull(feel::closenessTo)?.let { shared(it, feel) } }.orEmpty()

    /** The places of the favourites in [Favourites.feels] that this work is close to. We have to be able to say what they share. */
    val closeTo: List<Int> = if (common.isEmpty()) emptyList() else closeness.indices.filter { closeness[it] >= CLOSE }

    /** One favourite is enough, because favourites can be very different. */
    val isClose = closeTo.isNotEmpty()

    private val strength = loved?.strength ?: 0.0

    /** How good a pick this is when it is the turn of this [favourite]. */
    fun scoreFor(favourite: Int): Double = score(closeness[favourite])

    /** How good a pick this is for the favourite that it is closest to. */
    val score: Double = score(closeness.maxOrNull() ?: 0.0)

    /**
     * Many people count more than a feel that was computed from a few words, and a few people less. Being well known only decides
     * between works that are about equally good otherwise.
     */
    private fun score(closeness: Double): Double {
        val bonus = (closeTo.size - 1).coerceAtLeast(0) * BONUS
        return strength + (closeness.coerceAtLeast(0.0) + bonus) * FEEL + vibe.popularity * FAME
    }

    /** Null for a work that has nobody behind it and doesn't feel close either. */
    val tier: Tier? =
        when {
            isClose && vibe.kind !in favourites.kinds -> Tier.POSSIBLE
            isClose && people > 0 -> Tier.SAFE
            isClose || people > 0 -> Tier.LIKELY
            else -> null
        }

    companion object {
        /** How close a work has to be to a favourite to count as similar. */
        const val CLOSE = 0.7

        /**
         * Added to the closeness for every further favourite that a work is close to. It decides between works that are about equally
         * close. With 0.15, works that are only just close to two favourites win against those that are very close to one.
         */
        const val BONUS = 0.05
        private const val FEEL = 0.8
        private const val FAME = 0.001
    }
}
