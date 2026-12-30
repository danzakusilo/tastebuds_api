package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.catalog.db.Tables.COVER_LOOKUP
import dev.danya.tastebuds.core.catalog.db.Tables.MEDIA
import dev.danya.tastebuds.core.catalog.db.Tables.MEDIA_ENTRY
import dev.danya.tastebuds.core.catalog.db.Tables.MEDIA_MENTION
import dev.danya.tastebuds.core.catalog.db.tables.records.CoverLookupRecord
import dev.danya.tastebuds.core.catalog.db.tables.records.MediaEntryRecord
import dev.danya.tastebuds.core.catalog.db.tables.records.MediaMentionRecord
import dev.danya.tastebuds.core.catalog.db.tables.records.MediaRecord
import dev.danya.tastebuds.core.catalog.sources.CoverService
import dev.danya.tastebuds.core.catalog.sources.ExternalId
import dev.danya.tastebuds.core.catalog.sources.ExternalIdType
import dev.danya.tastebuds.core.catalog.sources.FoundMedia
import org.jooq.DSLContext
import org.jooq.impl.DSL.row
import java.time.OffsetDateTime
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlin.uuid.toJavaUuid

/**
 * Turns what sources found into rows. Something new joins a stored work only by the rules in [workFor]. Works are never
 * merged: anyone can edit Wikidata, and its item for "Dune" lists the id of "Dune Messiah".
 */
