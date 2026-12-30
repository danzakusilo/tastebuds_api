package dev.danya.tastebuds.core.matching

import dev.danya.tastebuds.core.matching.db.Tables.QUICK_MATCH
import dev.danya.tastebuds.core.matching.db.tables.records.QuickMatchRecord
import dev.danya.tastebuds.core.platform.AnonSessionPrincipal
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.JSONB
import org.jooq.impl.DSL
import org.jooq.types.DayToSecond
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.readValue
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlin.uuid.toJavaUuid

/** What a client can still expect of a match, see `tastebuds_spec` F01 §6. */
internal enum class MatchStatus {
    /** These are the final picks. */
    QUICK,

    /** The texts on the favourites are being read, and the picks can change. */
    REFINING,

    /** The texts, or at least one of them, count in these picks. */
    REFINED,

    /** A favourite has a text, which didn't count. */
    SKIPPED,
}

internal class QuickMatch(
    val id: UUID,
    val algoVersion: String,
    val status: MatchStatus,
    val fallback: Boolean,
    val picks: List<Pick>,
)

/** What a match was asked with, for looking at it again. */
internal class MatchQuestion(
    val favourites: List<UUID>,
    /** The ids of the takes whose texts have to be read. */
    val texts: List<UUID>,
    /** Decides who counts when too many people love the favourites. */
    val lot: ByteArray,
)

/** A match whose texts still have to be read [until] somebody stops waiting. */
internal class UnrefinedMatch(
    val owner: AnonSessionPrincipal,
    val question: MatchQuestion,
    val until: Instant,
)

@Component
internal class QuickMatchStore(
    private val database: DSLContext,
    private val json: JsonMapper,
) {
    /** Saves a new match of [owner] and forgets the oldest ones when there are many. With a [question] it is refined later. */
    @OptIn(ExperimentalUuidApi::class)
    fun save(
        owner: AnonSessionPrincipal,
        status: MatchStatus,
        question: MatchQuestion?,
        fallback: Boolean,
        algoVersion: String,
        picks: List<Pick>,
    ): QuickMatch {
        // The ids are in the order of time.
        val id = Uuid.generateV7().toJavaUuid()
        val refineUntil = if (question == null) DSL.inline(null, QUICK_MATCH.REFINE_UNTIL) else NOW.plus(LONGEST_WAIT)
        database
            .insertInto(QUICK_MATCH)
            .set(QUICK_MATCH.ID, id)
            .set(QUICK_MATCH.OWNER_ID, owner.sessionId)
            .set(QUICK_MATCH.STATUS, status.name)
            .set(QUICK_MATCH.FALLBACK, fallback)
            .set(QUICK_MATCH.ALGO_VERSION, algoVersion)
            .set(QUICK_MATCH.PICKS, JSONB.jsonb(json.writeValueAsString(picks)))
            .set(QUICK_MATCH.EXPIRES_AT, owner.expiresAt.atOffset(ZoneOffset.UTC))
            .set(QUICK_MATCH.FAVOURITES, question?.favourites?.toTypedArray())
            .set(QUICK_MATCH.TEXTS, question?.texts?.toTypedArray())
            .set(QUICK_MATCH.LOT, question?.lot)
            .set(QUICK_MATCH.REFINE_UNTIL, refineUntil)
            .execute()
        val older =
            DSL
                .select(QUICK_MATCH.ID)
                .from(QUICK_MATCH)
                .where(QUICK_MATCH.OWNER_ID.eq(owner.sessionId))
                .orderBy(QUICK_MATCH.ID.desc())
                .offset(MOST_PER_SESSION)
        database.deleteFrom(QUICK_MATCH).where(QUICK_MATCH.ID.`in`(older)).execute()
        return QuickMatch(id, algoVersion, status, fallback, picks)
    }

    fun find(
        owner: AnonSessionPrincipal,
        id: UUID,
    ): QuickMatch? =
        database
            .select(QUICK_MATCH, DSL.field(QUICK_MATCH.REFINE_UNTIL.le(NOW)))
            .from(QUICK_MATCH)
            .where(QUICK_MATCH.ID.eq(id))
            .and(QUICK_MATCH.OWNER_ID.eq(owner.sessionId))
            .fetchOne { (row, isTooLate) -> toMatch(row, isTooLate == true) }

    /** This says SKIPPED on its own when the time is over, so that nobody waits for a worker that isn't there. */
    private fun toMatch(
        row: QuickMatchRecord,
        isTooLate: Boolean,
    ): QuickMatch {
        val status = MatchStatus.valueOf(row.status)
        if (status == MatchStatus.REFINED) {
            val picks = json.readValue<List<Pick>>(row.refinedPicks.data())
            return QuickMatch(row.id, row.refinedVersion, status, isFallback(picks), picks)
        }
        val told = if (status == MatchStatus.REFINING && isTooLate) MatchStatus.SKIPPED else status
        return QuickMatch(row.id, row.algoVersion, told, row.fallback, json.readValue(row.picks.data()))
    }

    /** Null when there is nothing to do any more: the match is gone or done, or its time is over. */
    fun findUnrefined(id: UUID): UnrefinedMatch? =
        database.selectFrom(QUICK_MATCH).where(isUnrefined(id)).fetchOne { row ->
            val owner = AnonSessionPrincipal(row.ownerId, row.expiresAt.toInstant())
            UnrefinedMatch(owner, MatchQuestion(row.favourites.toList(), row.texts.toList(), row.lot), row.refineUntil.toInstant())
        }

    /** Says whether it was in time, and whether the texts are still there. */
    fun refine(
        id: UUID,
        algoVersion: String,
        picks: List<Pick>,
    ): Boolean =
        database
            .update(QUICK_MATCH)
            .set(QUICK_MATCH.STATUS, MatchStatus.REFINED.name)
            .set(QUICK_MATCH.REFINED_VERSION, algoVersion)
            .set(QUICK_MATCH.REFINED_PICKS, JSONB.jsonb(json.writeValueAsString(picks)))
            .where(isUnrefined(id))
            .execute() > 0

    /** Leaves the match as it is, for good. */
    fun skip(id: UUID) {
        database
            .update(QUICK_MATCH)
            .set(QUICK_MATCH.STATUS, MatchStatus.SKIPPED.name)
            .where(isUnrefined(id))
            .execute()
    }

    /** Stops a second early, so that nobody who has seen SKIPPED finds other picks later. */
    private fun isUnrefined(id: UUID) =
        QUICK_MATCH.ID
            .eq(id)
            .and(QUICK_MATCH.STATUS.eq(MatchStatus.REFINING.name))
            .and(QUICK_MATCH.REFINE_UNTIL.gt(NOW.plus(DayToSecond.second("1"))))

    /** Deletes up to [most] matches whose session has ended, and returns how many. Leaves out those that another call deletes. */
    fun deleteEnded(most: Int): Int {
        val ended =
            database
                .select(QUICK_MATCH.ID)
                .from(QUICK_MATCH)
                .where(QUICK_MATCH.EXPIRES_AT.le(DSL.currentOffsetDateTime()))
                .limit(most)
                .forUpdate()
                .skipLocked()
        return database.deleteFrom(QUICK_MATCH).where(QUICK_MATCH.ID.`in`(ended)).execute()
    }

    private companion object {
        const val MOST_PER_SESSION = 20

        /** The app asks for 30 seconds. */
        val LONGEST_WAIT: DayToSecond = DayToSecond.second("25")

        /** The clock of the database, for everybody. Not the time when the transaction began. */
        val NOW: Field<OffsetDateTime> = DSL.field("clock_timestamp()", OffsetDateTime::class.java)
    }
}
