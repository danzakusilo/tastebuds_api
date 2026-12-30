package dev.danya.tastebuds.core.catalog.sources

import dev.danya.tastebuds.core.catalog.MediaKind
import dev.danya.tastebuds.core.catalog.SearchText
import dev.danya.tastebuds.core.catalog.searchForm
import tools.jackson.databind.JsonNode
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.HexFormat

/**
 * Every kind of media, from https://www.wikidata.org/w/api.php. Wikimedia counts requests: 10 a minute, or 200 when the
 * name we send has contact details. So a search takes three at most: the best matches, their details, and the names of
 * the people and genres that the details mention by id.
 */
internal class Wikidata(
    private val client: SourceClient,
    private val address: URI,
) : MediaSource {
    override val name = "wikidata"

    /** Wikimedia asks for at most 3 at once. */
    override val guard = SourceGuard(parallelRequests = 3)

    override fun requests(kinds: Set<MediaKind>) = listOf(kinds)

    override fun search(
        text: SearchText,
        kinds: Set<MediaKind>,
    ): List<FoundMedia> {
        val matches = if (text.words.isEmpty()) emptyMap() else bestMatches(text, kinds)
        if (matches.isEmpty()) return emptyList()
        val items =
            entities(matches.keys, "labels|aliases|descriptions|claims").mapNotNull { entity ->
                kindOf(entity)?.let { Item(entity, it, matches[entity.text("id")] ?: 0) }
            }
        val names = namesOf(items)
        return items.mapNotNull { it.toMedia(names) }
    }

    /**
     * The ids of the best matches, with the number of Wikipedia languages and sister projects that cover them. Up to half
     * of them have exactly this title, because for a common word 50 works with longer titles can be better known.
     */
    private fun bestMatches(
        text: SearchText,
        kinds: Set<MediaKind>,
    ): Map<String, Int> {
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
        val pages =
            answer
                .path("query")
                .path("pages")
                .sortedBy { it.int("index") ?: Int.MAX_VALUE }
                .sortedByDescending { it.links() }
        val sameTitle = pages.filter { page -> page.path("entityterms").texts("label").any { searchForm(it) == text.normalized } }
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
        val answer = client.get(address, "action" to "wbgetentities", "ids" to ids.joinToString("|"), "props" to properties, *more, *JSON)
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
                kind = kind,
                title = title,
                year = year(),
                creators = creators.mapNotNull(names::get),
                popularity = popularity(links, FAMOUS),
                ids = setOf(ExternalId(ExternalIdType.WIKIDATA, id)) + idsOfOtherSources(),
                otherTitles =
                    entity.values(TITLE) + entity.path("labels").mapNotNull { it.text("value") } +
                        entity.path("aliases").flatMap { language -> language.mapNotNull { it.text("value") } },
                description = entity.path("descriptions").path("en").text("value"),
                tags = genres.mapNotNull(names::get),
                coverUrl = cover(),
                // AniList has more about anime, and names that people know it by.
                preferred = kind != MediaKind.ANIME,
            )
        }

        /**
         * A poster or a logo, where no other source has covers. The general picture of an item (P18) is often a photo of a
         * person or a place.
         */
        private fun cover(): String? =
            when (kind) {
                MediaKind.FILM, MediaKind.TV, MediaKind.GAME, MediaKind.PODCAST ->
                    (entity.values(POSTER) + entity.values(LOGO)).firstNotNullOfOrNull(::commonsThumbnail)
                MediaKind.MUSIC_ALBUM -> entity.values(RELEASE_GROUP_ID).firstOrNull()?.let(::albumCover)
                else -> null
            }

        /** The first publication, broadcast or performance. When it was written counts only if nothing else is known. */
        private fun year(): Int? = listOf(PUBLISHED, STARTED, FIRST_PERFORMED).mapNotNull(::earliest).minOrNull() ?: earliest(INCEPTION)

        private fun earliest(property: String): Int? =
            entity
                .values(property)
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

    private companion object {
        val JSON = arrayOf("format" to "json", "formatversion" to "2")

        /** The details of a famous work are 10 to 30 KB, and Wikidata sends them slowly at times. */
        const val MAX_ITEMS = 20
        const val MAX_NAMES = 50
        const val MAX_CREATORS = 3
        const val MAX_GENRES = 5

        /** The best known works are covered by about 200 languages and sister projects. */
        const val FAMOUS = 200

        const val INSTANCE_OF = "P31"
        const val FORM = "P7937"
        const val TITLE = "P1476"
        const val GENRE = "P136"
        const val PUBLISHED = "P577"
        const val STARTED = "P580"
        const val FIRST_PERFORMED = "P1191"
        const val INCEPTION = "P571"
        const val ANILIST_ID = "P8729"
        const val MYANIMELIST_ID = "P4086"
        const val OPEN_LIBRARY_ID = "P648"
        const val RELEASE_GROUP_ID = "P436"
        const val WORK_ID = "P435"
        const val POSTER = "P3383"
        const val LOGO = "P154"

        const val AUTHOR = "P50"
        const val DIRECTOR = "P57"
        const val CREATOR = "P170"
        const val DEVELOPER = "P178"
        const val PERFORMER = "P175"
        const val COMPOSER = "P86"
        const val PRESENTER = "P371"

        /** Per kind, where to look for the people behind it. The first property that has a value counts. */
        val CREATOR_PROPERTIES =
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
        val PROBLEM_CODE = Regex("[a-z-]{1,60}")
        val YEAR = Regex("^\\+0*(\\d{1,4})-")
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

/** The values of a property as text: the id of another entity, a date, a title or an id. */
private fun JsonNode.values(property: String): List<String> =
    path("claims").path(property).filter { it.text("rank") != "deprecated" }.mapNotNull { claim ->
        val value = claim.path("mainsnak").path("datavalue").path("value")
        value.stringValue(null) ?: value.text("id") ?: value.text("time") ?: value.text("text")
    }
