package dev.danya.tastebuds.core.platform

import dev.danya.tastebuds.core.KafkaTestcontainersConfiguration
import dev.danya.tastebuds.core.TestcontainersConfiguration
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.kafka.config.KafkaListenerEndpointRegistry
import org.springframework.kafka.core.ConsumerFactory
import org.springframework.kafka.core.KafkaAdmin
import org.springframework.kafka.core.KafkaResourceFactory
import org.springframework.test.context.ActiveProfiles
import java.time.Duration
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@SpringBootTest(
    properties = [
        "tastebuds.role=worker",
        "spring.modulith.events.externalization.enabled=true",
        "spring.kafka.bootstrap-servers=kafka.invalid:9092",
        "spring.kafka.admin.operation-timeout=2s",
    ],
)
@ActiveProfiles("test")
@Import(TestcontainersConfiguration::class)
internal class KafkaStartTest(
    @Autowired private val listeners: KafkaListenerEndpointRegistry,
    @Autowired private val admin: KafkaAdmin,
    @Autowired private val consumers: ConsumerFactory<*, *>,
) {
    /** Whoever deletes the takes of ended sessions is this worker. */
    @Test
    fun `a worker starts while nobody knows the address of Kafka, and listens as soon as somebody does`() {
        Thread.sleep(1_000)
        assertFalse(listeners.listenerContainers.any { it.isRunning })

        listOf(admin, consumers as KafkaResourceFactory).forEach {
            it.setBootstrapServersSupplier { KafkaTestcontainersConfiguration.kafka.bootstrapServers }
        }

        val end = System.nanoTime() + Duration.ofSeconds(30).toNanos()
        while (listeners.listenerContainers.any { it.assignedPartitions.isNullOrEmpty() } && System.nanoTime() < end) Thread.sleep(100)
        assertTrue(listeners.listenerContainers.all { !it.assignedPartitions.isNullOrEmpty() })
    }
}
