package dev.danya.tastebuds.core.catalog

import java.util.UUID

/** What other modules can ask about the media that we know. */
interface MediaCatalog {
    fun contains(id: UUID): Boolean

    /** Those of the works with these [ids] that we know, in any order. */
    fun works(ids: Collection<UUID>): List<KnownWork>
}

/** What we know about one work. */
class KnownWork(
    val summary: MediaSummary,
    val description: String?,
    /** Genres and topics, the most fitting ones first. */
    val tags: List<String>,
    /** 0 (nobody knows it) to 100 (everybody does). */
    val popularity: Int,
)

/** One work as clients see it, in a list of results or of picks. The shape is fixed by `tastebuds_spec` F01 §6. */
data class MediaSummary(
    val id: UUID,
    val kind: MediaKind,
    val title: String,
    val year: Int?,
    val creators: List<String>,
    val coverUrl: String?,
) {
    /** Width divided by height. No source tells it, and the contract allows null. */
    val coverAspect: Double? = null
}
