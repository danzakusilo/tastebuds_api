package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.catalog.db.Tables.MEDIA
import dev.danya.tastebuds.core.catalog.db.Tables.MEDIA_EXTERNAL_ID
import dev.danya.tastebuds.core.catalog.db.tables.records.MediaExternalIdRecord
import dev.danya.tastebuds.core.catalog.db.tables.records.MediaRecord
import dev.danya.tastebuds.core.catalog.sources.ExternalId
import dev.danya.tastebuds.core.catalog.sources.ExternalIdType
import dev.danya.tastebuds.core.catalog.sources.FoundMedia
import org.jooq.DSLContext
import org.jooq.impl.DSL.row
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlin.uuid.toJavaUuid

/**
 * Turns what sources found into rows, one per work. Items are the same work when they share an external id, never because
 * of an equal title. Wikidata keeps different works apart, so two of its ids never end up in one row.
 */
internal class MediaWriter(
    private val database: DSLContext,
) {
    private class Work(
        val row: MediaRecord,
        val ids: MutableSet<ExternalId>,
        val isNew: Boolean,
    ) {
        val wikidataId get() = ids.find { it.type == ExternalIdType.WIKIDATA }

        fun isApartFrom(wikidataId: ExternalId?) = this.wikidataId != null && wikidataId != null && this.wikidataId != wikidataId
    }

    fun write(everythingFound: List<FoundMedia>) {
        // Postgres refuses some control characters, and an id that has one is nonsense.
        val found = everythingFound.filter { media -> media.ids.none { CONTROL.containsMatchIn(it.value) } }
        val works = stored(found.flatMap { it.ids }.distinct()).toMutableList()
        val owners = HashMap<ExternalId, Work>()
        works.forEach { work -> work.ids.forEach { owners[it] = work } }
        val storedIds = owners.keys.toSet()
        val duplicates = mutableListOf<Pair<Work, Work>>()
        val described = mutableSetOf<Work>()

        // A source can have several entries for one work, for example the seasons of a series. The best known describes it.
        found.sortedByDescending { it.popularity }.forEach { media ->
            val wikidataId = media.ids.find { it.type == ExternalIdType.WIKIDATA }
            val matches =
                media.ids
                    .mapNotNull(owners::get)
                    .distinct()
                    .filterNot { it.isApartFrom(wikidataId) }
                    .sortedBy { it.row.id }
            val work = matches.firstOrNull() ?: newWork().also(works::add)
            matches.drop(1).filterNot { it.isApartFrom(work.wikidataId) }.forEach { duplicate ->
                duplicates += duplicate to work
                works -= duplicate
                duplicate.ids.forEach { owners[it] = work }
                work.ids += duplicate.ids
                work.row.addTitles(duplicate.row.titles())
            }
            work.row.describe(media, replaces = (work.isNew || media.preferred) && work !in described)
            described += work
            media.ids.filter { it !in owners }.forEach {
                owners[it] = work
                work.ids += it
            }
        }

        database.batchInsert(works.filter { it.isNew }.map { it.row }).execute()
        database.batchUpdate(works.filter { !it.isNew && it.row.modified() }.map { it.row }).execute()
        duplicates.filter { (duplicate, _) -> !duplicate.isNew }.forEach { (duplicate, work) -> merge(duplicate, work) }
        database
            .batchInsert(
                (owners - storedIds).map { (id, work) -> MediaExternalIdRecord(id.type.name, id.value, work.row.id) },
            ).execute()
    }

    /** The works that have any of [ids], with all their ids. */
    private fun stored(ids: List<ExternalId>): List<Work> {
        val owners =
            database
                .select(MEDIA_EXTERNAL_ID.MEDIA_ID)
                .from(MEDIA_EXTERNAL_ID)
                .where(row(MEDIA_EXTERNAL_ID.SOURCE, MEDIA_EXTERNAL_ID.EXTERNAL_ID).`in`(ids.map { row(it.type.name, it.value) }))
        val allIds =
            database
                .selectFrom(MEDIA_EXTERNAL_ID)
                .where(MEDIA_EXTERNAL_ID.MEDIA_ID.`in`(owners))
                .fetchGroups(MEDIA_EXTERNAL_ID.MEDIA_ID)
        return database.selectFrom(MEDIA).where(MEDIA.ID.`in`(allIds.keys)).fetch { media ->
            val itsIds = allIds.getValue(media.id).map { ExternalId(ExternalIdType.valueOf(it.source), it.externalId) }
            Work(media, itsIds.toMutableSet(), isNew = false)
        }
    }

    @OptIn(ExperimentalUuidApi::class)
    private fun newWork(): Work {
        val row = database.newRecord(MEDIA)
        row.id = Uuid.generateV7().toJavaUuid()
        return Work(row, mutableSetOf(), isNew = true)
    }

    private fun merge(
        duplicate: Work,
        work: Work,
    ) {
        val (from, to) = duplicate.row.id to work.row.id
        database
            .update(MEDIA)
            .set(MEDIA.MERGED_INTO, to)
            .where(MEDIA.ID.eq(from))
            .or(MEDIA.MERGED_INTO.eq(from))
            .execute()
        database
            .update(MEDIA_EXTERNAL_ID)
            .set(MEDIA_EXTERNAL_ID.MEDIA_ID, to)
            .where(MEDIA_EXTERNAL_ID.MEDIA_ID.eq(from))
            .execute()
    }
}

