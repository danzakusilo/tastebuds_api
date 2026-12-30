package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.catalog.db.Tables.ANSWERED_SEARCH
import dev.danya.tastebuds.core.catalog.db.Tables.MEDIA
import dev.danya.tastebuds.core.catalog.sources.FoundMedia
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL
import org.jooq.impl.DSL.escape
import org.jooq.types.DayToSecond

internal class FoundRow(
    val media: MediaSummary,
    val position: SearchPosition,
)

/** Our own media in Postgres: what the sources found, one row per work, and which searches they have answered. */
internal class MediaStore(
    private val database: DSLContext,
) {
    /** One page of the media that match [text]: every word has to start a word of a title, a creator or the year. */
    fun search(
        text: SearchText,
        kinds: Set<MediaKind>,
        after: SearchPosition?,
        size: Int,
    ): List<FoundRow> {
        if (text.normalized.isEmpty()) return emptyList()
        val score = score(text.normalized)
        val matching =
            database
                .select(MEDIA.ID, MEDIA.KIND, MEDIA.TITLE, MEDIA.YEAR, MEDIA.CREATORS, MEDIA.COVER_URL, score)
                .from(MEDIA)
                .where(MEDIA.MERGED_INTO.isNull)
                .and(MEDIA.KIND.`in`(kinds.map { it.name }))
                .and(DSL.and(text.normalized.split(' ').map(::hasWord)))
                .orderBy(score.desc(), MEDIA.ID)
        val page = if (after == null) matching.limit(size) else matching.seek(after.score, after.id).limit(size)
        return page.fetch { row ->
            FoundRow(
                MediaSummary(
                    id = row[MEDIA.ID],
                    kind = MediaKind.valueOf(row[MEDIA.KIND]),
                    title = row[MEDIA.TITLE],
                    year = row[MEDIA.YEAR],
                    creators = row[MEDIA.CREATORS].toList(),
                    coverUrl = row[MEDIA.COVER_URL],
                ),
                SearchPosition(row[score], row[MEDIA.ID]),
            )
        }
    }

    private fun hasWord(word: String): Condition {
        val start = if (isWrittenWithoutSpaces(word)) "%" else "% "
        return MEDIA.SEARCH_TEXT.like(start + escape(word, ESCAPE) + "%", ESCAPE)
    }

    /**
     * How well a title fits, plus how well known the work is (0 to 100). So a well-known work with exactly this title
     * comes first, and a well-known one whose title goes on comes before an obscure one with exactly this title.
     */
    private fun score(text: String): Field<Int> {
        val title = escape(text, ESCAPE)
        val titles = MEDIA.SEARCH_TITLES
        val fit =
            DSL
                .`when`(titles.like("| $title |%", ESCAPE), SHOWN_TITLE)
                .`when`(titles.like("%| $title |%", ESCAPE), OTHER_TITLE)
                .`when`(titles.like("%| $title %", ESCAPE), START_OF_TITLE)
                .`when`(titles.like("% $title %", ESCAPE), INSIDE_TITLE)
                .otherwise(0)
        return MEDIA.POPULARITY.plus(fit)
    }

    /** Those of [requests] that their source has answered within the last day. */
    fun answered(requests: List<SourceRequest>): Set<SourceRequest> {
        val answered =
            database
                .select(ANSWERED_SEARCH.SEARCH_HASH, ANSWERED_SEARCH.SOURCE)
                .from(ANSWERED_SEARCH)
                .where(ANSWERED_SEARCH.SEARCH_HASH.`in`(requests.map { it.hash }))
                .and(ANSWERED_SEARCH.ANSWERED_AT.gt(aDayAgo()))
                .fetchSet { (hash, source) -> hash to source }
        return requests.filter { (it.hash to it.source.name) in answered }.toSet()
    }

    /** Stores what a source [found] and that it has answered [request], both or neither. */
    fun save(
        request: SourceRequest,
        found: List<FoundMedia>,
    ) {
        database.transaction { transaction ->
            val database = transaction.dsl()
            // One writer at a time, so two searches that find the same work can't both add it, or lock each other out.
            database.fetch("select pg_advisory_xact_lock(?)", WRITER_LOCK)
            if (found.isNotEmpty()) MediaWriter(database).write(found)
            database
                .insertInto(ANSWERED_SEARCH, ANSWERED_SEARCH.SEARCH_HASH, ANSWERED_SEARCH.SOURCE, ANSWERED_SEARCH.ANSWERED_AT)
                .values(DSL.value(request.hash), DSL.value(request.source.name), DSL.currentOffsetDateTime())
                .onConflict(ANSWERED_SEARCH.SEARCH_HASH, ANSWERED_SEARCH.SOURCE)
                .doUpdate()
                .set(ANSWERED_SEARCH.ANSWERED_AT, DSL.currentOffsetDateTime())
                .execute()
            database.deleteFrom(ANSWERED_SEARCH).where(ANSWERED_SEARCH.ANSWERED_AT.lt(aDayAgo())).execute()
        }
    }

    private fun aDayAgo() = DSL.currentOffsetDateTime().minus(DayToSecond.day("1"))

    private companion object {
        const val ESCAPE = '!'
        const val WRITER_LOCK = 0x6d65646961L // "media"
        const val SHOWN_TITLE = 100
        const val OTHER_TITLE = 80
        const val START_OF_TITLE = 50
        const val INSIDE_TITLE = 30
    }
}
