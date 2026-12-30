package dev.danya.tastebuds.core.platform

import org.apache.kafka.common.TopicPartition
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.kafka.config.KafkaListenerEndpointRegistry
import org.springframework.kafka.core.KafkaAdmin
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer.HeaderNames.HeadersToAdd
import org.springframework.kafka.listener.DefaultErrorHandler
import org.springframework.modulith.events.FailedEventPublications
import org.springframework.modulith.events.ResubmissionOptions
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.util.backoff.FixedBackOff
import tools.jackson.core.JacksonException
import java.time.Duration
import java.util.concurrent.TimeUnit

/** Added to the name of a topic, this is the topic for its messages that nobody could work on. */
const val DEAD_LETTERS = ".dlq"

@Configuration(proxyBeanMethods = false)
@ConditionalOnRole(Role.WORKER)
internal class KafkaConfiguration {
    /** Tries a message three times and then puts it aside, so that the ones behind it don't wait for ever. */
    @Bean
    fun messageErrorHandler(kafka: KafkaTemplate<*, *>): DefaultErrorHandler {
        val putAside = DeadLetterPublishingRecoverer(kafka) { message, _ -> TopicPartition(message.topic() + DEAD_LETTERS, 0) }
        // The class of the exception says enough. Its message can quote what it was about.
        putAside.excludeHeader(HeadersToAdd.EX_MSG, HeadersToAdd.EX_STACKTRACE)
        return DefaultErrorHandler(putAside, FixedBackOff(PAUSE_MS, REPEATS)).apply {
            addNotRetryableExceptions(JacksonException::class.java, IllegalArgumentException::class.java)
        }
    }

    private companion object {
        const val PAUSE_MS = 1_000L
        const val REPEATS = 2L
    }
}

/**
 * Creates the topics and then starts the listeners, as soon as Kafka is there. Spring would try both only once, and without an
 * address for the name of Kafka the whole worker wouldn't start. But it has work that doesn't need Kafka, such as deleting takes.
 */
@Component
@ConditionalOnRole(Role.WORKER)
@ConditionalOnBooleanProperty("spring.modulith.events.externalization.enabled", matchIfMissing = true)
internal class KafkaStart(
    private val admin: KafkaAdmin,
    private val listeners: KafkaListenerEndpointRegistry,
) {
    @Volatile
    private var isDone = false

    @Scheduled(fixedDelay = 10, timeUnit = TimeUnit.SECONDS)
    fun start() {
        if (isDone || !admin.initialize()) return
        listeners.start()
        isDone = true
    }
}

/** Sends the events again that Kafka didn't take, for example because it was down. */
@Component
@ConditionalOnRole(Role.WORKER)
internal class UnsentEventsJob(
    private val events: FailedEventPublications,
) {
    @Scheduled(fixedDelay = 5, timeUnit = TimeUnit.SECONDS)
    fun sendAgain() = events.resubmit(OPTIONS)

    private companion object {
        /** While Kafka is down, only a few wait for it at a time. */
        const val MOST_AT_ONCE = 100
        val OPTIONS: ResubmissionOptions =
            ResubmissionOptions
                .defaults()
                .withMaxInFlight(MOST_AT_ONCE)
                .withBatchSize(MOST_AT_ONCE)
                .withMinAge(Duration.ofSeconds(1))
    }
}
