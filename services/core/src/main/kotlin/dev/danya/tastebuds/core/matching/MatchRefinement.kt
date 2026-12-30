package dev.danya.tastebuds.core.matching

import dev.danya.tastebuds.core.catalog.MediaCatalog
import dev.danya.tastebuds.core.platform.ConditionalOnRole
import dev.danya.tastebuds.core.platform.Role
import dev.danya.tastebuds.core.takes.OwnTake
import dev.danya.tastebuds.core.takes.Tastes
import dev.danya.tastebuds.core.vibes.NoteReader
import dev.danya.tastebuds.observability.WideEvent
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.UUID

/** Looks at a match a second time, with what the texts on the favourites say about their feel. */
@Component
@ConditionalOnRole(Role.WORKER)
internal class MatchRefinement(
    private val matches: QuickMatchStore,
    private val tastes: Tastes,
    private val catalog: MediaCatalog,
    private val notes: NoteReader,
    private val finder: PickFinder,
) {
    /** Does nothing for a match that nobody waits for any more, so it can be called again. */
    fun refine(id: UUID) {
        val result =
            matches.findUnrefined(id)?.let { match ->
                val takes = tastes.takesOf(match.owner, match.question.favourites).filter { it.id in match.question.texts }
                // Whoever replaced a text before it was loaded here has ended the match, and nobody has counted the new text.
                matches.findUnrefined(id)?.let { refine(id, match, takes) }
            } ?: "nobody_waits"
        WideEvent.current()?.put("matching.refinement", result)
    }

    /** Returns a fixed word for the wide event. */
    private fun refine(
        id: UUID,
        match: UnrefinedMatch,
        takes: List<OwnTake>,
    ): String {
        val favourites = match.question.favourites
        val works = catalog.works(favourites).sortedBy { favourites.indexOf(it.summary.id) }
        val read = notes.read(notesOn(works, takes), until = match.until - TIME_FOR_PICKS)
        val picks = if (read.isEmpty()) emptyList() else finder.find(works, match.owner, match.question.lot, read)
        if (picks.isEmpty()) {
            // Also when nothing feels like the texts say: then the first picks are still the best.
            matches.skip(id)
            return if (read.isEmpty()) "skipped" else "nothing_found"
        }
        val version = "${finder.version}/notes-${notes.version}"
        WideEvent.current()?.let { reportPicks(it, version, picks) }
        return if (matches.refine(id, version, picks)) "refined" else "too_late"
    }

    private companion object {
        val TIME_FOR_PICKS: Duration = Duration.ofSeconds(3)
    }
}
