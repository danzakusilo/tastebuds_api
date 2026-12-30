package dev.danya.tastebuds.core.matching

import dev.danya.tastebuds.core.matching.db.Tables.QUICK_MATCH
import dev.danya.tastebuds.core.matching.db.tables.records.QuickMatchRecord
import dev.danya.tastebuds.core.platform.AnonSessionPrincipal
import org.jooq.DSLContext
import org.jooq.JSONB
import org.jooq.impl.DSL
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.readValue
import java.time.ZoneOffset
import java.util.UUID
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlin.uuid.toJavaUuid

/** What a client can still expect of a match. REFINING and REFINED (F01 §6) come with the reading of texts. */
internal enum class MatchStatus {
    /** These are the final picks. */
    QUICK,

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

@Component
internal class QuickMatchStore(
    private val database: DSLContext,
    private val json: JsonMapper,
) {
    /** Saves a new match of [owner] and forgets the oldest ones when there are many. */
    @OptIn(ExperimentalUuidApi::class)
    fun save(
        owner: AnonSessionPrincipal,
        status: MatchStatus,
        fallback: Boolean,
        algoVersion: String,
        picks: List<Pick>,
    ): QuickMatch {
        // The ids are in the order of time.
        val id = Uuid.generateV7().toJavaUuid()
        database
            .insertInto(QUICK_MATCH)
            .set(QUICK_MATCH.ID, id)
            .set(QUICK_MATCH.OWNER_ID, owner.sessionId)
            .set(QUICK_MATCH.STATUS, status.name)
            .set(QUICK_MATCH.FALLBACK, fallback)
            .set(QUICK_MATCH.ALGO_VERSION, algoVersion)
            .set(QUICK_MATCH.PICKS, JSONB.jsonb(json.writeValueAsString(picks)))
            .set(QUICK_MATCH.EXPIRES_AT, owner.expiresAt.atOffset(ZoneOffset.UTC))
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
            .selectFrom(QUICK_MATCH)
            .where(QUICK_MATCH.ID.eq(id))
            .and(QUICK_MATCH.OWNER_ID.eq(owner.sessionId))
            .fetchOne(::toMatch)

    private fun toMatch(row: QuickMatchRecord) =
        QuickMatch(row.id, row.algoVersion, MatchStatus.valueOf(row.status), row.fallback, json.readValue(row.picks.data()))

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
    }
}
