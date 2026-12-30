package dev.danya.tastebuds.core.matching

import dev.danya.tastebuds.core.catalog.KnownWork
import dev.danya.tastebuds.core.catalog.MediaCatalog
import dev.danya.tastebuds.core.platform.AnonSessionPrincipal
import dev.danya.tastebuds.core.platform.ConditionalOnRole
import dev.danya.tastebuds.core.platform.Role
import dev.danya.tastebuds.core.takes.Tastes
import dev.danya.tastebuds.core.vibes.Vibes
import dev.danya.tastebuds.core.vibes.WorkVibe
import dev.danya.tastebuds.observability.WideEvent
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Finds works for somebody's favourites, from two signals: what else the people love who love them, and which works feel like
 * them (docs/matching/README.md).
 */
@Component
@ConditionalOnRole(Role.API)
internal class PickFinder(
    private val tastes: Tastes,
    private val vibes: Vibes,
    private val catalog: MediaCatalog,
) {
    /** Changes with every rule that can change the picks. */
    val version = "$RULES/${vibes.version}"

    fun find(
        works: List<KnownWork>,
        session: AnonSessionPrincipal,
    ): List<Pick> {
        val ids = works.map { it.summary.id }
        val favourites = Favourites(works.map { it.summary.kind }.toSet(), works.mapNotNull { vibes.of(it).feel })
        val loved = tastes.alsoLoved(ids, except = session).associateBy { it.mediaId }
        val found = vibesOf(loved.keys) + vibes.near(favourites.feels, Candidate.CLOSE, Candidate.BONUS, NEAR_PER_KIND)
        val others = found.distinctBy { it.mediaId }.filter { it.mediaId !in ids }
        val disliked = tastes.dislikedBy(session, others.map { it.mediaId })
        val candidates =
            others
                .filter { it.mediaId !in disliked }
                .map { Candidate(it, loved[it.mediaId], favourites) }
        WideEvent.current()?.put("matching.candidates", candidates.size)
        return choose(candidates, favourites, works)
    }

    /** Also of works that the worker hasn't got to yet. Otherwise what people love would be missing after every new word table. */
    private fun vibesOf(ids: Set<UUID>): List<WorkVibe> {
        val known = vibes.of(ids)
        return known + catalog.works(ids - known.map { it.mediaId }.toSet()).map(vibes::of)
    }

    private fun choose(
        candidates: List<Candidate>,
        favourites: Favourites,
        favouriteWorks: List<KnownWork>,
    ): List<Pick> {
        val shortLists = Tier.entries.map { tier -> ShortList(tier, candidates.filter { it.tier == tier }, favourites) }
        val ids = shortLists.flatMap { it.byFeel.flatten() + it.byPeople }.map { it.vibe.mediaId }.toSet()
        val works = catalog.works(ids).associate { it.summary.id to it.summary }
        val lineup = Lineup(favourites, Variety(favouriteWorks)) { works.getValue(it.vibe.mediaId) }
        val reasons = Reasons()
        return shortLists.flatMap { shortList ->
            lineup.fill(shortList).map { Pick(it.vibe.mediaId, shortList.tier, reasons.explain(it), vibeWords(it), it.people) }
        }
    }

    private companion object {
        const val RULES = "quick-2"
        const val NEAR_PER_KIND = 40
    }
}
