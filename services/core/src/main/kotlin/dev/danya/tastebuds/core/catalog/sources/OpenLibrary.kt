package dev.danya.tastebuds.core.catalog.sources

import dev.danya.tastebuds.core.catalog.MediaKind
import dev.danya.tastebuds.core.catalog.RequestBudget
import dev.danya.tastebuds.core.catalog.RequestLimit
import dev.danya.tastebuds.core.catalog.SearchText
import tools.jackson.databind.JsonNode
import java.net.URI
import java.time.Duration

/** Books, from https://openlibrary.org/dev/docs/api/search. */
internal class OpenLibrary(
    private val client: SourceClient,
    private val address: URI,
    budget: RequestBudget,
) : MediaSource {
    override val name = "open_library"
    override val guard = SourceGuard(parallelRequests = 3) { budget.take(name, 1, LIMIT) }

    override fun requests(
        text: SearchText,
        kinds: Set<MediaKind>,
    ) = if (MediaKind.BOOK in kinds && query(text).length >= SHORTEST_QUERY) listOf(setOf(MediaKind.BOOK)) else emptyList()

    private fun query(text: SearchText) = text.words.joinToString(" ")

    override fun search(
        text: SearchText,
        kinds: Set<MediaKind>,
    ): List<FoundMedia> =
        client
            .get(address.resolve("/search.json"), "q" to query(text), "limit" to "50", "fields" to FIELDS)
            .requiredList("docs")
            .mapNotNull(::toMedia)

    private fun toMedia(book: JsonNode): FoundMedia? {
        val id = book.text("key")?.substringAfterLast('/')
        val title = book.text("title")
        if (id == null || title == null) return null
        return FoundMedia(
            id = ExternalId(ExternalIdType.OPEN_LIBRARY_WORK, id),
            kind = MediaKind.BOOK,
            title = title,
            year = book.int("first_publish_year"),
            creators = book.texts("author_name"),
            popularity = popularity(book.int("readinglog_count") ?: 0, FAMOUS),
            otherTitles = book.texts("alternative_title"),
            tags = book.texts("subject"),
            coverUrl = book.int("cover_i")?.let { "https://covers.openlibrary.org/b/id/$it-M.jpg" },
        )
    }

    private companion object {
        /** It refuses shorter ones. */
        const val SHORTEST_QUERY = 3
        val LIMIT = RequestLimit(60, Duration.ofMinutes(1))

        /** `readinglog_count`: how many people have the book on one of their lists. */
        const val FAMOUS = 30_000
        const val FIELDS = "key,title,alternative_title,first_publish_year,author_name,cover_i,readinglog_count,subject"
    }
}
