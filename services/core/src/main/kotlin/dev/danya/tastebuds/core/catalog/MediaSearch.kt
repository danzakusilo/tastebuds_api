package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.catalog.sources.SourceAnswer
import dev.danya.tastebuds.observability.WideEvent

/**
 * Searches our database, and asks the sources to fill it. Only the first page of a search asks them. A late answer, or
 * another search, can still add works between two pages. Then an item can come twice, or a new one can be missed.
 */
internal class MediaSearch(
    private val sources: MediaSources,
    private val store: MediaStore,
) {
    fun search(
        text: SearchText,
        kinds: Set<MediaKind>,
        cursor: String?,
        caller: SearchCaller,
    ): MediaPage {
        val hash = text.hash(kinds)
        val after = cursor?.let { SearchCursor.decode(it, hash) ?: throw SearchRefused("The cursor doesn't belong to this search.") }
        val found =
            when {
                text.saysTooLittle -> emptyList()
                after == null -> firstPage(text, kinds, caller)
                else -> store.search(text, kinds, after, PAGE_SIZE + 1)
            }
        val page = found.take(PAGE_SIZE)
        WideEvent.current()?.put("catalog.results", page.size)
        return MediaPage(
            items = page.map { it.media },
            nextCursor = if (found.size > PAGE_SIZE) SearchCursor.encode(hash, page.last().position) else null,
        )
    }

    /**
     * Asks the sources every time, but waits for them only when we know no famous work with such a title. The requests that
     * had no turn yet count only when there is nothing to show without them.
     */
    private fun firstPage(
        text: SearchText,
        kinds: Set<MediaKind>,
        caller: SearchCaller,
    ): List<FoundRow> {
        fun look() = store.search(text, kinds, after = null, PAGE_SIZE + 1)
        val known = look()
        val asked = sources.ask(text, kinds, caller)
        val isKnown = known.any { it.isFamousAndFits }
        WideEvent.current()?.put("catalog.waited", !isKnown)
        if (isKnown) return known
        asked.waitForFirst()
        return look().ifEmpty {
            val answers = asked.waitForAll()
            look().ifEmpty { nothingFound(answers) }
        }
    }

    /** "Nothing found" is only true when every source has said so. */
    private fun nothingFound(answers: List<SourceAnswer>): List<FoundRow> {
        answers.mapNotNull { it.retryAfter }.maxOrNull()?.let { throw TooManySearches(it) }
        if (answers.any { !it.isAnswered }) throw SourcesUnavailable()
        return emptyList()
    }

    private companion object {
        const val PAGE_SIZE = 20
    }
}
