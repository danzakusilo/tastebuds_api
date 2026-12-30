package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.catalog.db.Tables.ANSWERED_SEARCH
import dev.danya.tastebuds.core.catalog.db.Tables.MEDIA
import dev.danya.tastebuds.core.catalog.db.tables.Media
import dev.danya.tastebuds.core.catalog.sources.Found
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL
import org.jooq.impl.DSL.escape
import org.jooq.types.DayToSecond
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal class FoundRow(
    val media: MediaSummary,
    val position: SearchPosition,
    /** One of its titles is exactly the text, and it is well known. So it is probably what the search is about. */
    val isWellKnownTitle: Boolean,
)

/** Our own media in Postgres: what the sources found, one row per work, and which searches they have answered. */
internal class MediaStore(
    private val database: DSLContext,
) : MediaCatalog {
    private val writer = ReentrantLock()

    override fun contains(id: UUID): Boolean = database.fetchExists(MEDIA, MEDIA.ID.eq(id))

    /**
     * One page of the media that match [text]: every word has to start a word of a title, a creator or the year. Only the
     * [MAX_CANDIDATES] best known matches count, and those with exactly this title, so that a common word doesn't read and
     * sort the whole table.
     */
    fun search(
        text: SearchText,
        kinds: Set<MediaKind>,
        after: SearchPosition?,
        size: Int,
    ): List<FoundRow> {
        val candidate = MEDIA.`as`("candidate")
        val matches =
            MEDIA.KIND
                .`in`(kinds.map { it.name })
                .and(DSL.and(text.normalized.split(' ').map(::hasWord)))
        val best =
            database
                .selectFrom(MEDIA)
                .where(matches)
                .orderBy(MEDIA.POPULARITY.desc(), MEDIA.ID)
                .limit(MAX_CANDIDATES)
        val withThisTitle =
            database
                .selectFrom(MEDIA)
                .where(matches)
                .and(MEDIA.SEARCH_TITLE.eq(text.normalized))
                .orderBy(MEDIA.POPULARITY.desc(), MEDIA.ID)
                .limit(MAX_CANDIDATES)
        val candidates = best.union(withThisTitle).asTable(candidate)
        val score = score(candidate, text.normalized)
        val isWellKnownTitle = DSL.field(hasTitle(candidate, text.normalized).and(isWellKnown(candidate)))
        val matching =
            database
                .select(
                    candidate.ID,
                    candidate.KIND,
                    candidate.TITLE,
                    candidate.YEAR,
                    candidate.CREATORS,
                    candidate.COVER_URL,
                    score,
                    isWellKnownTitle,
                ).from(candidates)
                .orderBy(score.desc(), candidate.ID)
        val page = if (after == null) matching.limit(size) else matching.seek(after.score, after.id).limit(size)
        return page.fetch { row ->
            FoundRow(
                MediaSummary(
                    id = row[candidate.ID],
                    kind = MediaKind.valueOf(row[candidate.KIND]),
                    title = row[candidate.TITLE],
                    year = row[candidate.YEAR],
                    creators = row[candidate.CREATORS].toList(),
                    coverUrl = row[candidate.COVER_URL],
                ),
                SearchPosition(row[score], row[candidate.ID]),
                row[isWellKnownTitle],
            )
        }
    }

    private fun hasWord(word: String): Condition {
        val start = if (isWrittenWithoutSpaces(word)) "%" else "% "
        return MEDIA.SEARCH_TEXT.like(start + escape(word, ESCAPE) + "%", ESCAPE)
    }

    private fun hasTitle(
        media: Media,
        text: String,
    ): Condition = media.SEARCH_TITLES.like("%| ${escape(text, ESCAPE)} |%", ESCAPE)

    private fun isWellKnown(media: Media): Condition =
        media.POPULARITY.ge(WELL_KNOWN).or(media.KIND.eq(MediaKind.PODCAST.name).and(media.POPULARITY.ge(WELL_KNOWN_PODCAST)))

    /**
     * How well a title fits, plus how well known the work is (0 to 100). So a well-known work with exactly this title
     * comes first, and a well-known one whose title goes on comes before an obscure one with exactly this title.
     */
    private fun score(
        media: Media,
        text: String,
    ): Field<Int> {
        val title = escape(text, ESCAPE)
        val titles = media.SEARCH_TITLES
        val fit =
            DSL
                .`when`(media.SEARCH_TITLE.eq(text), SHOWN_TITLE)
                .`when`(hasTitle(media, text), OTHER_TITLE)
                .`when`(titles.like("%| $title %", ESCAPE), START_OF_TITLE)
                .`when`(titles.like("% $title %", ESCAPE), INSIDE_TITLE)
                .otherwise(0)
        return media.POPULARITY.plus(fit)
    }

    /**
     * Those of [requests] that their source has answered within the last day. An answer for more kinds counts too, unless
     * the source had more than it sent.
     */
    fun answered(requests: List<SourceRequest>): Set<SourceRequest> {
        val answered =
            database
                .selectFrom(ANSWERED_SEARCH)
                .where(ANSWERED_SEARCH.SEARCH_HASH.`in`(requests.map { it.hash }.distinct()))
                .and(ANSWERED_SEARCH.ANSWERED_AT.gt(aDayAgo()))
                .fetch()
        return requests
            .filter { request ->
                val kinds = request.kinds.map { it.name }.toSet()
                answered.any {
                    it.searchHash == request.hash &&
                        it.source == request.source.name &&
                        (it.kinds.toSet() == kinds || (!it.isCutOff && it.kinds.toSet().containsAll(kinds)))
                }
            }.toSet()
    }

    /** Stores what a source [found] and that it has answered [request], both or neither. */
    fun save(
        request: SourceRequest,
        found: Found,
    ) = writer.withLock {
        // One writer at a time, so two searches that find the same work can't both add it. The lock in this process is there
        // because whoever waits for the one in the database holds a connection.
        database.transaction { transaction ->
            val database = transaction.dsl()
            database.fetch("select pg_advisory_xact_lock(?)", WRITER_LOCK)
            if (found.media.isNotEmpty()) MediaWriter(database).write(found.media)
            database
                .insertInto(ANSWERED_SEARCH)
                .set(ANSWERED_SEARCH.SEARCH_HASH, request.hash)
                .set(ANSWERED_SEARCH.SOURCE, request.source.name)
                .set(
                    ANSWERED_SEARCH.KINDS,
                    request.kinds
                        .map { it.name }
                        .sorted()
                        .toTypedArray(),
                ).set(ANSWERED_SEARCH.IS_CUT_OFF, found.isCutOff)
                .set(ANSWERED_SEARCH.ANSWERED_AT, DSL.currentOffsetDateTime())
                .onConflict(ANSWERED_SEARCH.SEARCH_HASH, ANSWERED_SEARCH.SOURCE, ANSWERED_SEARCH.KINDS)
                .doUpdate()
                .set(ANSWERED_SEARCH.IS_CUT_OFF, found.isCutOff)
                .set(ANSWERED_SEARCH.ANSWERED_AT, DSL.currentOffsetDateTime())
                .execute()
            database.deleteFrom(ANSWERED_SEARCH).where(ANSWERED_SEARCH.ANSWERED_AT.lt(aDayAgo())).execute()
        }
    }

    private fun aDayAgo() = DSL.currentOffsetDateTime().minus(DayToSecond.day("1"))

    companion object {
        private const val MAX_CANDIDATES = 1_000
        private const val ESCAPE = '!'
        const val WRITER_LOCK = 0x6d65646961L // "media"

        /** Works that 14 or more Wikipedia languages cover, or about as many people know. */
        private const val WELL_KNOWN = 50

        /** 8 languages. Even "Serial" has no more, because Wikipedia writes little about podcasts. */
        private const val WELL_KNOWN_PODCAST = 40
        private const val SHOWN_TITLE = 100
        private const val OTHER_TITLE = 80
        private const val START_OF_TITLE = 50
        private const val INSIDE_TITLE = 30
    }
}
