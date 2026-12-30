package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.catalog.db.Tables.MEDIA
import dev.danya.tastebuds.core.catalog.db.tables.records.MediaRecord
import org.jooq.DSLContext
import org.jooq.impl.DSL.any
import org.springframework.stereotype.Component
import java.util.UUID

/** Reads only our own database, so it works in every role. */
@Component
internal class StoredMediaCatalog(
    private val database: DSLContext,
) : MediaCatalog {
    override fun contains(id: UUID): Boolean = database.fetchExists(MEDIA, MEDIA.ID.eq(id))

    override fun works(ids: Collection<UUID>): List<KnownWork> =
        database.selectFrom(MEDIA).where(MEDIA.ID.eq(any(*ids.toTypedArray()))).fetch(::toWork)

    private fun toWork(row: MediaRecord) =
        KnownWork(
            MediaSummary(row.id, MediaKind.valueOf(row.kind), row.title, row.year, row.creators.toList(), row.coverUrl),
            row.description,
            row.tags.toList(),
            row.popularity,
        )
}
