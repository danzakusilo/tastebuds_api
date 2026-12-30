package dev.danya.tastebuds.core.catalog.sources

import dev.danya.tastebuds.core.RedisTestcontainersConfiguration
import dev.danya.tastebuds.core.RedisTestcontainersConfiguration.Companion.REDIS_PORT
import org.junit.jupiter.api.Test
import org.springframework.data.redis.connection.RedisStandaloneConfiguration
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory
import org.springframework.data.redis.core.StringRedisTemplate
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MusicBrainzTurnTest {
    private fun <T> withRedis(
        host: String,
        port: Int,
        block: (StringRedisTemplate) -> T,
    ): T {
        val connections = LettuceConnectionFactory(RedisStandaloneConfiguration(host, port)).apply { afterPropertiesSet() }
        try {
            return block(StringRedisTemplate(connections))
        } finally {
            connections.destroy()
        }
    }

    @Test
    fun `all instances together get one turn a second`() {
        val container = RedisTestcontainersConfiguration.redis
        withRedis(container.host, container.getMappedPort(REDIS_PORT)) { redis ->
            val instances = List(8) { MusicBrainzTurn(redis) }

            fun turns() =
                Executors.newVirtualThreadPerTaskExecutor().use { threads ->
                    threads.invokeAll(instances.map { Callable { it() } }).count { it.get() }
                }
            // Another test may have taken the turn of this second.
            Thread.sleep(1_200)

            assertEquals(1, turns())
            assertEquals(0, turns())
            Thread.sleep(1_200)
            assertTrue(instances.last()())
        }
    }

    @Test
    fun `without Redis nobody gets a turn`() {
        assertFalse(withRedis("localhost", port = 1) { MusicBrainzTurn(it)() })
    }
}
