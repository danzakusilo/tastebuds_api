package dev.danya.tastebuds.core.vibes.reading

import dev.danya.tastebuds.core.vibes.db.Tables.LLM_CALL
import dev.danya.tastebuds.core.vibes.db.Tables.LLM_MONTH
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

internal enum class Reservation { GRANTED, PAUSED, OVER_LIMIT }

/** What every call to the model has cost, and the limits for all of them together. Prices are in billionths of a dollar. */
@Component
internal class CallLedger(
    private val database: DSLContext,
    properties: ReadingProperties,
) {
    private val perMonth = properties.dollarsPerMonth.movePointRight(DOLLAR_DIGITS).toLong()
    private val perDay = properties.dollarsPerDay.movePointRight(DOLLAR_DIGITS).toLong()

    /** Whether a call for [price] could be made now. Nothing is set aside. */
    fun hasRoomFor(price: Long): Boolean {
        val today = OffsetDateTime.now(ZoneOffset.UTC).toLocalDate()
        val spent = database.fetchOne(LLM_MONTH, LLM_MONTH.MONTH.eq(today.withDayOfMonth(1)))
        val spentToday = spent?.takeIf { it.day >= today }?.costOfDay ?: 0
        return (spent?.cost ?: 0) + price <= perMonth && spentToday + price <= perDay && !isPaused(database)
    }

    private fun isPaused(database: DSLContext) =
        database.fetchExists(LLM_CALL, LLM_CALL.PAUSED_UNTIL.gt(OffsetDateTime.now(ZoneOffset.UTC)))

    /**
     * Sets [highestPrice] aside for [call], which nobody may make without this. The month has one row, and adding to it is one
     * statement with the limits in it. So parallel workers go through it one after the other, and together never get more than that.
     */
    fun reserve(
        call: UUID,
        model: String,
        highestPrice: Long,
    ): Reservation =
        database.transactionResult { transaction ->
            val database = transaction.dsl()
            if (isPaused(database)) return@transactionResult Reservation.PAUSED
            val now = OffsetDateTime.now(ZoneOffset.UTC)
            val month = now.toLocalDate().withDayOfMonth(1)
            val day = add(database, month, now.toLocalDate(), highestPrice) ?: return@transactionResult Reservation.OVER_LIMIT
            database
                .insertInto(LLM_CALL)
                .set(LLM_CALL.ID, call)
                .set(LLM_CALL.MONTH, month)
                .set(LLM_CALL.DAY, day)
                .set(LLM_CALL.CALLED_AT, now)
                .set(LLM_CALL.MODEL, model)
                .set(LLM_CALL.OUTCOME, CallOutcome.UNFINISHED.name)
                .set(LLM_CALL.COST, highestPrice)
                .execute()
            Reservation.GRANTED
        }

    /**
     * Returns the day that the price counts for, or null when there is no room. The day never goes back, so a worker whose clock is
     * late at midnight adds to the new day, and doesn't start the old one again.
     */
    private fun add(
        database: DSLContext,
        month: LocalDate,
        today: LocalDate,
        price: Long,
    ): LocalDate? {
        if (price > minOf(perMonth, perDay)) return null
        val costOfMonth = LLM_MONTH.COST.plus(price)
        val costOfDay = DSL.`when`(LLM_MONTH.DAY.lt(today), price).otherwise(LLM_MONTH.COST_OF_DAY.plus(price))
        return database
            .insertInto(LLM_MONTH)
            .set(LLM_MONTH.MONTH, month)
            .set(LLM_MONTH.COST, price)
            .set(LLM_MONTH.DAY, today)
            .set(LLM_MONTH.COST_OF_DAY, price)
            .onConflict(LLM_MONTH.MONTH)
            .doUpdate()
            .set(LLM_MONTH.COST, costOfMonth)
            .set(LLM_MONTH.DAY, DSL.greatest(LLM_MONTH.DAY, DSL.value(today)))
            .set(LLM_MONTH.COST_OF_DAY, costOfDay)
            .where(costOfMonth.le(perMonth))
            .and(costOfDay.le(perDay))
            .returning(LLM_MONTH.DAY)
            .fetchOne()
            ?.day
    }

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
            val change = price - row.cost
            val costOfDay = LLM_MONTH.COST_OF_DAY
            database
                .update(LLM_MONTH)
                .set(LLM_MONTH.COST, LLM_MONTH.COST.plus(change))
                .set(costOfDay, DSL.`when`(LLM_MONTH.DAY.eq(row.day), costOfDay.plus(change)).otherwise(costOfDay))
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
