package dev.danya.tastebuds.core.vibes

import dev.danya.tastebuds.core.catalog.KnownWork
import dev.danya.tastebuds.core.catalog.MediaKind
import org.springframework.stereotype.Component
import java.util.UUID

/** A work and its feel, which is null when we know too little about the work. */
class WorkVibe(
    val mediaId: UUID,
    val kind: MediaKind,
    val popularity: Int,
    val feel: Feel?,
)

/** What other modules can ask about how works feel. */
@Component
class Vibes internal constructor(
    private val words: WordTable,
    private val store: VibeStore,
) {
    /** Which axes and words count at the moment. */
    val version: TableVersion = words.version

    /** Computed here and now, so that it is there for a work that no worker has seen yet. */
    fun of(work: KnownWork) = WorkVibe(work.summary.id, work.summary.kind, work.popularity, words.feelOf(work))

    /** What the worker has computed for the works with these [ids] so far. */
    fun of(ids: Collection<UUID>): List<WorkVibe> = store.find(ids, version)

    /**
     * For each of [feels] and of every kind the best [perKind] works, out of those whose closeness to one of them is [atLeast] this.
     * The closest are the best, with a [bonus] for every further one that a work is so close to, and a little for being well known.
     */
    fun near(
        feels: List<Feel>,
        atLeast: Double,
        bonus: Double,
        perKind: Int,
    ): List<WorkVibe> = if (feels.isEmpty()) emptyList() else store.near(feels, atLeast, bonus, perKind, version)
}
