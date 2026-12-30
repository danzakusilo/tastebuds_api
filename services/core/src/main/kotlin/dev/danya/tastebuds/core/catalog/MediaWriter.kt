package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.catalog.db.Tables.MEDIA
import dev.danya.tastebuds.core.catalog.db.Tables.MEDIA_EXTERNAL_ID
import dev.danya.tastebuds.core.catalog.db.tables.records.MediaRecord
import dev.danya.tastebuds.core.catalog.sources.ExternalId
import dev.danya.tastebuds.core.catalog.sources.ExternalIdType
import dev.danya.tastebuds.core.catalog.sources.FoundMedia
import org.jooq.DSLContext
import org.jooq.Query
import org.jooq.impl.DSL.row
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlin.uuid.toJavaUuid

/**
 * Turns what sources found into rows. It joins a stored work only by the rules in [workFor], and then only fills what is
 * empty. Rows are never merged: anyone can edit Wikidata, and its item for "Dune" lists the id of "Dune Messiah".
 */
internal class MediaWriter(
    private val database: DSLContext,
) {
    private class Work(
        val row: MediaRecord,
        val isNew: Boolean,
        /** Ids that a source gave to this work itself. */
        val ids: MutableSet<ExternalId> = mutableSetOf(),
        /** Ids that another source says belong to it. */
        val mentionedIds: MutableSet<ExternalId> = mutableSetOf(),
    ) {
        fun sharesIdWith(media: FoundMedia) = (media.otherIds + media.id).any { it in ids || it in mentionedIds }

        /** Wikidata keeps different works apart, so its items don't share a row because of an id that both list. */
        fun isOtherItemThan(media: FoundMedia) = media.id.type == ExternalIdType.WIKIDATA && ids.any { it.type == ExternalIdType.WIKIDATA }

        fun hasTitleOf(media: FoundMedia) =
            storedForm(media.title) in row.titles() || media.otherTitles.any { storedForm(it) == row.searchTitle }

        fun hasSameDetailsAs(media: FoundMedia) =
            row.kind == media.kind.name &&
                row.year != null &&
                row.year == media.year &&
                row.searchTitle == storedForm(media.title) &&
                row.creators.map(::searchForm).any { creator -> media.creators.any { searchForm(it) == creator } }
    }

    fun write(everythingFound: List<FoundMedia>) {
        val found = everythingFound.filter { clean(it.title, LONGEST_TITLE).isNotEmpty() && (it.otherIds + it.id).none(::isNonsense) }
        val works = stored(found).toMutableList()
        val newIds = mutableListOf<Query>()
        // The best known entry goes first, so that it describes a work that a source has several times.
        found.sortedByDescending { it.popularity }.forEach { media ->
            val work = workFor(media, works) ?: newWork(media).also(works::add)
            work.row.fillWith(media)
            if (work.ids.add(media.id)) newIds += idOf(work, media.id, isMention = false)
            (media.otherIds - work.ids).filter(work.mentionedIds::add).forEach { newIds += idOf(work, it, isMention = true) }
        }
        database.batchInsert(works.filter { it.isNew }.map { it.row }).execute()
        database.batchUpdate(works.filter { !it.isNew && it.row.modified() }.map { it.row }).execute()
        database.batch(newIds).execute()
    }

    /**
     * The stored work that [media] is: the one that its source gave this id before. Or the oldest that shares any id with it
     * and has its title. Or the oldest with the same kind, title, year and creator.
     */
    private fun workFor(
        media: FoundMedia,
        works: List<Work>,
    ): Work? =
        works.find { media.id in it.ids }
            ?: works.filter { it.sharesIdWith(media) && !it.isOtherItemThan(media) && it.hasTitleOf(media) }.minByOrNull { it.row.id }
            ?: works.filter { it.hasSameDetailsAs(media) }.minByOrNull { it.row.id }

    /** The works that something [found] could be, with all their ids. */
    private fun stored(found: List<FoundMedia>): List<Work> {
        val ids = found.flatMap { it.otherIds + it.id }.distinct()
        val withSameId =
            database
                .select(MEDIA_EXTERNAL_ID.MEDIA_ID)
                .from(MEDIA_EXTERNAL_ID)
                .where(row(MEDIA_EXTERNAL_ID.SOURCE, MEDIA_EXTERNAL_ID.EXTERNAL_ID).`in`(ids.map { row(it.type.name, it.value) }))
        val details = found.filter { it.year != null }.map { row(storedForm(it.title), it.kind.name, it.year) }
        val works =
            database
                .selectFrom(MEDIA)
                .where(MEDIA.ID.`in`(withSameId))
                .or(row(MEDIA.SEARCH_TITLE, MEDIA.KIND, MEDIA.YEAR).`in`(details))
                .fetch { Work(it, isNew = false) }
        val worksById = works.associateBy { it.row.id }
        database.selectFrom(MEDIA_EXTERNAL_ID).where(MEDIA_EXTERNAL_ID.MEDIA_ID.`in`(worksById.keys)).forEach {
            val work = worksById.getValue(it.mediaId)
            (if (it.isMention) work.mentionedIds else work.ids) += ExternalId(ExternalIdType.valueOf(it.source), it.externalId)
        }
        return works
    }

    @OptIn(ExperimentalUuidApi::class)
    private fun newWork(media: FoundMedia): Work {
        val row = database.newRecord(MEDIA)
        row.id = Uuid.generateV7().toJavaUuid()
        row.kind = media.kind.name
        row.title = clean(media.title, LONGEST_TITLE)
        row.searchTitle = storedForm(media.title)
        row.creators = emptyArray()
        row.tags = emptyArray()
        row.popularity = 0
        return Work(row, isNew = true)
    }

    private fun idOf(
        work: Work,
        id: ExternalId,
        isMention: Boolean,
    ): Query =
        database
            .insertInto(MEDIA_EXTERNAL_ID)
            .set(MEDIA_EXTERNAL_ID.SOURCE, id.type.name)
            .set(MEDIA_EXTERNAL_ID.EXTERNAL_ID, id.value)
            .set(MEDIA_EXTERNAL_ID.MEDIA_ID, work.row.id)
            .set(MEDIA_EXTERNAL_ID.IS_MENTION, isMention)
            // The source itself can give an id that was only mentioned before.
            .onConflict(MEDIA_EXTERNAL_ID.SOURCE, MEDIA_EXTERNAL_ID.EXTERNAL_ID, MEDIA_EXTERNAL_ID.MEDIA_ID)
            .doUpdate()
            .set(MEDIA_EXTERNAL_ID.IS_MENTION, isMention)
}

