package dev.danya.tastebuds.core.catalog.sources

import dev.danya.tastebuds.core.catalog.MediaKind
import dev.danya.tastebuds.core.catalog.SearchText
import dev.danya.tastebuds.core.catalog.searchForm
import dev.danya.tastebuds.core.platform.RequestLimit
import tools.jackson.databind.JsonNode
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat

/**
 * Every kind of media, from https://www.wikidata.org/w/api.php. Wikimedia counts requests: 10 a minute, or 200 when the
 * name we send has contact details. So a search takes three at most: the best matches, their details, and the names of
 * the people and genres that the details mention by id.
 */
internal class Wikidata(
    private val client: SourceClient,
    private val address: URI,
    requestsPerMinute: Int,
) : MediaSource {
    override val name = "wikidata"

    /** Wikimedia asks for at most 3 at once. */
    override val guard = SourceGuard(parallelRequests = 3)
    override val limit = RequestLimit(requestsPerMinute, Duration.ofMinutes(1))
    override val requestsPerSearch = REQUESTS_PER_SEARCH

    override fun requests(
        text: SearchText,
        kinds: Set<MediaKind>,
    ) = if (text.words.isEmpty()) emptyList() else listOf(kinds)

    override fun search(
        text: SearchText,
        kinds: Set<MediaKind>,
    ): Found {
        val all = matches(text, kinds)
        if (all.isEmpty()) return Found(emptyList(), isCutOff = false)
        val matches = bestOf(all, text)
        val items =
            entities(matches.keys, "labels|aliases|descriptions|claims").mapNotNull { entity ->
                kindOf(entity)?.let { Item(entity, it, matches[entity.text("id")] ?: 0) }
            }
        val names = namesOf(items)
        return Found(items.mapNotNull { it.toMedia(names) }, isCutOff = all.size > matches.size)
    }

    private fun matches(
        text: SearchText,
        kinds: Set<MediaKind>,
    ): List<JsonNode> {
        val words = text.words.joinToString(" ") + if (text.lastWordMayContinue) "*" else ""
        val answer =
            client.get(
                address,
                "action" to "query",
                "generator" to "search",
                "gsrsearch" to "$words ${WikidataKinds.condition(kinds)}",
                "gsrlimit" to "50",
                "prop" to "pageprops|entityterms",
                "ppprop" to "wb-sitelinks",
                "wbetterms" to "label",
                "wbetlanguage" to "en",
                *JSON,
            )
        // Wikidata reports problems with status 200. An answer with no matches has "batchcomplete" and no "query".
        if (answer.has("error") || !(answer.has("query") || answer.has("batchcomplete"))) {
            throw SourceFailure("reported ${answer.path("error").text("code")?.takeIf(PROBLEM_CODE::matches) ?: "a problem"}")
        }
        return answer.path("query").path("pages").toList()
    }

    /**
     * The ids of the best matches, with the number of Wikipedia languages and sister projects that cover them. Up to half
     * of them have exactly this title, because for a common word 50 works with longer titles can be better known. A name that
     * is the same in all languages is not in the answer, so an item without a name can have this title too.
     */
    private fun bestOf(
        matches: List<JsonNode>,
        text: SearchText,
    ): Map<String, Int> {
        val pages = matches.sortedBy { it.int("index") ?: Int.MAX_VALUE }.sortedByDescending { it.links() }
        val sameTitle =
            pages.filter { page ->
                val names = page.path("entityterms").texts("label")
                names.isEmpty() || names.any { searchForm(it) == text.normalized }
            }
        return (sameTitle.take(MAX_ITEMS / 2) + pages)
            .mapNotNull { page -> page.text("title")?.let { it to page.links() } }
            .distinct()
            .take(MAX_ITEMS)
            .toMap()
    }

    private fun JsonNode.links() = path("pageprops").text("wb-sitelinks")?.toIntOrNull() ?: 0

    private fun entities(
        ids: Collection<String>,
        properties: String,
        vararg more: Pair<String, String>,
    ): List<JsonNode> {
        val answer =
            client.get(
                address,
                "action" to "wbgetentities",
                "ids" to ids.joinToString("|"),
                "props" to properties,
                *more,
                *JSON,
                maxBytes = MAX_BYTES,
            )
        return answer.path("entities").takeIf { it.isObject }?.toList() ?: throw SourceFailure("sent no entities")
    }

    /** Names of the creators first, because one request takes only 50 ids. */
    private fun namesOf(items: List<Item>): Map<String, String> {
        val ids = (items.flatMap { it.creators } + items.flatMap { it.genres }).distinct().take(MAX_NAMES)
        if (ids.isEmpty()) return emptyMap()
        return entities(ids, "labels", "languages" to "en|mul")
            .mapNotNull { entity -> entity.label()?.let { entity.text("id").orEmpty() to it } }
            .toMap()
    }

    private fun kindOf(entity: JsonNode): MediaKind? {
        val kind =
            entity.values(INSTANCE_OF).firstNotNullOfOrNull { WikidataKinds.of(it) }
                ?: MediaKind.ANIME.takeIf { entity.isListedAsAnime() }
        return when {
            (kind == MediaKind.FILM || kind == MediaKind.TV) && entity.isListedAsAnime() -> MediaKind.ANIME
            kind == MediaKind.MUSIC_WORK && WikidataKinds.SONG in entity.values(FORM) -> MediaKind.MUSIC_TRACK
            else -> kind
        }
    }

    private fun JsonNode.isListedAsAnime() = values(ANILIST_ID).isNotEmpty() || values(MYANIMELIST_ID).isNotEmpty()

    private class Item(
        private val entity: JsonNode,
        private val kind: MediaKind,
        private val links: Int,
    ) {
        val creators: List<String> =
            CREATOR_PROPERTIES
                .getValue(kind)
                .map { entity.values(it) }
                .firstOrNull { it.isNotEmpty() }
                .orEmpty()
                .distinct()
                .take(MAX_CREATORS)
        val genres: List<String> = entity.values(GENRE).distinct().take(MAX_GENRES)

        fun toMedia(names: Map<String, String>): FoundMedia? {
            val id = entity.text("id")
            val title = entity.label() ?: entity.values(TITLE).firstOrNull()
            if (id == null || title == null) return null
            return FoundMedia(
                id = ExternalId(ExternalIdType.WIKIDATA, id),
                kind = kind,
                title = title,
                year = year(),
                creators = creators.mapNotNull(names::get),
                popularity = popularityOf(links),
                otherIds = idsOfOtherSources().toSet(),
                otherTitles =
                    entity.values(TITLE) + entity.path("labels").mapNotNull { it.text("value") } +
                        entity.path("aliases").flatMap { language -> language.mapNotNull { it.text("value") } },
                description = entity.path("descriptions").path("en").text("value"),
                tags = genres.mapNotNull(names::get),
                coverUrl = cover(),
                coverId = coverId(),
            )
        }

        /**
         * A poster, where no other source has covers. A logo (P154) is often dark and transparent, so it can't be seen on a
         * dark page, and the general picture of an item (P18) is often a photo of a person or a place.
         */
        private fun cover(): String? =
            when (kind) {
                MediaKind.FILM, MediaKind.TV, MediaKind.GAME, MediaKind.PODCAST ->
                    entity.values(POSTER).firstNotNullOfOrNull(::commonsThumbnail)
                MediaKind.MUSIC_ALBUM -> entity.values(RELEASE_GROUP_ID).firstOrNull()?.let(::albumCover)
                else -> null
            }

        /** TMDB has some specials and miniseries only as films, so a film can have the id of a series there and the other way round. */
        private fun coverId(): CoverId? {
            fun tmdb(
                property: String,
                type: String,
            ) = CoverId.ofFirstEdition(CoverService.TMDB, entity.values(property).map { "$type/$it" })
            return when (kind) {
                MediaKind.FILM -> tmdb(TMDB_FILM_ID, "movie") ?: tmdb(TMDB_SERIES_ID, "tv")
                MediaKind.TV -> tmdb(TMDB_SERIES_ID, "tv") ?: tmdb(TMDB_FILM_ID, "movie")
                MediaKind.GAME -> CoverId.ofFirstEdition(CoverService.IGDB, entity.values(IGDB_ID))
                else -> null
            }
        }

        /** The first publication, broadcast or performance. When it was written counts only if nothing else is known. */
        private fun year(): Int? = listOf(PUBLISHED, STARTED, FIRST_PERFORMED).mapNotNull(::earliest).minOrNull() ?: earliest(INCEPTION)

        private fun earliest(property: String): Int? =
            entity
                .allValues(property)
                .mapNotNull {
                    YEAR
                        .find(it)
                        ?.groupValues
                        ?.get(1)
                        ?.toIntOrNull()
                }.filter { it > 0 }
                .minOrNull()

        /**
         * Only ids of this kind of work: a film can also list the MusicBrainz work of its music, and the two must not
         * become one.
         */
        private fun idsOfOtherSources(): List<ExternalId> =
            when (kind) {
                MediaKind.ANIME -> ids(ANILIST_ID, ExternalIdType.ANILIST) + ids(MYANIMELIST_ID, ExternalIdType.MYANIMELIST)
                // The property also takes authors (…A) and editions (…M).
                MediaKind.BOOK -> ids(OPEN_LIBRARY_ID, ExternalIdType.OPEN_LIBRARY_WORK).filter { it.value.endsWith('W') }
                MediaKind.MUSIC_ALBUM -> ids(RELEASE_GROUP_ID, ExternalIdType.MUSICBRAINZ_RELEASE_GROUP)
                MediaKind.MUSIC_TRACK, MediaKind.MUSIC_WORK -> ids(WORK_ID, ExternalIdType.MUSICBRAINZ_WORK)
                else -> emptyList()
            }

        private fun ids(
            property: String,
            type: ExternalIdType,
        ) = entity.values(property).map { ExternalId(type, it) }
    }

    companion object {
        const val REQUESTS_PER_SEARCH = 3

        /** [links] is the number of Wikipedia languages and sister projects that cover a work. */
        fun popularityOf(links: Int) = popularity(links, FAMOUS)

        private val JSON = arrayOf("format" to "json", "formatversion" to "2")

        /** The details of a famous work are 10 to 30 KB, and Wikidata sends them slowly at times. */
        private const val MAX_ITEMS = 20

        /** The details of the 20 best known films were 4.6 MB on 2026-12-30. */
        private const val MAX_BYTES = 6 * 1024 * 1024
        private const val MAX_NAMES = 50
        private const val MAX_CREATORS = 3
        private const val MAX_GENRES = 5

        /** The best known works are covered by about 200 languages and sister projects. */
        private const val FAMOUS = 200

        private const val INSTANCE_OF = "P31"
        private const val FORM = "P7937"
        private const val TITLE = "P1476"
        private const val GENRE = "P136"
        private const val PUBLISHED = "P577"
        private const val STARTED = "P580"
        private const val FIRST_PERFORMED = "P1191"
        private const val INCEPTION = "P571"
        private const val ANILIST_ID = "P8729"
        private const val MYANIMELIST_ID = "P4086"
        private const val OPEN_LIBRARY_ID = "P648"
        private const val RELEASE_GROUP_ID = "P436"
        private const val WORK_ID = "P435"
        private const val POSTER = "P3383"
        private const val TMDB_FILM_ID = "P4947"
        private const val TMDB_SERIES_ID = "P4983"
        private const val IGDB_ID = "P5794"

        private const val AUTHOR = "P50"
        private const val DIRECTOR = "P57"
        private const val CREATOR = "P170"
        private const val DEVELOPER = "P178"
        private const val PERFORMER = "P175"
        private const val COMPOSER = "P86"
        private const val PRESENTER = "P371"

        /** Per kind, where to look for the people behind it. The first property that has a value counts. */
        private val CREATOR_PROPERTIES =
            mapOf(
                MediaKind.FILM to listOf(DIRECTOR),
                MediaKind.TV to listOf(CREATOR, DIRECTOR),
                MediaKind.ANIME to listOf(DIRECTOR),
                MediaKind.GAME to listOf(DEVELOPER),
                MediaKind.BOOK to listOf(AUTHOR, CREATOR),
                MediaKind.MUSIC_ALBUM to listOf(PERFORMER),
                MediaKind.MUSIC_TRACK to listOf(PERFORMER, COMPOSER),
                MediaKind.MUSIC_WORK to listOf(COMPOSER),
                MediaKind.PODCAST to listOf(PRESENTER, CREATOR),
            )
        private val PROBLEM_CODE = Regex("[a-z-]{1,60}")
        private val YEAR = Regex("^\\+0*(\\d{1,4})-")
    }
}

