package dev.danya.tastebuds.core.platform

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
import kotlin.test.assertIs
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
            return block(RedisRequestBudget(StringRedisTemplate(connections), "test"))
        } finally {
            connections.destroy()
        }
    }

    private fun <T> withRedis(block: (RequestBudget) -> T): T =
        RedisTestcontainersConfiguration.redis.let { withRedis(it.host, it.getMappedPort(REDIS_PORT), block) }

    @Test
    fun `parallel requests together get no more than the limit, and get it again when the time is over`() =
        withRedis { budget ->
            val limits = mapOf(name to RequestLimit(3, Duration.ofSeconds(1)))

            fun granted() =
                Executors.newVirtualThreadPerTaskExecutor().use { threads ->
                    threads.invokeAll(List(12) { Callable { budget.take(1, limits) } }).count { it.get() == BudgetAnswer.Granted }
                }

            assertEquals(3, granted())
            val refused = assertIs<BudgetAnswer.Refused>(budget.take(1, limits))
            assertTrue(refused.wait in Duration.ofMillis(1)..Duration.ofSeconds(1), "$refused")
            Thread.sleep(refused.wait)
            assertEquals(BudgetAnswer.Granted, budget.take(1, limits))
        }

    @Test
    fun `requests are taken from all budgets or from none`(): Unit =
        withRedis { budget ->
            val (large, small) = RequestLimit(10, Duration.ofMinutes(1)) to RequestLimit(3, Duration.ofMinutes(1))
            assertEquals(BudgetAnswer.Granted, budget.take(3, mapOf("$name-large" to large, "$name-small" to small)))

            repeat(5) {
                val refused = assertIs<BudgetAnswer.Refused>(budget.take(3, mapOf("$name-large" to large, "$name-small" to small)))
                assertEquals("$name-small", refused.name)
            }

            assertEquals(BudgetAnswer.Granted, budget.take(7, mapOf("$name-large" to large)))
            assertIs<BudgetAnswer.Refused>(budget.take(1, mapOf("$name-large" to large)))
        }

    @Test
    fun `without Redis nobody gets anything`() {
        val answer = withRedis("localhost", port = 1) { it.take(1, mapOf(name to RequestLimit(10, Duration.ofMinutes(1)))) }

        assertEquals(BudgetAnswer.Unavailable, answer)
    }
}
