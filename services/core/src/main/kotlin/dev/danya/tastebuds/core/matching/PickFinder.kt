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
        val found = vibesOf(loved.keys) + vibes.near(favourites.feels, Candidate.CLOSE, NEAR_PER_KIND)
        val others = found.distinctBy { it.mediaId }.filter { it.mediaId !in ids }
        val disliked = tastes.dislikedBy(session, others.map { it.mediaId })
        val candidates =
            others
                .filter { it.mediaId !in disliked }
                .map { Candidate(it, loved[it.mediaId], favourites) }
                .sortedWith(compareByDescending<Candidate> { it.score }.thenBy { it.vibe.mediaId })
        WideEvent.current()?.put("matching.candidates", candidates.size)
        return choose(candidates, works)
    }

    /** Also of works that the worker hasn't got to yet. Otherwise what people love would be missing after every new word table. */
    private fun vibesOf(ids: Set<UUID>): List<WorkVibe> {
        val known = vibes.of(ids)
        return known + catalog.works(ids - known.map { it.mediaId }.toSet()).map(vibes::of)
    }

    private fun choose(
        candidates: List<Candidate>,
        favourites: List<KnownWork>,
    ): List<Pick> {
        val shortList = Tier.entries.map { tier -> candidates.filter { it.tier == tier }.take(SHORT_LIST) }
        val works = catalog.works(shortList.flatten().map { it.vibe.mediaId }).associateBy { it.summary.id }
        val variety = Variety(favourites)
        val reasons = Reasons()
        return shortList.flatMap { inTier ->
            inTier
                .asSequence()
                .filter { variety.allows(it.tier, works.getValue(it.vibe.mediaId).summary) }
                .take(PICKS_PER_TIER)
                .map { Pick(it.vibe.mediaId, checkNotNull(it.tier), reasons.explain(it), vibeWords(it), it.people) }
                .toList()
        }
    }

    private companion object {
        const val RULES = "quick-1"
        const val NEAR_PER_KIND = 40
        const val SHORT_LIST = 40
        const val PICKS_PER_TIER = 5
    }
}
