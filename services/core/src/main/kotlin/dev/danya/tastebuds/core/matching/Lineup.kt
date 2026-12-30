package dev.danya.tastebuds.core.matching

import dev.danya.tastebuds.core.catalog.MediaSummary

/** The candidates for one tier, each list with the best first. A work is in the list of every favourite that it is close to. */
internal class ShortList(
    val tier: Tier,
    candidates: List<Candidate>,
    favourites: Favourites,
) {
    val byFeel: List<List<Candidate>> =
        favourites.feels.indices.map { favourite ->
            val best = compareByDescending<Candidate> { it.closeTo.size }.thenByDescending { it.scoreFor(favourite) }
            candidates.filter { favourite in it.closeTo }.sortedWith(best.thenBy { it.vibe.mediaId }).take(LENGTH)
        }

    /** Loved by people, but not close to any favourite. */
    val byPeople: List<Candidate> =
        candidates
            .filter { !it.isClose }
            .sortedWith(compareByDescending<Candidate> { it.score }.thenBy { it.vibe.mediaId })
            .take(LENGTH)

    private companion object {
        /** More than the places in a tier, because [Variety] refuses some. */
        const val LENGTH = 40
    }
}

/**
 * Gives the places of a match away. Those by feel go to the favourites in turns, or else two similar favourites would leave
 * nothing for a third one.
 */
internal class Lineup(
    favourites: Favourites,
    private val variety: Variety,
    private val workOf: (Candidate) -> MediaSummary,
) {
    /** How many picks each favourite has got so far, in all tiers. One that got none in a tier catches up in the next. */
    private val turns = IntArray(favourites.feels.size)

    fun fill(shortList: ShortList): List<Candidate> {
        val tier = shortList.tier
        val byFeel = shortList.byFeel.map(::ArrayDeque)
        val byPeople = ArrayDeque(shortList.byPeople)
        val picks = mutableListOf<Candidate>()
        while (picks.size < PER_TIER) {
            val favourite = turns.indices.filter { byFeel[it].next(tier) != null }.minByOrNull { turns[it] }
            val close = favourite?.let { byFeel[it].first() }
            val loved = byPeople.next(tier)
            val isReserved = PER_TIER - picks.size <= LEAST_BY_FEEL - picks.count { it.isClose }
            val pick =
                when {
                    close == null -> loved
                    loved == null || isReserved -> close
                    else -> if (loved.score > close.score) loved else close
                } ?: break
            if (pick === close) turns[favourite]++
            variety.remember(tier, workOf(pick))
            picks += pick
        }
        return picks
    }

    /** The first one that can still be a pick. */
    private fun ArrayDeque<Candidate>.next(tier: Tier): Candidate? {
        while (isNotEmpty() && !variety.allows(tier, workOf(first()))) removeFirst()
        return firstOrNull()
    }

    private companion object {
        const val PER_TIER = 5

        /** So many places people can't take, as long as there are close works. */
        const val LEAST_BY_FEEL = 2
    }
}
