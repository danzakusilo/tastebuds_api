package dev.danya.tastebuds.core.matching

import dev.danya.tastebuds.core.KafkaTestcontainersConfiguration
import dev.danya.tastebuds.core.RecordedSpans
import dev.danya.tastebuds.core.RedisTestcontainersConfiguration
import dev.danya.tastebuds.core.TestcontainersConfiguration
import dev.danya.tastebuds.core.catalog.MediaKind.FILM
import dev.danya.tastebuds.core.platform.AnonSessionPrincipal
import dev.danya.tastebuds.core.platform.BudgetAnswer
import dev.danya.tastebuds.core.platform.DEAD_LETTERS
import dev.danya.tastebuds.core.platform.RedisRequestBudget
import dev.danya.tastebuds.core.platform.RequestLimit
import dev.danya.tastebuds.core.takes.Tastes
import dev.danya.tastebuds.core.takes.addMedia
import dev.danya.tastebuds.core.vibes.FakeModel
import dev.danya.tastebuds.core.vibes.FakeModel.Companion.reading
import dev.danya.tastebuds.core.vibes.VibeAxis
import dev.danya.tastebuds.core.vibes.VibesJob
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.serialization.StringDeserializer
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyList
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doCallRealMethod
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** What a text on a favourite changes, from the request through Kafka and a made-up model to the picks. */
@SpringBootTest(
    properties = [
        "tastebuds.anthropic.api-key=made-up-key-canary",
        "spring.modulith.events.externalization.enabled=true",
        // Kafka gives up on a message this soon, and then only UnsentEventsJob sends it again.
        "spring.kafka.producer.properties.request.timeout.ms=500",
        "spring.kafka.producer.properties.delivery.timeout.ms=1000",
    ],
)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(
    TestcontainersConfiguration::class,
    RedisTestcontainersConfiguration::class,
    KafkaTestcontainersConfiguration::class,
    RecordedSpans::class,
)
@ExtendWith(OutputCaptureExtension::class)
internal class RefinedMatchIntegrationTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val vibesJob: VibesJob,
    @Autowired private val refinement: MatchRefinement,
    @Autowired private val kafka: KafkaTemplate<String, ByteArray>,
    @Autowired private val redis: StringRedisTemplate,
    @Autowired private val flyway: Flyway,
    @Autowired private val spans: RecordedSpans,
) {
    @MockitoSpyBean
    private lateinit var tastes: Tastes

    private val json = JsonMapper.builder().build()
    private lateinit var me: String
    private lateinit var favourite: UUID

    @BeforeEach
    fun startAgain() {
        val tables = "core.quick_match, core.media, core.llm_call, core.llm_month"
        JdbcClient.create(flyway.configuration.dataSource).sql("truncate $tables cascade").update() // also the starter catalogue
        model.requests.clear()
        model.answer = { sunny() }
        me = send(HttpMethod.POST, "/v1/sessions/anonymous", session = null).json().path("token").asString()
        favourite = jdbc.addMedia("Favourite", FILM, listOf("psychological horror", "tragedy"))
        jdbc.addMedia("Bleak", FILM, listOf("psychological horror", "tragedy"))
        jdbc.addMedia("Sunny", FILM, listOf("romantic comedy", "feel good"))
        vibesJob.computeVibes()
    }

    private fun sunny() = reading(VibeAxis.WARMTH to 10, VibeAxis.HUMOR to 10, VibeAxis.VALENCE to 10)

    private fun send(
        method: HttpMethod,
        path: String,
        body: String? = null,
        session: String? = me,
        etag: String? = null,
        address: String = "127.0.0.1",
    ): MockHttpServletResponse =
        mockMvc
            .request(method, path) {
                session?.let { header(HttpHeaders.AUTHORIZATION, "Bearer $it") }
                etag?.let { header(HttpHeaders.IF_NONE_MATCH, it) }
                contentType = MediaType.APPLICATION_JSON
                with { it.apply { remoteAddr = address } }
                content = body
            }.andReturn()
            .response

    private fun MockHttpServletResponse.json(): JsonNode = json.readTree(getContentAsString(Charsets.UTF_8))

    private fun write(text: String) =
        assertEquals(200, send(HttpMethod.PUT, "/v1/me/takes/$favourite", json.writeValueAsString(mapOf("text" to text))).status)

    private fun ask(address: String = "127.0.0.1"): JsonNode {
        val answer = send(HttpMethod.POST, "/v1/matches/quick", """{"mediaIds": ["$favourite"]}""", address = address)
        assertEquals(200, answer.status, answer.contentAsString)
        return answer.json()
    }

    private fun JsonNode.status() = path("status").asString()

    private fun JsonNode.titles() = path("picks").toList().map { it.path("media").path("title").asString() }

    private fun read(match: JsonNode) = send(HttpMethod.GET, "/v1/matches/${match.path("id").asString()}")

    /** Asks again and again, like the app does. */
    private fun waitFor(match: JsonNode): JsonNode {
        val end = System.nanoTime() + Duration.ofSeconds(26).toNanos()
        while (true) {
            val now = read(match).json()
            if (now.status() != "REFINING" || System.nanoTime() > end) return now
            Thread.sleep(50)
        }
    }

    @Test
    fun `opposite texts about the same work lead to different picks, and the reasons follow`() {
        model.answer = { note ->
            if (note == "So warm and funny") {
                reading(
                    VibeAxis.WARMTH to 10,
                    VibeAxis.HUMOR to 10,
                    VibeAxis.VALENCE to 10,
                    VibeAxis.TENSION to -5,
                    VibeAxis.MELANCHOLY to -5,
                )
            } else {
                reading(VibeAxis.TENSION to 10, VibeAxis.VALENCE to -10, VibeAxis.MELANCHOLY to 8)
            }
        }
        write("So warm and funny")
        val first = ask()
        assertEquals("REFINING" to listOf("Bleak"), first.status() to first.titles())
        val etag = read(first).getHeader(HttpHeaders.ETAG)

        val warm = waitFor(first)
        write("Dread from the first minute")
        val dark = waitFor(ask())

        assertEquals("REFINED" to listOf("Sunny"), warm.status() to warm.titles())
        assertEquals("REFINED" to listOf("Bleak"), dark.status() to dark.titles())
        val reasons =
            listOf(warm, dark).map {
                it
                    .path("picks")
                    .single()
                    .path("explanation")
                    .asString()
            }
        assertTrue(listOf("joyful", "warm", "funny", "love", "lighter", "laugh").any { it in reasons[0] }, "$reasons")
        assertNotEquals(reasons[0], reasons[1])
        assertEquals("${first.path("algoVersion").asString()}/notes-1-", warm.path("algoVersion").asString().dropLast(8))
        assertEquals(200, send(HttpMethod.GET, "/v1/matches/${first.path("id").asString()}", etag = etag).status)
    }

    @Test
    fun `when the model fails, the first picks stay and nothing is sent again`() {
        model.answer = { FakeModel.Answer(500, "") }
        write("So warm and funny")
        val first = ask()

        val last = waitFor(first)

        assertEquals("SKIPPED", last.status())
        assertEquals(first.path("picks"), last.path("picks"))
        assertEquals(1, model.requests.size)
    }

    @Test
    fun `when no work feels like the text says, the first picks stay`() {
        model.answer = { reading(VibeAxis.SCALE to 10) }
        write("So huge")
        val first = ask()

        val last = waitFor(first)

        assertEquals("SKIPPED" to first.path("picks"), last.status() to last.path("picks"))
    }

    @Test
    fun `after 25 seconds a match says that nobody will read the text, and stays like that`() {
        model.answer = {
            jdbc.sql("update quick_match set refine_until = now()").update()
            sunny()
        }
        write("So warm and funny")
        val first = ask()

        val last = waitFor(first)
        assertEquals("SKIPPED" to first.path("picks"), last.status() to last.path("picks"))

        Thread.sleep(500)
        refinement.refine(UUID.fromString(first.path("id").asString()))
        assertEquals(last, read(first).json())
        assertEquals(1, model.requests.size)
    }

    @Test
    fun `picks that count a text are gone when the text is deleted or replaced`() {
        listOf<() -> Unit>(
            { write("Something else") },
            { assertEquals(204, send(HttpMethod.DELETE, "/v1/me/takes/$favourite").status) },
        ).forEach { forget ->
            write("So warm and funny")
            val first = ask()
            assertEquals("REFINED", waitFor(first).status())
            write("So warm and funny")
            assertEquals("REFINED", read(first).json().status(), "the same text again changes nothing")

            forget()

            assertEquals(first.path("picks") to "SKIPPED", read(first).json().let { it.path("picks") to it.status() })
            val left = jdbc.sql("select count(*) from quick_match where refined_picks is not null").query(Int::class.java)
            assertEquals(0, left.single())
        }
    }

    @Test
    fun `a text that is deleted while the model reads changes no picks`() {
        val (isAsked, isDeleted) = CountDownLatch(1) to CountDownLatch(1)
        model.answer = {
            isAsked.countDown()
            isDeleted.await(2, TimeUnit.SECONDS)
            sunny()
        }
        write("So warm and funny")
        val first = ask()
        assertTrue(isAsked.await(20, TimeUnit.SECONDS))

        send(HttpMethod.DELETE, "/v1/me/takes/$favourite")
        isDeleted.countDown()

        assertEquals("SKIPPED", read(first).json().status())
        Thread.sleep(500)
        assertEquals(first.path("picks") to "SKIPPED", read(first).json().let { it.path("picks") to it.status() })
    }

    private fun unsent() = jdbc.sql("select count(*) from event_publication").query(Int::class.java).single()

    @Test
    fun `while Kafka doesn't answer, takes are saved and matches found, and the text is read as soon as it does`() {
        val docker = KafkaTestcontainersConfiguration.kafka
        docker.dockerClient.pauseContainerCmd(docker.containerId).exec()
        val first: JsonNode
        try {
            write("So warm and funny")
            val start = System.nanoTime()
            first = ask()
            val time = Duration.ofNanos(System.nanoTime() - start)
            assertTrue(time < Duration.ofSeconds(2), "$time")
            assertEquals("REFINING" to listOf("Bleak"), first.status() to first.titles())
            // Longer than the client of Kafka tries by itself.
            Thread.sleep(4_000)
            assertEquals(1, unsent())
        } finally {
            docker.dockerClient.unpauseContainerCmd(docker.containerId).exec()
        }

        assertEquals("REFINED", waitFor(first).status())
        // A request that the paused Kafka had already received can do that alone. But the event is only gone when it was sent again.
        val end = System.nanoTime() + Duration.ofSeconds(20).toNanos()
        while (unsent() > 0 && System.nanoTime() < end) Thread.sleep(100)
        assertEquals(0, unsent())
    }

    /** At the next match, before anything is counted. */
    private fun afterLookingAtTheTakes(change: () -> Unit) {
        doAnswer { look -> look.callRealMethod().also { change() } }
            .doCallRealMethod()
            .`when`(tastes)
            .takesOf(any(AnonSessionPrincipal::class.java) ?: AnonSessionPrincipal(favourite, Instant.EPOCH), anyList())
    }

    @Test
    fun `a text that is replaced just before the worker loads it is not read`() {
        write("So warm and funny")
        doCallRealMethod()
            .doAnswer { look ->
                write("Not counted")
                look.callRealMethod()
            }.doCallRealMethod()
            .`when`(tastes)
            .takesOf(any(AnonSessionPrincipal::class.java) ?: AnonSessionPrincipal(favourite, Instant.EPOCH), anyList())

        val first = ask()

        assertEquals("SKIPPED", waitFor(first).status())
        Thread.sleep(500)
        assertEquals(0, model.requests.size)
    }

    @Test
    fun `a text that was read counts again when it was replaced and came back, because it has to be read again`() {
        val address = "203.0.113.7"
        val usedUp = mapOf("address:ip4:$address" to RequestLimit(60, Duration.ofDays(1)))
        RedisRequestBudget(redis, "reading").take(59, usedUp)
        write("So warm and funny")

        val statuses = mutableListOf(waitFor(ask(address)).status(), waitFor(ask(address)).status())
        afterLookingAtTheTakes {
            write("Something else")
            write("So warm and funny")
        }
        statuses += ask(address).status()

        assertEquals(listOf("REFINED", "REFINED", "SKIPPED"), statuses)
        assertEquals(1, model.requests.size)
    }

    /** Otherwise people would use up their texts of the day while nothing is read. */
    @Test
    fun `while reading pauses, or its money is used up, a match says so at once and nothing counts`() {
        val address = "203.0.113.8"
        write("So warm and funny")
        assertEquals("REFINED", waitFor(ask(address)).status())
        write("Dread from the first minute")
        val left = mapOf("address:ip4:$address" to RequestLimit(60, Duration.ofDays(1)))

        listOf(
            "update llm_call set paused_until = now() + interval '1 minute'" to "update llm_call set paused_until = null",
            "update llm_month set cost_of_day = 1999000000" to "update llm_month set cost_of_day = 0",
            "update llm_month set cost = 19999000000" to "update llm_month set cost = 0",
        ).forEach { (stop, goOn) ->
            jdbc.sql(stop).update()
            assertEquals("SKIPPED", ask(address).status(), stop)
            jdbc.sql(goOn).update()
        }

        assertEquals(BudgetAnswer.Granted, RedisRequestBudget(redis, "reading").take(59, left))
        assertEquals(1, model.requests.size)
    }

    /** Otherwise somebody could have as much read as they like, by changing texts at the right moment. */
    @Test
    fun `only the texts that were counted are read`() {
        val other = jdbc.addMedia("Other favourite", FILM)
        val both = """{"mediaIds": ["$favourite", "$other"]}"""

        fun writeOther(body: String) = assertEquals(200, send(HttpMethod.PUT, "/v1/me/takes/$other", body).status)
        write("So warm and funny")
        writeOther("""{"rating": 5}""")
        afterLookingAtTheTakes { writeOther("""{"rating": 5, "text": "Not counted"}""") }
        val first = waitFor(send(HttpMethod.POST, "/v1/matches/quick", both).json())
        afterLookingAtTheTakes { write("Not counted either") }
        val second = ask()

        assertEquals("REFINED" to "SKIPPED", first.status() to second.status())
        assertEquals(listOf("So warm and funny"), model.requests.map { it.question.path("note").stringValue() })
    }

    @Test
    fun `all addresses of an IPv6 network of the size 48 can have as many new texts read as four`() {
        val day = Duration.ofDays(1)
        RedisRequestBudget(redis, "reading").take(239, mapOf("address:ip6:2001:db8:77::/48" to RequestLimit(240, day)))

        write("So warm and funny")
        val last = waitFor(ask(address = "2001:db8:77:1::1"))
        write("Dread from the first minute")
        val tooMany = ask(address = "2001:db8:77:2::1")
        val elsewhere = waitFor(ask(address = "2001:db8:78:1::1"))

        assertEquals(listOf("REFINED", "SKIPPED", "REFINED"), listOf(last, tooMany, elsewhere).map { it.status() })
    }

    private fun recordsOf(topic: String): List<ConsumerRecord<String, String>> {
        val settings = mapOf("bootstrap.servers" to KafkaTestcontainersConfiguration.kafka.bootstrapServers)
        return KafkaConsumer(settings, StringDeserializer(), StringDeserializer()).use { consumer ->
            val partitions = consumer.partitionsFor(topic).map { TopicPartition(topic, it.partition()) }
            consumer.assign(partitions)
            consumer.seekToBeginning(partitions)
            val ends = consumer.endOffsets(partitions)
            val records = mutableListOf<ConsumerRecord<String, String>>()
            while (partitions.any { consumer.position(it) < ends.getValue(it) }) records += consumer.poll(Duration.ofMillis(200))
            records
        }
    }

    @Test
    fun `a message that nobody can work on is put aside, and the next ones go on`() {
        kafka.send(RefinementRequested.TOPIC, "zebra", "zebracanary".toByteArray()).get()
        kafka.send(RefinementRequested.TOPIC, "zebra", """{"matchId":"${UUID.randomUUID()}"}""".toByteArray()).get()
        write("So warm and funny")
        assertEquals("REFINED", waitFor(ask()).status())

        val end = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (recordsOf(RefinementRequested.TOPIC + DEAD_LETTERS).isEmpty() && System.nanoTime() < end) Thread.sleep(100)
        val aside = recordsOf(RefinementRequested.TOPIC + DEAD_LETTERS).single()
        assertEquals("zebracanary", aside.value())
        assertFalse(aside.headers().any { "canary" in String(it.value()) })
    }

    @Test
    fun `no text and no key gets into Kafka, a log line, a wide event or a span`(output: CapturedOutput) {
        spans.clear()
        val before = output.all.length
        write("textcanary")
        val answers =
            listOf({ sunny() }, { FakeModel.message("answercanary") }, { FakeModel.Answer(400, "bodycanary") })
        answers.forEachIndexed { i, answer ->
            write("textcanary $i")
            model.answer = { answer() }
            waitFor(ask())
        }
        spans.waitUntilQuiet()

        val said = output.all.drop(before)
        assertEquals(3, model.requests.size)
        assertContains(said, "\"refinement\":\"refined\"")
        assertContains(said, "\"month_cost_usd\"")
        val messages = recordsOf(RefinementRequested.TOPIC).filter { it.key() != "zebra" }
        messages.forEach { assertEquals("""{"matchId":"${it.key()}"}""", it.value()) }
        val headers = messages.flatMap { it.headers() }.map { "${it.key()} ${String(it.value())}" }
        val everything = said + spans + headers
        assertFalse("canary" in everything, everything.substringBefore("canary").takeLast(500))
        // Ids tell what somebody likes, and whose match it was.
        (messages.map { it.key() } + "$favourite").forEach { assertFalse(it in said + spans + headers, it) }
    }

    companion object {
        private val model = FakeModel()

        @DynamicPropertySource
        @JvmStatic
        fun useMadeUpModel(registry: DynamicPropertyRegistry) = registry.add("tastebuds.anthropic.url") { model.url }
    }
}
