package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.catalog.db.Tables.COVER_SERVICE
import dev.danya.tastebuds.core.catalog.sources.CoverService
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL.currentOffsetDateTime
import org.jooq.types.DayToSecond
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.OffsetDateTime

/**
 * Lets all workers together ask a service one after the other. So its limit holds for all of them, nobody asks about a work that
 * another one is asking about, and a pause that the service wants is one for everybody.
 */
@Component
internal class CoverTurns(
    private val database: DSLContext,
) {
    /** The right to send requests to [service], until [endsAt] at the latest. */
    class Turn(
        val service: CoverService,
        val endsAt: OffsetDateTime,
    )

    fun isFree(service: CoverService): Boolean =
        !database.fetchExists(
            COVER_SERVICE,
            COVER_SERVICE.SERVICE.eq(service.name).and(COVER_SERVICE.FREE_AT.gt(currentOffsetDateTime())),
        )

    /** Null while another worker has it, or while the service gets a pause. */
    fun take(service: CoverService): Turn? {
        val end = inFuture(LONGEST_TURN)
        return database
            .insertInto(COVER_SERVICE)
            .set(COVER_SERVICE.SERVICE, service.name)
            .set(COVER_SERVICE.FREE_AT, end)
            .onConflict(COVER_SERVICE.SERVICE)
            .doUpdate()
            .set(COVER_SERVICE.FREE_AT, end)
            .where(COVER_SERVICE.FREE_AT.le(currentOffsetDateTime()))
            .returning(COVER_SERVICE.FREE_AT)
            .fetchOne { Turn(service, it.freeAt) }
    }

    /** Lets others ask the service after [pause]. Does nothing when the turn has taken too long and somebody else has it. */
    fun end(
        turn: Turn,
        pause: Duration,
    ) {
        database
            .update(COVER_SERVICE)
            .set(COVER_SERVICE.FREE_AT, inFuture(pause))
            .where(COVER_SERVICE.SERVICE.eq(turn.service.name))
            .and(COVER_SERVICE.FREE_AT.eq(turn.endsAt))
            .execute()
    }

    private companion object {
        /** Longer than [CoversJob] uses it, so this only matters when a worker has crashed. */
        val LONGEST_TURN: Duration = Duration.ofMinutes(2)
    }
}

internal fun inFuture(time: Duration): Field<OffsetDateTime> = currentOffsetDateTime().plus(DayToSecond.valueOf(time))
