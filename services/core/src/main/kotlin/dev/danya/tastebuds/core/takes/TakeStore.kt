package dev.danya.tastebuds.core.takes

import dev.danya.tastebuds.core.platform.AnonSessionPrincipal
import dev.danya.tastebuds.core.takes.db.Tables.TAKE
import dev.danya.tastebuds.core.takes.db.tables.records.TakeRecord
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.TableField
import org.jooq.impl.DSL
import org.jooq.impl.DSL.excluded
import org.springframework.stereotype.Component
import java.time.ZoneOffset
import java.util.UUID
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlin.uuid.toJavaUuid

@Component
internal class TakeStore(
    private val database: DSLContext,
) {
    fun find(
        owner: AnonSessionPrincipal,
        mediaId: UUID,
    ): Take? = database.selectFrom(TAKE).where(isOf(owner, mediaId)).fetchOne(::toTake)

    fun count(owner: AnonSessionPrincipal): Int = database.fetchCount(TAKE, TAKE.OWNER_ID.eq(owner.sessionId))

    /**
     * Saves [take] in place of the one that [owner] has on this work, and returns what is stored now. That is the stored
     * take, unchanged, when the last request that saved it had the same [idempotencyKey].
     */
    @OptIn(ExperimentalUuidApi::class)
    fun save(
        owner: AnonSessionPrincipal,
        mediaId: UUID,
        take: Take,
        idempotencyKey: String?,
    ): Take =
        // One statement, so that requests at the same moment can't get between a check of the key and the change.
        database
            .insertInto(TAKE)
            .set(TAKE.ID, Uuid.generateV7().toJavaUuid())
            .set(TAKE.OWNER_ID, owner.sessionId)
            .set(TAKE.MEDIA_ID, mediaId)
            .set(TAKE.RATING, take.rating)
            .set(TAKE.TEXT, take.text)
            .set(TAKE.SPOILER, take.spoiler)
            .set(TAKE.LOGGED_ON, take.loggedOn)
            .set(TAKE.IDEMPOTENCY_KEY, idempotencyKey)
            .set(TAKE.EXPIRES_AT, owner.expiresAt.atOffset(ZoneOffset.UTC))
            .onConflict(TAKE.OWNER_ID, TAKE.MEDIA_ID)
            .doUpdate()
            .set(TAKE.RATING, newUnlessRepeated(TAKE.RATING))
            .set(TAKE.TEXT, newUnlessRepeated(TAKE.TEXT))
            .set(TAKE.SPOILER, newUnlessRepeated(TAKE.SPOILER))
            .set(TAKE.LOGGED_ON, newUnlessRepeated(TAKE.LOGGED_ON))
            .set(TAKE.IDEMPOTENCY_KEY, excluded(TAKE.IDEMPOTENCY_KEY))
            .returning()
            .fetchSingle(::toTake)

    /** Without a key, the comparison is null and the new value counts. */
    private fun <T> newUnlessRepeated(field: TableField<TakeRecord, T>): Field<T> =
        DSL.`when`(TAKE.IDEMPOTENCY_KEY.eq(excluded(TAKE.IDEMPOTENCY_KEY)), field).otherwise(excluded(field))

    /** Says whether there was one. */
    fun delete(
        owner: AnonSessionPrincipal,
        mediaId: UUID,
    ): Boolean = database.deleteFrom(TAKE).where(isOf(owner, mediaId)).execute() > 0

    /** Deletes up to [most] takes whose session has ended, and returns how many. Leaves out those that another call deletes. */
    fun deleteEnded(most: Int): Int {
        val ended =
            database
                .select(TAKE.ID)
                .from(TAKE)
                .where(TAKE.EXPIRES_AT.le(DSL.currentOffsetDateTime()))
                .limit(most)
                .forUpdate()
                .skipLocked()
        return database.deleteFrom(TAKE).where(TAKE.ID.`in`(ended)).execute()
    }

    private fun isOf(
        owner: AnonSessionPrincipal,
        mediaId: UUID,
    ) = TAKE.OWNER_ID.eq(owner.sessionId).and(TAKE.MEDIA_ID.eq(mediaId))

    private fun toTake(row: TakeRecord) = Take(row.rating, row.text, row.spoiler, row.loggedOn)
}
