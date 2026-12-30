package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.catalog.db.Tables.COVER_LOOKUP
import dev.danya.tastebuds.core.catalog.db.Tables.MEDIA
import dev.danya.tastebuds.core.catalog.db.tables.Media
import dev.danya.tastebuds.core.catalog.sources.CoverId
import dev.danya.tastebuds.core.catalog.sources.CoverService
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL
import org.jooq.impl.DSL.any
import org.jooq.impl.DSL.currentOffsetDateTime
import org.jooq.types.DayToSecond
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.UUID

/** Which works need a picture of TMDB or IGDB, and what these have given us. Several workers can use it at the same time. */
@Component
internal class CoverStore(
    private val database: DSLContext,
) {
    fun isAnythingDue(service: CoverService): Boolean =
        database.fetchExists(COVER_LOOKUP.join(MEDIA).on(MEDIA.ID.eq(COVER_LOOKUP.MEDIA_ID)), isDue(service))

    /** Up to [most] works that [service] has to be asked about, with their ids there, and the best known ones first. */
    fun due(
        service: CoverService,
        most: Int,
    ): Map<UUID, CoverId> =
        selectDue(database, service)
            .orderBy(MEDIA.POPULARITY.desc(), MEDIA.ID)
            .limit(most)
            .associate { it.value1() to CoverId(service, it.value2()) }

    private fun selectDue(
        database: DSLContext,
        service: CoverService,
    ) = database
        .select(COVER_LOOKUP.MEDIA_ID, COVER_LOOKUP.EXTERNAL_ID)
        .from(COVER_LOOKUP)
        .join(MEDIA)
        .on(MEDIA.ID.eq(COVER_LOOKUP.MEDIA_ID))
        .where(isDue(service))

    /** A cover from anywhere else stays, so those works aren't due. */
    private fun isDue(service: CoverService): Condition =
        COVER_LOOKUP.SERVICE
            .eq(service.name)
            .and(COVER_LOOKUP.DUE_AT.le(currentOffsetDateTime()))
            .and(MEDIA.COVER_URL.isNull.or(MEDIA.COVER_SOURCE.eq(service.name)))

    /**
     * Stores what a service has answered about the works in [answered]: the address of the picture, or null when it has none.
     * A work that got another cover or another id in the meantime stays as it is.
     */
    fun save(
        service: CoverService,
        asked: Map<UUID, CoverId>,
        answered: Map<UUID, String?>,
    ) = write { database ->
        val stillDue =
            selectDue(database, service)
                .and(COVER_LOOKUP.MEDIA_ID.eq(any(*answered.keys.toTypedArray())))
                .filter { asked[it.value1()]?.value == it.value2() }
                .map { it.value1() }
        val updates =
            stillDue.flatMap { id ->
                val address = answered[id]
                val receivedAt = if (address == null) DSL.castNull(COVER_LOOKUP.RECEIVED_AT) else currentOffsetDateTime()
                listOf(
                    database
                        .update(MEDIA)
                        .set(MEDIA.COVER_URL, address)
                        .set(MEDIA.COVER_SOURCE, address?.let { service.name })
                        .where(MEDIA.ID.eq(id)),
                    database
                        .update(COVER_LOOKUP)
                        .set(COVER_LOOKUP.DUE_AT, inFuture(if (address == null) UNTIL_NEXT_TRY else service.renewAfter))
                        .set(COVER_LOOKUP.RECEIVED_AT, receivedAt)
                        .where(COVER_LOOKUP.MEDIA_ID.eq(id)),
                )
            }
        database.batch(updates).execute()
    }

    /** Puts [works] behind the others, so that one that always fails doesn't hold them up. */
    fun postpone(
        works: Collection<UUID>,
        time: Duration,
    ) {
        database
            .update(COVER_LOOKUP)
            .set(COVER_LOOKUP.DUE_AT, inFuture(time))
            .where(COVER_LOOKUP.MEDIA_ID.eq(any(*works.toTypedArray())))
            .execute()
    }

    fun isAnythingToDelete(inUse: Set<CoverService>): Boolean = database.fetchExists(COVER_LOOKUP, mustGo(inUse))

    /** Deletes up to [most] of the pictures that we may no longer keep, and returns how many. Those works are due again at once. */
    fun delete(
        inUse: Set<CoverService>,
        most: Int,
    ): Int =
        write { database ->
            val lookups =
                database
                    .selectFrom(COVER_LOOKUP)
                    .where(mustGo(inUse))
                    .limit(most)
                    .fetch()
            val ids = lookups.map { it.mediaId }.toTypedArray()
            database
                .update(MEDIA)
                .setNull(MEDIA.COVER_URL)
                .setNull(MEDIA.COVER_SOURCE)
                .where(MEDIA.ID.eq(any(*ids)))
                .and(MEDIA.COVER_SOURCE.`in`(CoverService.entries.map { it.name }))
                .execute()
            database
                .update(COVER_LOOKUP)
                .setNull(COVER_LOOKUP.RECEIVED_AT)
                .set(COVER_LOOKUP.DUE_AT, currentOffsetDateTime())
                .where(COVER_LOOKUP.MEDIA_ID.eq(any(*ids)))
                .execute()
        }

    private fun mustGo(inUse: Set<CoverService>): Condition =
        COVER_LOOKUP.RECEIVED_AT.isNotNull.and(
            COVER_LOOKUP.SERVICE
                .notIn(inUse.map { it.name })
                .or(isFresh().not()),
        )

    /** One writer at a time, as in [MediaStore.save], because a search can change the same works. */
    private fun <T> write(block: (DSLContext) -> T): T =
        database.transactionResult { transaction ->
            transaction.dsl().fetch("select pg_advisory_xact_lock(?)", MediaStore.WRITER_LOCK)
            block(transaction.dsl())
        }

    private companion object {
        val UNTIL_NEXT_TRY: Duration = Duration.ofDays(30)
    }
}

/**
 * The address of the cover, or null when it came from TMDB or IGDB so long ago that we may not use it any more. The worker deletes
 * such a picture, but it can be switched off.
 */
internal fun usableCover(media: Media): Field<String> {
    val isFree = media.COVER_SOURCE.isNull.or(media.COVER_SOURCE.notIn(CoverService.entries.map { it.name }))
    val lookup = DSL.selectOne().from(COVER_LOOKUP).where(COVER_LOOKUP.MEDIA_ID.eq(media.ID))
    return DSL.`when`(isFree.or(DSL.exists(lookup.and(isFresh()))), media.COVER_URL).`as`("usable_cover")
}

private fun isFresh(): Condition =
    DSL.or(
        CoverService.entries.map {
            val oldest = currentOffsetDateTime().minus(DayToSecond.valueOf(it.longestUse))
            COVER_LOOKUP.SERVICE.eq(it.name).and(COVER_LOOKUP.RECEIVED_AT.gt(oldest))
        },
    )
