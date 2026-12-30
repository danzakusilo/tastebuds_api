package dev.danya.tastebuds.core.catalog

import org.springframework.dao.DataAccessException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import java.time.Duration

/** At most [requests] in any period of the length [window]. */
internal data class RequestLimit(
    val requests: Int,
    val window: Duration,
)

/** Counts requests to the sources, together for all instances. */
internal fun interface RequestBudget {
    /** Takes [requests] at once from the budget called [name], or none of them when [limit] leaves too few. */
    fun take(
        name: String,
        requests: Int,
        limit: RequestLimit,
    ): Boolean
}

/** Without Redis nobody gets anything: a search can do without the sources, and their limits are not ours to break. */
internal class RedisRequestBudget(
    private val redis: StringRedisTemplate,
) : RequestBudget {
    override fun take(
        name: String,
        requests: Int,
        limit: RequestLimit,
    ): Boolean =
        try {
            val key = listOf("catalog:budget:$name")
            redis.execute(TAKE, key, "$requests", "${limit.requests}", "${limit.window.toMillis()}") == 1L
        } catch (_: DataAccessException) {
            false
        }

    private companion object {
        /** Keeps the time of each request, in microseconds, for as long as it counts. */
        val TAKE =
            DefaultRedisScript(
                """
                local time = redis.call('TIME')
                local now = time[1] * 1000000 + time[2]
                redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', now - ARGV[3] * 1000)
                if redis.call('ZCARD', KEYS[1]) + ARGV[1] > tonumber(ARGV[2]) then return 0 end
                for i = 1, ARGV[1] do
                    redis.call('ZADD', KEYS[1], now, time[1] .. ':' .. time[2] .. ':' .. i)
                end
                redis.call('PEXPIRE', KEYS[1], ARGV[3])
                return 1
                """.trimIndent(),
                Long::class.javaObjectType,
            )
    }
}
