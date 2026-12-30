package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.catalog.db.Tables.MEDIA
import dev.danya.tastebuds.core.catalog.db.Tables.STARTER_CATALOG
import dev.danya.tastebuds.core.catalog.sources.CoverId
import dev.danya.tastebuds.core.catalog.sources.CoverService
import dev.danya.tastebuds.core.catalog.sources.ExternalId
import dev.danya.tastebuds.core.catalog.sources.ExternalIdType
import dev.danya.tastebuds.core.catalog.sources.FoundMedia
import dev.danya.tastebuds.core.catalog.sources.Wikidata
import dev.danya.tastebuds.observability.WideEvent
import org.flywaydb.core.api.callback.Callback
import org.flywaydb.core.api.callback.Context
import org.flywaydb.core.api.callback.Event
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.springframework.core.io.ClassPathResource
import org.springframework.core.io.Resource
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.kotlinModule
import tools.jackson.module.kotlin.readValue
import java.security.MessageDigest
import java.sql.Connection
import java.util.HexFormat

/**
 * Loads the well-known works that every installation starts with, from a [file] with one work per line. Flyway calls it after
 * the migrations, so it runs in the `migrate` command and in local runs, and never in api or worker pods.
 */
internal class StarterCatalog(
    private val file: Resource = ClassPathResource("catalog/starter/works.jsonl"),
) : Callback {
    override fun getCallbackName() = "starter-catalog"

    override fun supports(
        event: Event,
        context: Context?,
    ) = event == Event.AFTER_MIGRATE

    /** False, because [load] has a transaction of its own. */
    override fun canHandleInTransaction(
        event: Event,
        context: Context?,
    ) = false

    override fun handle(
        event: Event,
        context: Context,
    ) {
        val works = load(context.connection)
        WideEvent.current()?.put("catalog.starter.works", works)
    }

    /**
     * Adds and updates all works of the file, or none. Returns their number, or 0 when this is the file that was loaded last.
     */
    fun load(connection: Connection): Int {
        val content = file.contentAsByteArray
        val hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content))
        return DSL.using(connection, SQLDialect.POSTGRES).transactionResult { transaction ->
            val database = transaction.dsl()
            database.fetch("select pg_advisory_xact_lock(?)", MediaStore.WRITER_LOCK)
            if (database.fetchExists(STARTER_CATALOG, STARTER_CATALOG.SHA256.eq(hash))) return@transactionResult 0
            val works = read(content.decodeToString())
            // The sources may correct the works that the new file no longer has.
            database
                .update(MEDIA)
                .set(MEDIA.IS_FROM_STARTER_CATALOG, false)
                .where(MEDIA.IS_FROM_STARTER_CATALOG)
                .execute()
            works.chunked(WORKS_AT_ONCE).forEach { MediaWriter(database, writesStarterCatalog = true).write(it) }
            database.deleteFrom(STARTER_CATALOG).execute()
            database.insertInto(STARTER_CATALOG).set(STARTER_CATALOG.SHA256, hash).execute()
            works.size
        }
    }

    private fun read(content: String): List<FoundMedia> =
        content.trimEnd().lines().mapIndexed { index, line ->
            try {
                json.readValue<StarterWork>(line).toMedia()
            } catch (e: JacksonException) {
                throw IllegalStateException("Line ${index + 1} of ${file.description} is broken: ${e.originalMessage}", e)
            } catch (e: IllegalArgumentException) {
                throw IllegalStateException("Line ${index + 1} of ${file.description} is broken: ${e.message}", e)
            }
        }

    /** One line of the file. `scripts/catalog/starter.py` writes it. */
    private class StarterWork(
        val id: String,
        val kind: MediaKind,
        val title: String,
        val links: Int,
        val year: Int?,
        val creators: List<String> = emptyList(),
        val titles: List<String> = emptyList(),
        val description: String?,
        val tags: List<String> = emptyList(),
        val ids: Map<ExternalIdType, List<String>> = emptyMap(),
        val cover: String?,
        val tmdb: String?,
        val igdb: String?,
    ) {
        fun toMedia(): FoundMedia {
            require(WIKIDATA_ID.matches(id)) { "\"$id\" is not an id of Wikidata" }
            require(title.isNotBlank()) { "$id has no title" }
            return FoundMedia(
                id = ExternalId(ExternalIdType.WIKIDATA, id),
                kind = kind,
                title = title,
                year = year,
                creators = creators,
                popularity = Wikidata.popularityOf(links),
                otherIds = ids.flatMap { (type, values) -> values.map { ExternalId(type, it) } }.toSet(),
                otherTitles = titles,
                description = description,
                tags = tags,
                coverUrl = cover,
                coverId = tmdb?.let { CoverId(CoverService.TMDB, it) } ?: igdb?.let { CoverId(CoverService.IGDB, it) },
            )
        }
    }

    private companion object {
        const val WORKS_AT_ONCE = 500
        val WIKIDATA_ID = Regex("Q[1-9][0-9]*")
        val json: JsonMapper = JsonMapper.builder().addModule(kotlinModule()).build()
    }
}
