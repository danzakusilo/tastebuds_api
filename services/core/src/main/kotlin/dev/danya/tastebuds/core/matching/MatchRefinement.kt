package dev.danya.tastebuds.core.matching

import dev.danya.tastebuds.core.catalog.KnownWork
import dev.danya.tastebuds.core.catalog.MediaCatalog
import dev.danya.tastebuds.core.platform.ConditionalOnRole
import dev.danya.tastebuds.core.platform.Role
import dev.danya.tastebuds.core.takes.Tastes
import dev.danya.tastebuds.core.vibes.Note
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
        val result = matches.findUnrefined(id)?.let { refine(id, it) } ?: "nobody_waits"
        WideEvent.current()?.put("matching.refinement", result)
    }

    /** Returns a fixed word for the wide event. */
    private fun refine(
        id: UUID,
        match: UnrefinedMatch,
    ): String {
        val favourites = match.question.favourites
        val works = catalog.works(favourites).sortedBy { favourites.indexOf(it.summary.id) }
        val read = notes.read(notesOn(works, match), until = match.until - TIME_FOR_PICKS)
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

    private fun notesOn(
        works: List<KnownWork>,
        match: UnrefinedMatch,
    ): List<Note> {
        val takes = tastes.takesOf(match.owner, match.question.favourites).filter { it.id in match.question.texts }
        val workOf = works.associate { it.summary.id to it.summary }
        return takes.mapNotNull { take -> take.text?.let { Note(take.id, workOf.getValue(take.mediaId), it) } }
    }

    private companion object {
        val TIME_FOR_PICKS: Duration = Duration.ofSeconds(3)
    }
}