/** Takes from [media] what is missing here, and all its titles for the search. The shown title, kind and creators stay. */
private fun MediaRecord.fillWith(media: FoundMedia) {
    year = year ?: media.year
    description = description ?: media.description?.let { clean(it, LONGEST_DESCRIPTION) }
    coverUrl = coverUrl ?: media.coverUrl?.takeIf(HTTPS_ADDRESS::matches)
    if (creators.isEmpty()) creators = names(media.creators, MAX_CREATORS)
    if (tags.isEmpty()) tags = names(media.tags, MAX_TAGS)
    popularity = maxOf(popularity, media.popularity)
    val titles =
        (listOf(searchTitle) + titles() + storedForm(media.title) + media.otherTitles.map(::storedForm))
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_TITLES)
    searchTitles = titles.joinToString(" | ", "| ", " |")
    searchText = (listOf(searchTitles) + creators.map(::searchForm) + listOfNotNull(year?.toString())).joinToString(" ", postfix = " ")
}

private fun names(
    names: List<String>,
    most: Int,
): Array<String> =
    names
        .map { clean(it, LONGEST_NAME) }
        .filter { it.isNotEmpty() }
        .distinct()
        .take(most)
        .toTypedArray()

private fun MediaRecord.titles(): List<String> = searchTitles?.split('|')?.map { it.trim() }.orEmpty()

private fun storedForm(title: String) = searchForm(clean(title, LONGEST_TITLE)).take(LONGEST_TITLE).trim()

/**
 * Without control characters, and without invisible ones such as those that turn the direction of the text. The two
 * joiners stay, because Persian, Hindi and many emoji need them.
 */
private fun clean(
    text: String,
    longest: Int,
): String =
    text
        .take(2 * longest)
        .replace(CONTROL, " ")
        .replace(INVISIBLE, "")
        .trim()
        .take(longest)

/** Postgres refuses some control characters, and no source has such ids. */
private fun isNonsense(id: ExternalId) = id.value.length > LONGEST_ID || CONTROL.containsMatchIn(id.value)

private val CONTROL = Regex("[\\p{Cc}\\p{Zl}\\p{Zp}]+")
private val INVISIBLE = Regex("[\\p{Cf}&&[^\\u200c\\u200d]]")
private val HTTPS_ADDRESS = Regex("https://[!-~]{1,500}")
private const val LONGEST_ID = 100
private const val LONGEST_TITLE = 300
private const val LONGEST_NAME = 200
private const val LONGEST_DESCRIPTION = 4_000
private const val MAX_CREATORS = 10
private const val MAX_TAGS = 40
private const val MAX_TITLES = 150
