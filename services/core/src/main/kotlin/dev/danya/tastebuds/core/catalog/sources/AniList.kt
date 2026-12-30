package dev.danya.tastebuds.core.catalog.sources

import dev.danya.tastebuds.core.catalog.MediaKind
import dev.danya.tastebuds.core.catalog.RequestBudget
import dev.danya.tastebuds.core.catalog.RequestLimit
import dev.danya.tastebuds.core.catalog.SearchText
import tools.jackson.databind.JsonNode
import java.net.URI
import java.time.Duration

/** Anime, from https://docs.anilist.co. */
internal class AniList(
    private val client: SourceClient,
    private val address: URI,
    budget: RequestBudget,
) : MediaSource {
    override val name = "anilist"
    override val guard = SourceGuard(parallelRequests = 3) { budget.take(name, 1, LIMIT) }

    override fun requests(
        text: SearchText,
        kinds: Set<MediaKind>,
    ) = if (MediaKind.ANIME in kinds) listOf(setOf(MediaKind.ANIME)) else emptyList()

    override fun search(
        text: SearchText,
        kinds: Set<MediaKind>,
    ): List<FoundMedia> =
        client
            .post(address, mapOf("query" to QUERY, "variables" to mapOf("text" to text.typed)))
            .path("data")
            .path("Page")
            .requiredList("media")
            .mapNotNull(::toMedia)

    private fun toMedia(anime: JsonNode): FoundMedia? {
        val id = anime.int("id")
        val title = anime.path("title")
        val titles = listOfNotNull(title.text("english"), title.text("romaji"), title.text("native"))
        if (id == null || titles.isEmpty()) return null
        return FoundMedia(
            id = ExternalId(ExternalIdType.ANILIST, id.toString()),
            kind = MediaKind.ANIME,
            title = titles.first(),
            year = anime.path("startDate").int("year"),
            creators = anime.path("studios").path("nodes").mapNotNull { it.text("name") },
            popularity = popularity((anime.int("popularity") ?: 0) / USERS_PER_POINT, FAMOUS),
            otherIds = setOfNotNull(anime.int("idMal")?.let { ExternalId(ExternalIdType.MYANIMELIST, it.toString()) }),
            otherTitles = titles.drop(1) + anime.texts("synonyms"),
            description = anime.text("description")?.take(LONGEST_DESCRIPTION)?.replace(HTML_TAG, ""),
            tags = anime.texts("genres") + anime.path("tags").filter(::isTelling).mapNotNull { it.text("name") },
            coverUrl = anime.path("coverImage").text("large"),
        )
    }

    /** Tags have a rank that says how well they fit. One that gives away the plot is no use as a description. */
    private fun isTelling(tag: JsonNode) = (tag.int("rank") ?: 0) >= LOWEST_RANK && !tag.path("isMediaSpoiler").booleanValue(false)

    private companion object {
        const val USERS_PER_POINT = 1_000
        const val FAMOUS = 1_000
        const val LOWEST_RANK = 60
        const val LONGEST_DESCRIPTION = 10_000
        val HTML_TAG = Regex("<[^<>]*>")

        /** What they allow at the moment. It is 90 when their server is well. */
        val LIMIT = RequestLimit(30, Duration.ofMinutes(1))
        val QUERY =
            """
            query (${'$'}text: String) {
              Page(perPage: 25) {
                media(search: ${'$'}text, type: ANIME, sort: SEARCH_MATCH, isAdult: false) {
                  id idMal synonyms genres description(asHtml: false) popularity
                  title { english romaji native }
                  startDate { year }
                  studios(isMain: true) { nodes { name } }
                  tags { name rank isMediaSpoiler }
                  coverImage { large }
                }
              }
            }
            """.trimIndent()
    }
}
