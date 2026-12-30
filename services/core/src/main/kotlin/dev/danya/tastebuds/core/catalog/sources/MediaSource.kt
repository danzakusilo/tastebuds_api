package dev.danya.tastebuds.core.catalog.sources

import dev.danya.tastebuds.core.catalog.MediaKind
import dev.danya.tastebuds.core.catalog.SearchText
import dev.danya.tastebuds.core.platform.RequestLimit
import tools.jackson.databind.JsonNode
import kotlin.math.ln

/** A public database of media that a search asks before it looks into our own. */
internal interface MediaSource {
    /** Used in stored rows and telemetry. Never change it. */
    val name: String

    /** How many requests all instances together may send. */
    val limit: RequestLimit

    /** How many requests [search] sends at most. */
    val requestsPerSearch: Int get() = 1

    /** Keeps this instance from asking too much at once, and from asking when the source is in trouble. */
    val guard: SourceGuard

    /**
     * The kinds of each request that this source needs to search all of [kinds], the most useful request first. None when it
     * doesn't have these kinds, or can't search for this [text]. A search waits only for the first request.
     */
    fun requests(
        text: SearchText,
        kinds: Set<MediaKind>,
    ): List<Set<MediaKind>>

    /** Runs one of the [requests]. Throws when the source doesn't give a proper answer. */
    fun search(
        text: SearchText,
        kinds: Set<MediaKind>,
    ): Found
}

/** What a source has for a search. */
internal class Found(
    val media: List<FoundMedia>,
    /** True when it has more than we asked for, or may have. */
    val isCutOff: Boolean,
) {
    constructor(answer: JsonNode, limit: Int, toMedia: (JsonNode) -> FoundMedia?) : this(answer.mapNotNull(toMedia), answer.size() >= limit)
}

/** One work, as a source describes it. */
internal data class FoundMedia(
    /** The id that the source itself gives to this work. */
    val id: ExternalId,
    val kind: MediaKind,
    val title: String,
    val year: Int?,
    val creators: List<String>,
    /** 0 (nobody knows it) to 100 (everybody does), see [popularity]. */
    val popularity: Int,
    /** What the source says are the ids of the same work in other places. That can be wrong. */
    val otherIds: Set<ExternalId> = emptySet(),
    /** Titles in other languages, and other names. A search finds these too. */
    val otherTitles: List<String> = emptyList(),
    val description: String? = null,
    /** Genres and topics, the most fitting ones first. */
    val tags: List<String> = emptyList(),
    val coverUrl: String? = null,
    /** Where to ask for a cover, when there is none. */
    val coverId: CoverId? = null,
)

/** What an [ExternalId] identifies. The names are stored. */
internal enum class ExternalIdType { WIKIDATA, ANILIST, MYANIMELIST, OPEN_LIBRARY_WORK, MUSICBRAINZ_RELEASE_GROUP, MUSICBRAINZ_WORK }

internal data class ExternalId(
    val type: ExternalIdType,
    val value: String,
)

/**
 * Turns the number of people, translations or releases of a work into a value from 0 to 100 that can be compared between
 * sources. [famous] is the number that the best known works of the source have. The scale is logarithmic.
 */
internal fun popularity(
    count: Int,
    famous: Int,
): Int = (FULL_POPULARITY * ln(1.0 + count.coerceAtLeast(0)) / ln(1.0 + famous)).toInt().coerceAtMost(FULL_POPULARITY)

private const val FULL_POPULARITY = 100
