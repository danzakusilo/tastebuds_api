package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.catalog.sources.SourceAnswer
import dev.danya.tastebuds.core.catalog.sources.SourceOutcome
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
        val (found, moreExpected) =
            when {
                text.saysTooLittle -> Rows(emptyList())
                after == null -> firstPage(text, kinds, caller)
                else -> Rows(store.search(text, kinds, after, PAGE_SIZE + 1))
            }
        val page = found.take(PAGE_SIZE)
        WideEvent.current()?.put("catalog.results", page.size)
        return MediaPage(
            items = page.map { it.media },
            nextCursor = if (found.size > PAGE_SIZE) SearchCursor.encode(hash, page.last().position) else null,
            moreExpected = moreExpected,
        )
    }

    private data class Rows(
        val found: List<FoundRow>,
        val moreExpected: Boolean = false,
    )

    /**
     * Asks the sources every time, but waits for them only when we know no well-known work with exactly this title. The
     * requests that had no turn yet count only when there is nothing to show without them.
     */
    private fun firstPage(
        text: SearchText,
        kinds: Set<MediaKind>,
        caller: SearchCaller,
    ): Rows {
        fun look() = store.search(text, kinds, after = null, PAGE_SIZE + 1)

        // Asking whether more is coming goes before the look. Otherwise what arrives in between would be missed.
        fun lookAgain(asked: MediaSources.Asked) = asked.isStillAsking().let { Rows(look(), it) }

        val asked = sources.ask(text, kinds, caller)
        val known = look()
        val isKnown = known.any { it.isWellKnownTitle }
        WideEvent.current()?.put("catalog.waited", !isKnown)
        if (isKnown) return Rows(known, asked.isAsking)
        asked.waitForFirst()
        return lookAgain(asked).takeIf { it.found.isNotEmpty() } ?: run {
            val answers = asked.waitForAll()
            lookAgain(asked).also { if (it.found.isEmpty() && !it.moreExpected) checkNothingExists(answers) }
        }
    }

    /** When nobody is being asked any more, "nothing found" is only true when every source has said so. */
    private fun checkNothingExists(answers: List<SourceAnswer>) {
        val isForTheDay = answers.any { it.outcome == SourceOutcome.OVER_DAILY_LIMIT }
        answers.mapNotNull { it.retryAfter }.maxOrNull()?.let { throw TooManySearches(it, isForTheDay) }
        if (answers.any { !it.isAnswered }) throw SourcesUnavailable()
    }

    private companion object {
        const val PAGE_SIZE = 20
    }
}
