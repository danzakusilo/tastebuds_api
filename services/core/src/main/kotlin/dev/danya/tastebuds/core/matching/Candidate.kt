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

    /** One favourite is enough, because favourites can be very different. And we have to be able to say what the two share. */
    val isClose = closeness.any { it >= CLOSE } && common.isNotEmpty()

    /** Near one of the favourites is good, and near all of them is better. */
    private val fit: Double = if (closeness.isEmpty()) 0.0 else (closeness.max() + closeness.average()) / 2

    /**
     * Decides the order within a tier. Many people count more than a feel that was computed from a few words, and a few people
     * less. Being well known only decides between works that are about equally good otherwise.
     */
    val score: Double = (loved?.strength ?: 0.0) + fit.coerceAtLeast(0.0) * FEEL + vibe.popularity * FAME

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
        private const val FEEL = 0.8
        private const val FAME = 0.001
    }
}
