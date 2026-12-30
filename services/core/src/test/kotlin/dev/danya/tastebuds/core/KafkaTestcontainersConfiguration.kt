package dev.danya.tastebuds.core

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.test.context.DynamicPropertyRegistrar
import org.testcontainers.kafka.KafkaContainer

/** Kafka for tests of messages and `bootTestRun`. One container per JVM, like the Redis of [RedisTestcontainersConfiguration]. */
@TestConfiguration(proxyBeanMethods = false)
class KafkaTestcontainersConfiguration {
    @Bean
    fun kafkaProperties(): DynamicPropertyRegistrar =
        DynamicPropertyRegistrar { registry -> registry.add("spring.kafka.bootstrap-servers") { kafka.bootstrapServers } }

    companion object {
        val kafka: KafkaContainer by lazy { KafkaContainer("apache/kafka-native:4.4.0").apply { start() } }
    }
}
