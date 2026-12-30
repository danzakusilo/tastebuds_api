package dev.danya.tastebuds.core.vibes

import dev.danya.tastebuds.core.TestcontainersConfiguration
import dev.danya.tastebuds.core.catalog.MediaKind
import dev.danya.tastebuds.core.takes.addMedia
import dev.danya.tastebuds.observability.WideEvent
import dev.danya.tastebuds.observability.WideEventSink
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.config.ScheduledTaskHolder
import org.springframework.test.context.ActiveProfiles
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@SpringBootTest(properties = ["tastebuds.role=worker"])
@ActiveProfiles("test")
@Import(TestcontainersConfiguration::class, VibesJobTest.Events::class)
internal class VibesJobTest(
    @Autowired private val job: VibesJob,
    @Autowired private val vibes: Vibes,
    @Autowired private val store: VibeStore,
    @Autowired private val schedule: ScheduledTaskHolder,
    @Autowired private val jdbc: JdbcClient,
) {
    @TestConfiguration(proxyBeanMethods = false)
    class Events {
        @Bean
        fun recordingSink() = WideEventSink { events += it }
    }

    private val horror = listOf("horror film")

    @BeforeEach
    fun clear() {
        listOf("media_entry", "media_mention", "media").forEach { jdbc.sql("delete from $it").update() }
        events.clear()
    }

    private fun vibeOf(id: UUID) = vibes.of(listOf(id)).singleOrNull()

    private fun computedNow(): Any? {
        events.clear()
        job.computeVibes()
        return events.singleOrNull()?.get("vibes.computed")
    }

    @Test
    fun `a new work gets its vibe, and again when its tags change`() {
        val id = jdbc.addMedia("Alien", MediaKind.FILM, horror, popularity = 70)
        assertNull(vibeOf(id))

        assertEquals(1L, computedNow())

        val vibe = assertNotNull(vibeOf(id))
        assertEquals(MediaKind.FILM to 70, vibe.kind to vibe.popularity)
        assertTrue(assertNotNull(vibe.feel)[VibeAxis.TENSION] > 0.4)
        assertNull(computedNow(), "nothing has changed")

        jdbc.sql("update media set tags = '{Netflix}' where id = ?").param(id).update()
        assertEquals(1L, computedNow())
        assertNull(assertNotNull(vibeOf(id)).feel, "nothing is known about it any more")
    }

    @Test
    fun `everything is computed again when the table has changed`() {
        val ids = List(1_200) { jdbc.addMedia("Work $it", MediaKind.FILM, horror) }
        assertEquals(1_200L, computedNow())
        jdbc.sql("update media_vibe set version = version - 1, feel = null where media_id <= ?").param(ids.sorted()[600]).update()
        // Somebody took a change back, and another table has got the same number.
        jdbc.sql("update media_vibe set checksum = 'ffffffff', feel = null where media_id > ?").param(ids.sorted()[600]).update()
        assertEquals(emptyList(), vibes.of(ids), "vibes of two tables can't be compared")

        assertEquals(1_200L, computedNow())

        assertEquals(1_200, vibes.of(ids).count { it.feel != null })
        val expected =
            mapOf(
                "work.kind" to "job",
                "job.name" to "compute_vibes",
                "app.role" to "worker",
                "vibes.computed" to 1_200L,
                "outcome" to "success",
            )
        assertEquals(expected, events.single().snapshot() - WideEvent.DURATION_MS)
        assertContains(schedule.scheduledTasks.map { it.toString() }, "${VibesJob::class.java.name}.computeVibes")
    }

    @Test
    fun `an older worker leaves alone what a newer one has computed`() {
        val id = jdbc.addMedia("Alien", MediaKind.FILM, horror)
        job.computeVibes()
        jdbc.sql("update media_vibe set version = version + 1").update()

        assertNull(computedNow())

        assertNull(vibeOf(id), "it still has the higher version")
    }

    @Test
    fun `a change while a work is computed is not lost`() {
        val id = jdbc.addMedia("Alien", MediaKind.FILM, horror)
        lateinit var change: CompletableFuture<Int>

        store.computeDue(vibes.version, most = 10) { ids ->
            change = CompletableFuture.supplyAsync { jdbc.sql("update media set tags = '{comedy}' where id = ?").param(id).update() }
            assertFailsWith<TimeoutException>("the change has to wait") { change.get(500, TimeUnit.MILLISECONDS) }
            ids.map { WorkVibe(it, MediaKind.FILM, 0, feel = null) }
        }
        change.get(5, TimeUnit.SECONDS)

        assertEquals(1L, computedNow())
        assertTrue(assertNotNull(vibeOf(id)?.feel)[VibeAxis.HUMOR] > 0)
    }

    companion object {
        private val events = CopyOnWriteArrayList<WideEvent>()
    }
}
