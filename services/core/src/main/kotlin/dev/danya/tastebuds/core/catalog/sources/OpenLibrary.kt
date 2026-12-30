package dev.danya.tastebuds.core.catalog.sources

import dev.danya.tastebuds.core.catalog.MediaKind
import dev.danya.tastebuds.core.catalog.SearchText
import dev.danya.tastebuds.core.catalog.searchForm
import tools.jackson.databind.JsonNode
import java.net.URI

/** Books, from https://openlibrary.org/dev/docs/api/search. */
internal class OpenLibrary(
    private val client: SourceClient,
    private val address: URI,
) : MediaSource {
    override val name = "open_library"
    override val guard = SourceGuard(parallelRequests = 3)

    override fun requests(kinds: Set<MediaKind>) = if (MediaKind.BOOK in kinds) listOf(setOf(MediaKind.BOOK)) else emptyList()

    override fun search(
        text: SearchText,
        kinds: Set<MediaKind>,
    ): List<FoundMedia> {
        if (text.words.isEmpty()) return emptyList()
        return client
            .get(address.resolve("/search.json"), "q" to text.words.joinToString(" "), "limit" to "50", "fields" to FIELDS)
            .requiredList("docs")
            .mapNotNull(::toMedia)
            .groupBy { book -> if (book.creators.isEmpty()) book.ids else searchForm(book.title) to book.creators.map(::searchForm) }
            .values
            .map(::asOne)
    }

    /**
     * Open Library often has the same book several times. Entries with the same title and the same authors become one book
     * with all their ids, described by the entry that most people use.
     */
    private fun asOne(entries: List<FoundMedia>): FoundMedia =
        entries.maxBy { it.popularity }.copy(
            ids = entries.flatMap { it.ids }.toSet(),
            year = entries.mapNotNull { it.year }.minOrNull(),
        )

    private fun toMedia(book: JsonNode): FoundMedia? {
        val id = book.text("key")?.substringAfterLast('/')
        val title = book.text("title")
        if (id == null || title == null) return null
        return FoundMedia(
            kind = MediaKind.BOOK,
            title = title,
            year = book.int("first_publish_year"),
            creators = book.texts("author_name"),
            popularity = popularity(book.int("readinglog_count") ?: 0, FAMOUS),
            ids = setOf(ExternalId(ExternalIdType.OPEN_LIBRARY_WORK, id)),
            otherTitles = book.texts("alternative_title"),
            tags = book.texts("subject"),
            coverUrl = book.int("cover_i")?.let { "https://covers.openlibrary.org/b/id/$it-M.jpg" },
        )
    }

    private companion object {
        /** `readinglog_count`: how many people have the book on one of their lists. */
        const val FAMOUS = 30_000
        const val FIELDS = "key,title,alternative_title,first_publish_year,author_name,cover_i,readinglog_count,subject"
    }
}
