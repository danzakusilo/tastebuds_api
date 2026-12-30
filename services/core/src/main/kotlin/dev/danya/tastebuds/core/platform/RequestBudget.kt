package dev.danya.tastebuds.core.platform

import org.springframework.dao.DataAccessException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import java.time.Duration

/** At most [requests] in any period of the length [window]. */
internal data class RequestLimit(
    val requests: Int,
    val window: Duration,
) {
    operator fun times(clients: Int) = copy(requests = requests * clients)
}

internal sealed interface BudgetAnswer {
    data object Granted : BudgetAnswer

    /** The budget called [name] has too few left. It has enough again after [wait], if nobody else takes them. */
    data class Refused(
        val name: String,
        val wait: Duration,
    ) : BudgetAnswer

    /** Nobody can count now. Whatever costs others or us something doesn't happen then. */
    data object Unavailable : BudgetAnswer
}

/** Counts requests that cost somebody something, together for all instances. */
internal fun interface RequestBudget {
    /** Takes [requests] from each of the budgets in [limits], or from none of them. Then the first one with too few left refuses. */
    fun take(
        requests: Int,
        limits: Map<String, RequestLimit>,
    ): BudgetAnswer
}

internal class RedisRequestBudget(
    private val redis: StringRedisTemplate,
    /** Keeps the budgets of one module apart from those of another. */
    private val module: String,
) : RequestBudget {
    override fun take(
        requests: Int,
        limits: Map<String, RequestLimit>,
    ): BudgetAnswer {
        val names = limits.keys.toList()
        val arguments = listOf(requests) + limits.values.flatMap { listOf(it.requests, it.window.toMillis()) }
        return try {
            val (refusedBy, wait) = redis.execute(TAKE, names.map { "$module:budget:$it" }, *arguments.map(Any::toString).toTypedArray())
            if (refusedBy == 0L) BudgetAnswer.Granted else BudgetAnswer.Refused(names[refusedBy.toInt() - 1], Duration.ofMillis(wait))
        } catch (_: DataAccessException) {
            BudgetAnswer.Unavailable
        }
    }

    private companion object {
        @Suppress("UNCHECKED_CAST")
        val LIST_OF_LONGS = List::class.java as Class<List<Long>>

        /**
         * Keeps the time of each request, in microseconds, for as long as it counts. Returns the position of the budget that
         * has too few left, or 0, and the milliseconds until it has enough again.
         */
        val TAKE =
            DefaultRedisScript(
                """
                local time = redis.call('TIME')
                local now = time[1] * 1000000 + time[2]
                local requests = tonumber(ARGV[1])
                for i, key in ipairs(KEYS) do
                    local window = ARGV[2 * i + 1] * 1000
                    redis.call('ZREMRANGEBYSCORE', key, '-inf', now - window)
                    local tooMany = redis.call('ZCARD', key) + requests - ARGV[2 * i]
                    if tooMany > 0 then
                        local last = redis.call('ZRANGE', key, tooMany - 1, tooMany - 1, 'WITHSCORES')
                        return { i, math.ceil((last[2] + window - now) / 1000) }
                    end
                end
                for i, key in ipairs(KEYS) do
                    for n = 1, requests do
                        redis.call('ZADD', key, now, time[1] .. ':' .. time[2] .. ':' .. n)
                    end
                    redis.call('PEXPIRE', key, ARGV[2 * i + 1])
                end
                return { 0, 0 }
                """.trimIndent(),
                LIST_OF_LONGS,
            )
    }
}
