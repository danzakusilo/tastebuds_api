package dev.danya.tastebuds.core.catalog.sources

import dev.danya.tastebuds.core.catalog.MediaKind
import dev.danya.tastebuds.core.catalog.SearchText
import kotlin.math.ln

/** A public database of media that a search asks before it looks into our own. */
internal interface MediaSource {
    /** Used in stored rows and telemetry. Never change it. */
    val name: String

    /** Keeps our use of the source within its limits. */
    val guard: SourceGuard

    /**
     * The requests that this source needs to search all of [kinds], the most useful one first. One search sends only the
     * first request that the source hasn't answered yet.
     */
    fun requests(kinds: Set<MediaKind>): List<Set<MediaKind>>

    /** Runs one of the [requests]. Throws when the source doesn't give a proper answer. */
    fun search(
        text: SearchText,
        kinds: Set<MediaKind>,
    ): List<FoundMedia>
}

/** One work, as a source describes it. */
internal data class FoundMedia(
    val kind: MediaKind,
    val title: String,
    val year: Int?,
    val creators: List<String>,
    /** 0 (nobody knows it) to 100 (everybody does), see [popularity]. */
    val popularity: Int,
    val ids: Set<ExternalId>,
    /** Titles in other languages, and other names. A search finds these too. */
    val otherTitles: List<String> = emptyList(),
    val description: String? = null,
    /** Genres and topics, the most fitting ones first. */
    val tags: List<String> = emptyList(),
    val coverUrl: String? = null,
    /** True when this source describes this kind best: what it says replaces what others said. */
    val preferred: Boolean = false,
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
