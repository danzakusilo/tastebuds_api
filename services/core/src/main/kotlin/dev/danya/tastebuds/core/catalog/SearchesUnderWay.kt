package dev.danya.tastebuds.core.catalog

import org.springframework.dao.DataAccessException
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Duration
import java.util.UUID

/**
 * Which searches are asking the sources right now, in all instances, so that the same search doesn't ask them twice. A
 * search is remembered for a few seconds more when it is over, because the app comes back for what was late. A source that
 * failed isn't asked again then.
 */
internal interface SearchesUnderWay {
    /** False when the same search is under way, or was a moment ago. */
    fun begin(search: UUID): Boolean

    fun isRunning(search: UUID): Boolean

    fun end(search: UUID)

    /** The next search of this kind may ask the sources at once. */
    fun forget(search: UUID)
}

internal class RedisSearchesUnderWay(
    private val redis: StringRedisTemplate,
) : SearchesUnderWay {
    /** True without Redis. The budgets need it too, so no source is asked then. */
    override fun begin(search: UUID) = orWithoutRedis(true) { redis.opsForValue().setIfAbsent(key(search), RUNNING, LONGEST_RUN) == true }

    override fun isRunning(search: UUID) = orWithoutRedis(false) { redis.opsForValue().get(key(search)) == RUNNING }

    override fun end(search: UUID) = orWithoutRedis(Unit) { redis.opsForValue().set(key(search), OVER, REMEMBERED) }

    override fun forget(search: UUID) {
        orWithoutRedis(false) { redis.delete(key(search)) }
    }

    private fun key(search: UUID) = "catalog:search:$search"

    private fun <T> orWithoutRedis(
        otherwise: T,
        ask: () -> T,
    ): T =
        try {
            ask()
        } catch (_: DataAccessException) {
            otherwise
        }

    private companion object {
        const val RUNNING = "running"
        const val OVER = "over"

        /** Only matters when an instance stops in the middle of a search. */
        val LONGEST_RUN: Duration = Duration.ofSeconds(40)

        /** The app comes back 2 and 5 seconds after an answer. */
        val REMEMBERED: Duration = Duration.ofSeconds(10)
    }
}
