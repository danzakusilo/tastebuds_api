package dev.danya.tastebuds.core.takes

import dev.danya.tastebuds.core.TestcontainersConfiguration
import dev.danya.tastebuds.observability.WideEvent
import dev.danya.tastebuds.observability.WideEventSink
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.config.ScheduledTaskHolder
import org.springframework.test.context.ActiveProfiles
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertContains
import kotlin.test.assertEquals

/** Also the test that the service starts as a worker alone. */
@SpringBootTest(properties = ["tastebuds.role=worker"])
@ActiveProfiles("test")
@Import(TestcontainersConfiguration::class, EndedTakesJobTest.Events::class)
internal class EndedTakesJobTest(
    @Autowired private val job: EndedTakesJob,
    @Autowired private val schedule: ScheduledTaskHolder,
    @Autowired private val jdbc: JdbcClient,
) {
    @TestConfiguration(proxyBeanMethods = false)
    class Events {
        @Bean
        fun recordingSink() = WideEventSink { events += it }
    }

    private val item = jdbc.addMedia()

    private fun addTakes(
        count: Int,
        expires: String,
    ) {
        jdbc
            .sql(
                "insert into take (id, owner_id, media_id, text, spoiler, expires_at) " +
                    "select gen_random_uuid(), gen_random_uuid(), ?, 'text', false, now() + ?::interval from generate_series(1, ?)",
            ).params(item, expires, count)
            .update()
    }

    @Test
    fun `the job deletes all takes of ended sessions and no others`() {
        addTakes(2_500, expires = "-1 second")
        addTakes(3, expires = "1 hour")

        job.deleteEndedTakes()

        assertEquals(3, jdbc.sql("select count(*) from take").query(Int::class.java).single())
        val event = events.single().snapshot() - WideEvent.DURATION_MS
        val expected =
            mapOf(
                "work.kind" to "job",
                "job.name" to "delete_ended_takes",
                "app.role" to "worker",
                "takes.deleted" to 2_500L,
                "outcome" to "success",
            )
        assertEquals(expected, event)
        assertContains(schedule.scheduledTasks.map { it.toString() }, "${EndedTakesJob::class.java.name}.deleteEndedTakes")
    }

    companion object {
        private val events = CopyOnWriteArrayList<WideEvent>()
    }
}
