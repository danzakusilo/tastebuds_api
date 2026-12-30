package dev.danya.tastebuds.core.matching

import dev.danya.tastebuds.core.platform.ConditionalOnRole
import dev.danya.tastebuds.core.platform.DEAD_LETTERS
import dev.danya.tastebuds.core.platform.Role
import dev.danya.tastebuds.core.platform.WorkerJobs
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.springframework.context.annotation.Bean
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.kafka.config.TopicBuilder
import org.springframework.kafka.core.KafkaAdmin.NewTopics
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

/** Gets [RefinementRequested] from Kafka. */
@Component
@ConditionalOnRole(Role.WORKER)
internal class RefinementListener(
    private val refinement: MatchRefinement,
    private val jobs: WorkerJobs,
    private val json: JsonMapper,
) {
    @KafkaListener(id = "refine-matches", topics = [RefinementRequested.TOPIC])
    fun refine(message: ConsumerRecord<String, ByteArray>) =
        jobs.handle(message) {
            val id = json.readTree(message.value()).path("matchId").stringValue("")
            refinement.refine(UUID.fromString(id))
        }

    @Bean
    fun refinementTopics() =
        NewTopics(
            TopicBuilder
                .name(RefinementRequested.TOPIC)
                .partitions(PARTITIONS)
                .build(),
            TopicBuilder.name(RefinementRequested.TOPIC + DEAD_LETTERS).partitions(1).build(),
        )

    private companion object {
        /** So many matches can be refined at once, by all workers together. */
        const val PARTITIONS = 4
    }
}
