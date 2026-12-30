package dev.danya.tastebuds.core.matching

import dev.danya.tastebuds.core.catalog.KnownWork
import dev.danya.tastebuds.core.catalog.MediaKind
import dev.danya.tastebuds.core.catalog.MediaSummary
import dev.danya.tastebuds.core.catalog.searchForm

/** Keeps the picks of one match from being all the same. */
internal class Variety(
    favourites: List<KnownWork>,
) {
    private val known = favourites.map { it.summary }.toMutableList()
    private val creators = mutableMapOf<String, Int>()
    private val wildcards = mutableMapOf<MediaKind, Int>()

    /** Whether [work] can be a pick next to the ones before it. Once refused, it stays refused. */
    fun allows(
        tier: Tier,
        work: MediaSummary,
    ): Boolean {
        val creator = work.creators.firstOrNull()
        return known.none { isSameWork(it, work) } &&
            (creator == null || creators.getOrDefault(creator, 0) < MOST_PER_CREATOR) &&
            (tier != Tier.POSSIBLE || wildcards.getOrDefault(work.kind, 0) < MOST_WILDCARDS_PER_KIND)
    }

    fun remember(
        tier: Tier,
        work: MediaSummary,
    ) {
        known += work
        work.creators.firstOrNull()?.let { creators.merge(it, 1, Int::plus) }
        if (tier == Tier.POSSIBLE) wildcards.merge(work.kind, 1, Int::plus)
    }

    /**
     * The film of a favourite book has the same title, and somebody who loves the book knows about it. But a Requiem by somebody
     * else is another work.
     */
    private fun isSameWork(
        one: MediaSummary,
        other: MediaSummary,
    ): Boolean =
        searchForm(one.title) == searchForm(other.title) &&
            (
                MediaKind.MUSIC_WORK !in listOf(one.kind, other.kind) ||
                    one.creators.isEmpty() ||
                    other.creators.isEmpty() ||
                    one.creators.any { it in other.creators }
            )

    private companion object {
        const val MOST_PER_CREATOR = 2
        const val MOST_WILDCARDS_PER_KIND = 2
    }
}