internal class MediaWriter(
    private val database: DSLContext,
    /** True for the works of the starter catalogue, and false for what a source answered to a search. */
    private val writesStarterCatalog: Boolean = false,
) {
    private class Work(
        val row: MediaRecord,
        val isNew: Boolean,
        /** What sources say about it, by the id that each of them gives it. */
        val entries: MutableMap<ExternalId, MediaEntryRecord> = mutableMapOf(),
        val mentionedIds: MutableSet<ExternalId> = mutableSetOf(),
        /** What the worker needs to ask for a picture. It plays no part in which works are the same. */
        var coverLookup: CoverLookupRecord? = null,
    ) {
        /** True when the stored lookup has to be deleted. There can be a new one all the same. */
        var hasLostLookup = false

        fun dropFetchedCover() {
            if (CoverService.entries.any { it.name == row.coverSource }) {
                row.coverUrl = null
                row.coverSource = null
            }
        }

        fun sharesIdWith(media: FoundMedia) = (media.otherIds + media.id).any { it in entries || it in mentionedIds }

        /**
         * A source keeps different works apart, so a work that has an entry of this source takes no other one because of an
         * id. Otherwise an item that lists the ids and titles of many works would collect them all.
         */
        fun hasOtherEntryOf(source: ExternalIdType) = entries.keys.any { it.type == source }

        fun hasTitleOf(media: FoundMedia) =
            storedForm(media.title) in titles() || media.otherTitles.any { storedForm(it) == row.searchTitle }

        fun hasSameDetailsAs(media: FoundMedia) =
            row.kind == media.kind.name &&
                row.year != null &&
                row.year == media.year &&
                row.searchTitle == storedForm(media.title) &&
                row.creators.map(::searchForm).any { creator -> media.creators.any { searchForm(it) == creator } }

        fun titles(): List<String> = entries.values.flatMap { it.titles.toList() }
    }

    fun write(everythingFound: List<FoundMedia>) {
        // The best known one goes first, so that it describes a work that a source has several times.
        val found =
            everythingFound
                .filter { clean(it.title, LONGEST_TITLE).isNotEmpty() && (it.otherIds + it.id).none(::isNonsense) }
                .sortedByDescending { it.popularity }
                .distinctBy { it.id }
        val works = stored(found).toMutableList()
        val mentions = mutableListOf<MediaMentionRecord>()
        found.forEach { media ->
            val work = workFor(media, works) ?: newWork().also(works::add)
            val entry = work.entries.getOrPut(media.id) { newEntry(work, media.id) }
            entry.titles = titlesOf(media)
            entry.popularity = media.popularity
            describe(work, entry, media)
            noteOtherCover(work)
            work.row.popularity = work.entries.values.maxOf { it.popularity }
            work.row.updateSearch(work.titles())
            media.otherIds.filter(work.mentionedIds::add).mapTo(mentions) { MediaMentionRecord(it.type.name, it.value, work.row.id) }
        }
        val entries = works.flatMap { it.entries.values }
        // A record that was read knows its original values. A new one has none.
        val (newEntries, oldEntries) = entries.partition { it.original(MEDIA_ENTRY.MEDIA_ID) == null }
        database.batchInsert(works.filter { it.isNew }.map { it.row }).execute()
        database.batchUpdate(works.filter { !it.isNew && it.row.modified() }.map { it.row }).execute()
        database.batchInsert(newEntries).execute()
        database.batchUpdate(oldEntries.filter { it.modified() }).execute()
        database.batchInsert(mentions).execute()
        val lost = works.filter { it.hasLostLookup }.map { it.row.id }
        if (lost.isNotEmpty()) database.deleteFrom(COVER_LOOKUP).where(COVER_LOOKUP.MEDIA_ID.`in`(lost)).execute()
        val (newLookups, oldLookups) = works.mapNotNull { it.coverLookup }.partition { it.original(COVER_LOOKUP.MEDIA_ID) == null }
        database.batchInsert(newLookups).execute()
        database.batchUpdate(oldLookups.filter { it.modified() }).execute()
    }

    /**
     * The starter catalogue was chosen and checked, so it decides about its works alone: a newer file replaces everything,
     * also with nothing. Only a cover from another source stays when the file has none. The data of the file comes from
     * Wikidata too, so what it leaves out isn't taken from there again. Another source can fill it in.
     */
    private fun describe(
        work: Work,
        entry: MediaEntryRecord,
        media: FoundMedia,
    ) {
        val row = work.row
        when {
            writesStarterCatalog && !row.isFromStarterCatalog -> {
                work.entries.values.forEach { it.describes = it === entry }
                row.isFromStarterCatalog = true
                row.replaceWith(media)
                takeCoverId(work, media)
            }
            !entry.describes -> {
                row.fillWith(media)
                if (work.coverLookup == null) takeCoverId(work, media)
            }
            !row.isFromStarterCatalog -> {
                row.correctWith(media)
                takeCoverId(work, media)
            }
        }
    }

    /** The picture of the id before goes, because it can be that of another work. */
    private fun takeCoverId(
        work: Work,
        media: FoundMedia,
    ) {
        val id = media.coverId
        if (id == null) {
            if (saysThereIsNoCoverId(media)) dropCoverId(work)
            return
        }
        val lookup =
            work.coverLookup ?: database.newRecord(COVER_LOOKUP).also {
                it.mediaId = work.row.id
                work.coverLookup = it
            }
        if (lookup.service == id.service.name && lookup.externalId == id.value) return
        lookup.service = id.service.name
        lookup.externalId = id.value
        lookup.dueAt = OffsetDateTime.now()
        lookup.receivedAt = null
        work.dropFetchedCover()
    }

    /**
     * Only Wikidata knows these ids, so a missing one means nothing in other sources. In a search it means that somebody has
     * removed a wrong one. The starter file can be older than what a search found, so there only the kind counts.
     */
    private fun saysThereIsNoCoverId(media: FoundMedia) =
        media.id.type == ExternalIdType.WIKIDATA && (!writesStarterCatalog || media.kind !in KINDS_WITH_COVER_ID)

    private fun dropCoverId(work: Work) {
        if (work.coverLookup == null) return
        work.coverLookup = null
        work.hasLostLookup = true
        work.dropFetchedCover()
    }

    /** When another cover has replaced the fetched one, the service is asked again as soon as that one is gone. */
    private fun noteOtherCover(work: Work) {
        val lookup = work.coverLookup ?: return
        if (lookup.receivedAt != null && lookup.service != work.row.coverSource) {
            lookup.receivedAt = null
            lookup.dueAt = OffsetDateTime.now()
        }
    }

    /**
     * The stored work that [media] is: the one that its source gave this id before. Or the oldest that shares any id with it
     * and has its title. Or the oldest with the same kind, title, year and creator.
     */
    private fun workFor(
        media: FoundMedia,
        works: List<Work>,
    ): Work? =
        works.find { media.id in it.entries }
            ?: works
                .filter { it.sharesIdWith(media) && !it.hasOtherEntryOf(media.id.type) && it.hasTitleOf(media) }
                .minByOrNull { it.row.id }
            ?: works.filter { it.hasSameDetailsAs(media) }.minByOrNull { it.row.id }

    /** The works that something [found] could be, with all their entries and ids. */
    private fun stored(found: List<FoundMedia>): List<Work> {
        val ids = found.flatMap { it.otherIds + it.id }.distinct().map { row(it.type.name, it.value) }
        val withSameId =
            database
                .select(MEDIA_ENTRY.MEDIA_ID)
                .from(MEDIA_ENTRY)
                .where(row(MEDIA_ENTRY.SOURCE, MEDIA_ENTRY.EXTERNAL_ID).`in`(ids))
                .union(
                    database
                        .select(MEDIA_MENTION.MEDIA_ID)
                        .from(MEDIA_MENTION)
                        .where(row(MEDIA_MENTION.SOURCE, MEDIA_MENTION.EXTERNAL_ID).`in`(ids)),
                )
        val details = found.filter { it.year != null }.map { row(storedForm(it.title), it.kind.name, it.year) }
        val works =
            database
                .selectFrom(MEDIA)
                .where(MEDIA.ID.`in`(withSameId))
                .or(row(MEDIA.SEARCH_TITLE, MEDIA.KIND, MEDIA.YEAR).`in`(details))
                .fetch { Work(it, isNew = false) }
        val worksById = works.associateBy { it.row.id }
        database.selectFrom(MEDIA_ENTRY).where(MEDIA_ENTRY.MEDIA_ID.`in`(worksById.keys)).forEach {
            worksById.getValue(it.mediaId).entries[ExternalId(ExternalIdType.valueOf(it.source), it.externalId)] = it
        }
        database.selectFrom(MEDIA_MENTION).where(MEDIA_MENTION.MEDIA_ID.`in`(worksById.keys)).forEach {
            worksById.getValue(it.mediaId).mentionedIds += ExternalId(ExternalIdType.valueOf(it.source), it.externalId)
        }
        database.selectFrom(COVER_LOOKUP).where(COVER_LOOKUP.MEDIA_ID.`in`(worksById.keys)).forEach {
            worksById.getValue(it.mediaId).coverLookup = it
        }
        return works
    }

    @OptIn(ExperimentalUuidApi::class)
    private fun newWork(): Work {
        val row = database.newRecord(MEDIA)
        row.id = Uuid.generateV7().toJavaUuid()
        row.creators = emptyArray()
        row.tags = emptyArray()
        row.isFromStarterCatalog = false
        return Work(row, isNew = true)
    }

    /** The first entry of a work describes it. */
    private fun newEntry(
        work: Work,
        id: ExternalId,
    ): MediaEntryRecord {
        val entry = database.newRecord(MEDIA_ENTRY)
        entry.source = id.type.name
        entry.externalId = id.value
        entry.mediaId = work.row.id
        entry.describes = work.entries.isEmpty()
        return entry
    }
}

