package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.catalog.sources.SourceOutcome
import dev.danya.tastebuds.observability.WideEvent

/**
 * Searches our database, after asking the sources to fill it. Only the first page of a search asks them. A late answer, or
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

    /** Waits for the requests that had no turn yet only when there is nothing to show without them. */
    private fun firstPage(
        text: SearchText,
        kinds: Set<MediaKind>,
        caller: SearchCaller,
    ): List<FoundRow> {
        fun look() = store.search(text, kinds, after = null, PAGE_SIZE + 1)
        val asked = sources.ask(text, kinds, caller)
        val found = look()
        if (found.isNotEmpty()) return found
        val answers = asked.waitForAll()
        return look().ifEmpty {
            val isForTheDay = answers.any { it.outcome == SourceOutcome.OVER_DAILY_LIMIT }
            answers.mapNotNull { it.retryAfter }.maxOrNull()?.let { throw TooManySearches(it, isForTheDay) }
            if (answers.any { !it.isAnswered }) throw SourcesUnavailable()
            emptyList()
        }
    }

    private companion object {
        const val PAGE_SIZE = 20
    }
}