/**
 * The direct address of a picture on Wikimedia Commons, 250 pixels wide, which is one of the sizes that they keep ready. The
 * folders are the start of the MD5 hash of the file name. Null for a file that isn't a picture.
 */
private fun commonsThumbnail(file: String): String? {
    val name = file.replace(' ', '_')
    val type = name.substringAfterLast('.', "").lowercase()
    if (type !in setOf("jpg", "jpeg", "png", "svg")) return null
    val hash = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(name.toByteArray()))
    val encoded = URLEncoder.encode(name, Charsets.UTF_8).replace("+", "%20")
    val thumbnail = "250px-$encoded" + if (type == "svg") ".png" else ""
    return "https://upload.wikimedia.org/wikipedia/commons/thumb/${hash.take(1)}/${hash.take(2)}/$encoded/$thumbnail"
}

/** The English name, or the one that Wikidata gives for all languages (`mul`), or else any. */
private fun JsonNode.label(): String? {
    val labels = path("labels")
    return labels.path("en").text("value") ?: labels.path("mul").text("value") ?: labels.firstNotNullOfOrNull { it.text("value") }
}

/** The values of a property as text (the id of another entity, a title or an id): the preferred ones if there are any, or all. */
private fun JsonNode.values(property: String): List<String> = allValues(property) { it == "preferred" }.ifEmpty { allValues(property) }

/** Also those that are not preferred, but not the wrong ones that Wikidata keeps as "deprecated". */
private fun JsonNode.allValues(
    property: String,
    hasRank: (String?) -> Boolean = { it != "deprecated" },
): List<String> =
    path("claims").path(property).filter { hasRank(it.text("rank")) }.mapNotNull { claim ->
        val value = claim.path("mainsnak").path("datavalue").path("value")
        value.stringValue(null) ?: value.text("id") ?: value.text("time") ?: value.text("text")
    }