private fun MediaRecord.replaceWith(media: FoundMedia) {
    year = null
    description = null
    // The works of the file have ids of Wikidata, so this is also the source of the file's covers.
    if (coverSource == ExternalIdType.WIKIDATA.name) {
        coverUrl = null
        coverSource = null
    }
    creators = emptyArray()
    tags = emptyArray()
    correctWith(media)
}

/** Takes over what the entry says that describes this work. What it leaves out stays. */
private fun MediaRecord.correctWith(media: FoundMedia) {
    kind = media.kind.name
    title = clean(media.title, LONGEST_TITLE)
    searchTitle = storedForm(media.title)
    year = media.year ?: year
    description = descriptionOf(media) ?: description
    takeCoverOf(media)
    creators = names(media.creators, MAX_CREATORS).ifEmpty { creators }
    tags = names(media.tags, MAX_TAGS).ifEmpty { tags }
}

/** Takes only what is missing. */
private fun MediaRecord.fillWith(media: FoundMedia) {
    year = year ?: media.year
    description = description ?: descriptionOf(media)
    if (coverUrl == null) takeCoverOf(media)
    creators = creators.ifEmpty { names(media.creators, MAX_CREATORS) }
    tags = tags.ifEmpty { names(media.tags, MAX_TAGS) }
}

private fun MediaRecord.updateSearch(titles: List<String>) {
    val all = (listOf(searchTitle) + titles).filter { it.isNotEmpty() }.distinct().take(MAX_TITLES)
    searchTitles = all.joinToString(" | ", "| ", " |")
    searchText = (listOf(searchTitles) + creators.map(::searchForm) + listOfNotNull(year?.toString())).joinToString(" ", postfix = " ")
}

private fun titlesOf(media: FoundMedia): Array<String> =
    (listOf(media.title) + media.otherTitles)
        .map(::storedForm)
        .filter { it.isNotEmpty() }
        .distinct()
        .take(MAX_TITLES)
        .toTypedArray()

private fun descriptionOf(media: FoundMedia) = media.description?.let { clean(it, LONGEST_DESCRIPTION) }?.ifEmpty { null }

private fun MediaRecord.takeCoverOf(media: FoundMedia) {
    coverUrl = media.coverUrl?.takeIf(HTTPS_ADDRESS::matches) ?: return
    coverSource = media.id.type.name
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
private val KINDS_WITH_COVER_ID = setOf(MediaKind.FILM, MediaKind.TV, MediaKind.GAME)
private const val LONGEST_ID = 100
private const val LONGEST_TITLE = 300
private const val LONGEST_NAME = 200
private const val LONGEST_DESCRIPTION = 4_000
private const val MAX_CREATORS = 10
private const val MAX_TAGS = 40
private const val MAX_TITLES = 150