/** Takes over what [media] says: all of it when it [replaces] what is there, otherwise only what is missing. */
private fun MediaRecord.describe(
    media: FoundMedia,
    replaces: Boolean,
) {
    fun <T : Any> better(
        old: T?,
        new: T?,
    ): T? = if (replaces) new ?: old else old ?: new

    if (replaces) {
        kind = media.kind.name
        title = clean(media.title, LONGEST_TITLE)
    }
    year = better(year, media.year)
    description = better(description, media.description?.let { clean(it, LONGEST_DESCRIPTION) })
    coverUrl = better(coverUrl, media.coverUrl?.takeIf(HTTPS_ADDRESS::matches))
    val oldCreators = creators.orEmpty().toList()
    val newCreators =
        media.creators
            .map { clean(it, LONGEST_NAME) }
            .distinct()
            .take(MAX_CREATORS)
    creators = better(oldCreators.ifEmpty { null }, newCreators.ifEmpty { null }).orEmpty().toTypedArray()
    val oldTags = tags.orEmpty().toList()
    val newTags = media.tags.map { clean(it, LONGEST_NAME) }
    tags = (if (replaces) newTags + oldTags else oldTags + newTags).distinct().take(MAX_TAGS).toTypedArray()
    popularity = maxOf(popularity ?: 0, media.popularity)
    addTitles(media.otherTitles + media.title)
}

private fun MediaRecord.titles(): List<String> = searchTitles?.split('|')?.map { it.trim() }.orEmpty()

private fun MediaRecord.addTitles(more: List<String>) {
    val titles =
        (listOf(title) + titles() + more)
            .map { searchForm(it).take(LONGEST_TITLE).trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_TITLES)
    searchTitles = titles.joinToString(" | ", "| ", " |")
    searchText = (listOf(searchTitles) + creators.map(::searchForm) + listOfNotNull(year?.toString())).joinToString(" ", postfix = " ")
}

/** No control character belongs in a name. */
private fun clean(
    text: String,
    longest: Int,
): String = text.replace(CONTROL, " ").trim().take(longest)

private val CONTROL = Regex("\\p{Cntrl}+")
private val HTTPS_ADDRESS = Regex("https://[!-~]{1,500}")
private const val LONGEST_TITLE = 300
private const val LONGEST_NAME = 200
private const val LONGEST_DESCRIPTION = 4_000
private const val MAX_CREATORS = 10
private const val MAX_TAGS = 40
private const val MAX_TITLES = 150
