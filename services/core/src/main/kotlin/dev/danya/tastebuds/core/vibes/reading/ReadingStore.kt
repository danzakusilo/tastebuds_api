package dev.danya.tastebuds.core.vibes.reading

import dev.danya.tastebuds.core.takes.Tastes
import dev.danya.tastebuds.core.vibes.NoteFeel
import dev.danya.tastebuds.core.vibes.db.Tables.NOTE_READING
import dev.danya.tastebuds.core.vibes.db.Tables.TAKE_READING
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.jooq.impl.DSL.any
import org.jooq.impl.DSL.currentOffsetDateTime
import org.jooq.impl.DSL.excluded
import org.jooq.types.DayToSecond
import org.springframework.stereotype.Component
import java.util.UUID

/** Who has to read a text now. */
internal enum class Claim {
    /** We do, and nobody else will. */
    OURS,

    /** Somebody has read it or is reading it. */
    TAKEN,

    /** Nobody, because the text has been deleted or replaced. */
    TEXT_IS_GONE,
}

/** What was understood of a text. [feel] is null when nothing could be. */
internal class StoredReading(
    val isDone: Boolean,
    val feel: NoteFeel?,
)

/** Keeps what the model has understood for as long as a take has the text. The database deletes it with the last one (V9). */
@Component
internal class ReadingStore(
    private val database: DSLContext,
    private val tastes: Tastes,
) {
    /** How many of [takes] have a finished reading from [rubric]. */
    fun countRead(
        takes: Collection<UUID>,
        rubric: String,
    ): Int =
        database.fetchCount(
            DSL
                .selectDistinct(TAKE_READING.TAKE_ID)
                .from(TAKE_READING)
                .join(NOTE_READING)
                .on(NOTE_READING.NOTE_HASH.eq(TAKE_READING.NOTE_HASH))
                .where(TAKE_READING.TAKE_ID.eq(any(*takes.toTypedArray())))
                .and(NOTE_READING.RUBRIC.eq(rubric))
                .and(NOTE_READING.IS_DONE),
        )

    /**
     * Decides who reads [text], whose [hash] this is, and remembers that [take] has it. Whoever deletes or replaces the text at the
     * same moment comes before this or after it, and then finds what is stored here.
     */
    fun claim(
        hash: ByteArray,
        take: UUID,
        text: String,
        rubric: String,
        call: UUID,
    ): Claim =
        database.transactionResult { transaction ->
            if (!tastes.holdText(take, text)) return@transactionResult Claim.TEXT_IS_GONE
            val database = transaction.dsl()
            val isOurs =
                database
                    .insertInto(NOTE_READING)
                    .set(NOTE_READING.NOTE_HASH, hash)
                    .set(NOTE_READING.RUBRIC, rubric)
                    .set(NOTE_READING.CALL_ID, call)
                    .set(NOTE_READING.STARTED_AT, currentOffsetDateTime())
                    .set(NOTE_READING.IS_DONE, false)
                    .onConflict(NOTE_READING.NOTE_HASH)
                    .doUpdate()
                    .set(NOTE_READING.CALL_ID, excluded(NOTE_READING.CALL_ID))
                    .set(NOTE_READING.STARTED_AT, excluded(NOTE_READING.STARTED_AT))
                    .where(NOTE_READING.IS_DONE.isFalse)
                    .and(NOTE_READING.STARTED_AT.lt(currentOffsetDateTime().minus(ABANDONED)))
                    .execute() > 0
            database
                .insertInto(TAKE_READING)
                .set(TAKE_READING.TAKE_ID, take)
                .set(TAKE_READING.NOTE_HASH, hash)
                .onConflictDoNothing()
                .execute()
            if (isOurs) Claim.OURS else Claim.TAKEN
        }

    fun find(hash: ByteArray): StoredReading? =
        database.selectFrom(NOTE_READING).where(NOTE_READING.NOTE_HASH.eq(hash)).fetchOne { row ->
            val feel = row.feel?.let { NoteFeel(it.toFloatArray(), row.sureness.toFloatArray()) }
            StoredReading(row.isDone, feel)
        }

    /** Says whether anybody still has the text. If not, nothing is stored and [feel] must not be used either. */
    fun save(
        hash: ByteArray,
        call: UUID,
        feel: NoteFeel?,
    ): Boolean =
        database
            .update(NOTE_READING)
            .set(NOTE_READING.IS_DONE, true)
            .set(NOTE_READING.FEEL, feel?.values?.toTypedArray())
            .set(NOTE_READING.SURENESS, feel?.sureness?.toTypedArray())
            .where(isOf(hash, call))
            .execute() > 0

    /** Lets somebody else read it later. */
    fun giveUp(
        hash: ByteArray,
        call: UUID,
    ) {
        database.deleteFrom(NOTE_READING).where(isOf(hash, call)).execute()
    }

    private fun isOf(
        hash: ByteArray,
        call: UUID,
    ) = NOTE_READING.NOTE_HASH.eq(hash).and(NOTE_READING.CALL_ID.eq(call))

    private companion object {
        /**
         * After this long the worker that wanted to read the text must be gone. Longer than any match waits, so that a message that is
         * delivered again never makes a second call for the same match.
         */
        val ABANDONED: DayToSecond = DayToSecond.minute("1")
    }
}
