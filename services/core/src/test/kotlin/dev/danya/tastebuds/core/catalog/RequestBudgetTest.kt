package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.RedisTestcontainersConfiguration
import dev.danya.tastebuds.core.RedisTestcontainersConfiguration.Companion.REDIS_PORT
import org.junit.jupiter.api.Test
import org.springframework.data.redis.connection.RedisStandaloneConfiguration
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RequestBudgetTest {
    private val name = UUID.randomUUID().toString()

    private fun <T> withRedis(
        host: String,
        port: Int,
        block: (RequestBudget) -> T,
    ): T {
        val connections = LettuceConnectionFactory(RedisStandaloneConfiguration(host, port)).apply { afterPropertiesSet() }
        try {
            return block(RedisRequestBudget(StringRedisTemplate(connections)))
        } finally {
            connections.destroy()
        }
    }

    private fun <T> withRedis(block: (RequestBudget) -> T): T =
        RedisTestcontainersConfiguration.redis.let { withRedis(it.host, it.getMappedPort(REDIS_PORT), block) }

    @Test
    fun `parallel requests together get no more than the limit, and get it again when the time is over`() =
        withRedis { budget ->
            val limit = RequestLimit(3, Duration.ofSeconds(1))

            fun granted() =
                Executors.newVirtualThreadPerTaskExecutor().use { threads ->
                    threads.invokeAll(List(12) { Callable { budget.take(name, 1, limit) } }).count { it.get() }
                }

            assertEquals(3, granted())
            assertEquals(0, granted())
            Thread.sleep(1_100)
            assertEquals(3, granted())
        }

    @Test
    fun `several requests are taken together or not at all, and other budgets are not touched`() =
        withRedis { budget ->
            val limit = RequestLimit(10, Duration.ofMinutes(1))

            assertEquals(listOf(true, true, true, false), List(4) { budget.take(name, 3, limit) })
            assertTrue(budget.take(name, 1, limit))
            assertTrue(budget.take("$name-other", 3, limit))
        }

    @Test
    fun `without Redis nobody gets anything`() {
        assertFalse(withRedis("localhost", port = 1) { it.take(name, 1, RequestLimit(10, Duration.ofMinutes(1))) })
    }
}
