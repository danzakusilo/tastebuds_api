package dev.danya.tastebuds.core.vibes.reading

import dev.danya.tastebuds.core.vibes.db.Tables.LLM_CALL
import dev.danya.tastebuds.core.vibes.db.Tables.LLM_MONTH
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.jooq.impl.DSL.excluded
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

internal enum class Reservation { GRANTED, PAUSED, OVER_LIMIT }

/** What every call to the model has cost, and the limit for all of them. Prices are in billionths of a dollar. */
@Component
internal class CallLedger(
    private val database: DSLContext,
    properties: ReadingProperties,
) {
    private val limit = properties.dollarsPerMonth.movePointRight(DOLLAR_DIGITS).toLong()

    /**
     * Sets [highestPrice] aside for [call], which nobody may make without this. The month has one row, and adding to it is one
     * statement with the limit in it. So parallel workers go through it one after the other, and together never get more than the limit.
     */
    fun reserve(
        call: UUID,
        model: String,
        highestPrice: Long,
    ): Reservation =
        database.transactionResult { transaction ->
            val database = transaction.dsl()
            val now = OffsetDateTime.now(ZoneOffset.UTC)
            val month = now.toLocalDate().withDayOfMonth(1)
            when {
                database.fetchExists(LLM_CALL, LLM_CALL.PAUSED_UNTIL.gt(now)) -> Reservation.PAUSED
                highestPrice > limit || !add(database, month, highestPrice) -> Reservation.OVER_LIMIT
                else -> {
                    database
                        .insertInto(LLM_CALL)
                        .set(LLM_CALL.ID, call)
                        .set(LLM_CALL.MONTH, month)
                        .set(LLM_CALL.CALLED_AT, now)
                        .set(LLM_CALL.MODEL, model)
                        .set(LLM_CALL.OUTCOME, CallOutcome.UNFINISHED.name)
                        .set(LLM_CALL.COST, highestPrice)
                        .execute()
                    Reservation.GRANTED
                }
            }
        }

    private fun add(
        database: DSLContext,
        month: LocalDate,
        price: Long,
    ): Boolean =
        database
            .insertInto(LLM_MONTH)
            .set(LLM_MONTH.MONTH, month)
            .set(LLM_MONTH.COST, price)
            .onConflict(LLM_MONTH.MONTH)
            .doUpdate()
            .set(LLM_MONTH.COST, LLM_MONTH.COST.plus(excluded(LLM_MONTH.COST)))
            .where(LLM_MONTH.COST.plus(excluded(LLM_MONTH.COST)).le(limit))
            .execute() > 0

    /**
     * Replaces the highest price of [call] by its real [cost], or leaves it when that is null because nobody knows it. Returns what
     * the month has cost so far.
     */
    fun settle(
        call: UUID,
        result: CallResult,
        cost: Long?,
    ): Long =
        database.transactionResult { transaction ->
            val database = transaction.dsl()
            val row =
                database
                    .selectFrom(LLM_CALL)
                    .where(LLM_CALL.ID.eq(call))
                    .forUpdate()
                    .fetchSingle()
            val price = cost ?: row.cost
            database
                .update(LLM_CALL)
                .set(LLM_CALL.OUTCOME, result.outcome.name)
                .set(LLM_CALL.COST, price)
                .set(LLM_CALL.TOKENS_IN, result.usage?.allInput?.toInt())
                .set(LLM_CALL.TOKENS_CACHED, result.usage?.cacheReads?.toInt())
                .set(LLM_CALL.TOKENS_OUT, result.usage?.output?.toInt())
                .where(LLM_CALL.ID.eq(call))
                .execute()
            pauseAfter(database, result)?.let {
                database
                    .update(LLM_CALL)
                    .set(LLM_CALL.PAUSED_UNTIL, OffsetDateTime.now(ZoneOffset.UTC).plus(it))
                    .where(LLM_CALL.ID.eq(call))
                    .execute()
            }
            database
                .update(LLM_MONTH)
                .set(LLM_MONTH.COST, LLM_MONTH.COST.plus(price - row.cost))
                .where(LLM_MONTH.MONTH.eq(row.month))
                .returning()
                .fetchSingle()
                .cost
        }

    /** What a text can cause is no reason for a pause. Otherwise one person could stop the reading for everybody. */
    private fun pauseAfter(
        database: DSLContext,
        result: CallResult,
    ): Duration? =
        when (result.outcome) {
            CallOutcome.REFUSED -> result.retryAfter ?: PAUSE
            CallOutcome.FAILED -> PAUSE.takeIf { onlyFailures(database) }
            else -> null
        }

    private fun onlyFailures(database: DSLContext): Boolean {
        val latest =
            database
                .select(LLM_CALL.OUTCOME)
                .from(LLM_CALL)
                .where(LLM_CALL.OUTCOME.ne(DSL.inline(CallOutcome.UNFINISHED.name)))
                .orderBy(LLM_CALL.CALLED_AT.desc())
                .limit(SERIES)
                .fetch(LLM_CALL.OUTCOME)
        return latest.size == SERIES && latest.all { it == CallOutcome.FAILED.name }
    }

    companion object {
        /** Digits of a dollar in billionths. */
        const val DOLLAR_DIGITS = 9
        private const val SERIES = 3
        private val PAUSE: Duration = Duration.ofMinutes(5)
    }
}
