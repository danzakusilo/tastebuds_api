package dev.danya.tastebuds.core.takes

import dev.danya.tastebuds.core.TestcontainersConfiguration
import dev.danya.tastebuds.core.platform.ratelimit.RateLimitProperties
import io.opentelemetry.context.Context
import io.opentelemetry.sdk.trace.ReadWriteSpan
import io.opentelemetry.sdk.trace.ReadableSpan
import io.opentelemetry.sdk.trace.SpanProcessor
import io.opentelemetry.sdk.trace.data.SpanData
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.request
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@SpringBootTest(properties = ["tastebuds.takes.max-per-session=3"])
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration::class, TakesIntegrationTest.Spans::class)
@ExtendWith(OutputCaptureExtension::class)
class TakesIntegrationTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val flyway: Flyway,
    @Autowired private val rateLimit: RateLimitProperties,
) {
    @TestConfiguration(proxyBeanMethods = false)
    class Spans {
        @Bean
        fun recordingSpanProcessor(): SpanProcessor =
            object : SpanProcessor {
                override fun onStart(
                    parent: Context,
                    span: ReadWriteSpan,
                ) = Unit

                override fun isStartRequired() = false

                override fun onEnd(span: ReadableSpan) {
                    spans += span.toSpanData()
                }

                override fun isEndRequired() = true
            }
    }

    private data class Answer(
        val status: Int,
        val contentType: String?,
        val body: JsonNode,
    )

    private val json = JsonMapper.builder().build()
    private val session = newSession()
    private val item = jdbc.addMedia()

    @BeforeEach
    fun forgetSpans() = spans.clear()

    private fun newSession(): String =
        json
            .readTree(
                mockMvc
                    .post("/v1/sessions/anonymous")
                    .andReturn()
                    .response.contentAsString,
            ).path("token")
            .asString()

    private fun send(
        method: HttpMethod,
        item: Any,
        session: String?,
        body: String? = null,
        key: String? = null,
    ): Answer {
        val response =
            mockMvc
                .request(method, "/v1/me/takes/$item") {
                    session?.let { header(HttpHeaders.AUTHORIZATION, "Bearer $it") }
                    key?.let { header("Idempotency-Key", it) }
                    contentType = MediaType.APPLICATION_JSON
                    content = body
                }.andReturn()
                .response
        return Answer(response.status, response.contentType, json.readTree(response.getContentAsString(Charsets.UTF_8)))
    }

    private fun save(
        body: String,
        key: String? = null,
        item: Any = this.item,
        session: String? = this.session,
    ) = send(HttpMethod.PUT, item, session, body, key)

    private fun read(
        item: Any = this.item,
        session: String? = this.session,
    ) = send(HttpMethod.GET, item, session)

    private fun delete(
        item: Any = this.item,
        session: String? = this.session,
    ) = send(HttpMethod.DELETE, item, session)

    private fun Answer.assertProblem(
        status: Int,
        detail: String,
    ) {
        assertEquals(status, this.status, "$detail: $body")
        assertEquals(MediaType.APPLICATION_PROBLEM_JSON_VALUE, contentType?.substringBefore(';'))
        assertContains(body.path("detail").asString(), detail)
    }

    private fun countTakes() =
        jdbc
            .sql("select count(*) from take where media_id = ?")
            .param(item)
            .query(Int::class.java)
            .single()

    @Test
    fun `a take can be saved, read, replaced as a whole and deleted`() {
        val full = json.readTree("""{"rating": 4.5, "text": "Slow, and it aches", "spoiler": true, "loggedOn": "2026-11-18"}""")

        val saved = save(full.toString())

        assertEquals(200 to full, saved.status to saved.body)
        assertEquals(200 to full, read().let { it.status to it.body })
        val replaced = json.readTree("""{"rating": 5.0, "text": null, "spoiler": false, "loggedOn": null}""")
        assertEquals(replaced, save("""{"rating": 5}""").body)
        assertEquals(replaced, read().body)
        assertEquals(204, delete().status)
        read().assertProblem(404, "You have no take on this item.")
        delete().assertProblem(404, "You have no take on this item.")
    }

    @Test
    fun `text is trimmed, and only spaces and invisible characters count as no text`() {
        assertEquals("Ні, 静か", save("""{"text": "  Ні, 静か\n "}""").body.path("text").asString())
        assertEquals("👨\u200d👧", save("""{"text": "👨\u200d👧"}""").body.path("text").asString())
        assertTrue(save("""{"rating": 0.5, "text": "\u200b \ufeff\u200d"}""").body.path("text").isNull)
        assertTrue(save("""{"rating": 0.5, "text": " \n "}""").body.path("text").isNull)
        save("""{"text": "   "}""").assertProblem(400, "A take needs a rating or a text.")
    }

    @Test
    fun `a repeated request gets the same answer, and other content with the same key is refused`() {
        val first = save("""{"rating": 4, "text": "first", "spoiler": true, "loggedOn": "2026-11-18"}""", key = "a")
        assertEquals(first, save("""{"rating": 4.0, "text": " first ", "spoiler": true, "loggedOn": "2026-11-18"}""", key = "a"))

        listOf(
            """{"rating": 4.5, "text": "first", "spoiler": true, "loggedOn": "2026-11-18"}""",
            """{"rating": 4, "text": "second", "spoiler": true, "loggedOn": "2026-11-18"}""",
            """{"rating": 4, "text": "first", "spoiler": false, "loggedOn": "2026-11-18"}""",
            """{"rating": 4, "text": "first", "spoiler": true, "loggedOn": "2026-11-19"}""",
            """{"text": "first"}""",
        ).forEach { save(it, key = "a").assertProblem(422, "This Idempotency-Key was used for a take with other content.") }
        assertEquals(first.body, read().body)
    }

    @Test
    fun `only the last key counts, and only for one take`() {
        save("""{"text": "first"}""", key = "a")

        fun textAfter(key: String?) = save("""{"text": "by $key"}""", key).body.path("text").asString()
        assertEquals("by b", textAfter("b"))
        assertEquals("by a", textAfter("a"))
        assertEquals("by null", textAfter(null))
        assertEquals("by null", textAfter(null))
        assertEquals("by a", textAfter("a"))

        val other = save("""{"text": "other"}""", key = "a", item = jdbc.addMedia())
        assertEquals("other", other.body.path("text").asString(), "a key counts for one take only")
    }

    @Test
    fun `nobody can reach the take of another session or find out that it exists`() {
        save("""{"text": "mine"}""")
        val stranger = newSession()
        val untouched = jdbc.addMedia()

        listOf(::read, ::delete).forEach { call ->
            val answer = call(item, stranger)
            answer.assertProblem(404, "You have no take on this item.")
            val nothing = call(untouched, stranger)
            assertEquals(nothing.body.toString().replace("$untouched", "$item"), answer.body.toString())
        }

        assertEquals("theirs", save("""{"text": "theirs"}""", session = stranger).body.path("text").asString())
        assertEquals("mine", read().body.path("text").asString())
        assertEquals(204, delete(session = stranger).status)
        assertEquals("mine", read().body.path("text").asString())
    }

    @Test
    fun `without a session every call is refused`() {
        listOf(read(session = null), save("""{"rating": 5}""", session = null), delete(session = null)).forEach {
            it.assertProblem(401, "")
        }
        assertEquals(0, countTakes())
    }

    @Test
    fun `a session that has all the takes it may have can only change them`() {
        val items = List(3) { jdbc.addMedia() }
        items.forEach { assertEquals(200, save("""{"rating": 5}""", item = it).status) }

        val refused = save("""{"rating": 5}""")

        refused.assertProblem(409, "You can have at most 3 takes. Delete one to save another.")
        assertEquals("urn:tastebuds:too-many-takes", refused.body.path("type").asString())
        assertEquals(0, countTakes())
        assertEquals(200, save("""{"rating": 1}""", item = items.first()).status)
        assertEquals(200, save("""{"rating": 5}""", session = newSession()).status, "others have their own limit")
        delete(items.first())
        assertEquals(200, save("""{"rating": 5}""").status)
    }

    @Test
    fun `one address can save only some takes a day`() {
        assertContains(rateLimit.rules, RateLimitProperties.Rule("PUT", "/v1/me/takes/{mediaId}", 1, perAddressAndDay = 2_000))
    }

    @Test
    fun `an item that we don't know can't have a take`() {
        save("""{"rating": 5}""", item = UUID.randomUUID()).assertProblem(404, "There is no item with this id.")
    }

    @Test
    fun `a take that isn't valid is refused with the reason`() {
        val tomorrow = LocalDate.now(ZoneOffset.ofHours(14)).plusDays(1)
        mapOf(
            "A take needs a rating or a text." to listOf("{}", """{"spoiler": true, "loggedOn": "2026-11-18"}"""),
            "rating must be 0.5 to 5 in half steps." to listOf("0", "5.5", "3.3", "-1", "1e400").map { """{"rating": $it}""" },
            "text must have at most 4000 characters." to listOf("""{"text": "${"a".repeat(4_001)}"}"""),
            "text has invalid characters." to listOf("""{"text": "a\u0000"}""", """{"text": "a\ud83d"}"""),
            "loggedOn must be between 1900-01-01 and today." to
                listOf("$tomorrow", "1899-12-31", "-9999-01-01").map { """{"rating": 5, "loggedOn": "$it"}""" },
            "Failed to read request" to listOf("", "[]", "{", """{"rating": "good"}""", """{"rating": 5, "loggedOn": "2026-02-30"}"""),
        ).forEach { (detail, bodies) -> bodies.forEach { save(it).assertProblem(400, detail) } }
        listOf("", "a b", "ключ", "a".repeat(101)).forEach {
            save("""{"rating": 5}""", key = it).assertProblem(400, "Idempotency-Key must have 1 to 100 visible ASCII characters.")
        }
        listOf(read("no-id"), save("""{"rating": 5}""", item = "no-id"), delete("no-id")).forEach {
            it.assertProblem(400, "Failed to convert 'mediaId'")
        }

        assertEquals(0, countTakes())
    }

    @Test
    fun `the longest text and a date that has only begun in the east are accepted`() {
        // Each of these characters takes two places in a Java string.
        val longest = "🌊".repeat(4_000)
        val today = LocalDate.now(ZoneOffset.ofHours(14))

        val saved = save("""{"text": "$longest", "loggedOn": "$today"}""")

        assertEquals(200, saved.status, "${saved.body}")
        assertEquals(longest, read().body.path("text").asString())
    }

    @Test
    fun `saving at the same moment leaves one take and no request fails`() {
        val answers =
            Executors.newFixedThreadPool(8).use { threads ->
                threads.invokeAll((1..40).map { Callable { save("""{"text": "${it % 5}"}""", key = "${it % 5}") } }).map { it.get() }
            }

        assertEquals(setOf(200), answers.map { it.status }.toSet())
        assertEquals(1, countTakes())
    }

    @Test
    fun `what someone writes is in no log line, wide event, span or error answer`(output: CapturedOutput) {
        val word = "xylophonecanary"
        val answers =
            listOf(
                """{"text": "$word ${"a".repeat(4_000)}"}""",
                """{"text": "$word\u0000"}""",
                """{"rating": 9, "text": "$word"}""",
                """{"rating": "$word"}""",
                """{"rating": 5, "loggedOn": "$word"}""",
                """{"rating": 5, "$word": """,
                "\"$word\"",
                word,
            ).map(::save)
        assertEquals(setOf(400), answers.map { it.status }.toSet())
        val owner = JdbcClient.create(flyway.configuration.dataSource)
        owner.sql("alter table core.take add constraint no_canary check (text not like '%canary%')").update()
        val failed =
            try {
                save("""{"text": "$word"}""")
            } finally {
                owner.sql("alter table core.take drop constraint no_canary").update()
            }
        assertEquals(500, failed.status)
        assertEquals(200, save("""{"text": "$word"}""").status)

        assertContains(output.all, "no_canary")
        assertTrue(spans.size > answers.size, "$spans")
        assertFalse(word in output.all)
        assertFalse(word in spans.toString())
        // The events of a span, such as an exception with its message, are not in its text.
        assertFalse(word in spans.flatMap { it.events }.map { it.attributes }.toString())
        assertFalse((answers + failed).any { word in it.body.toString() })
    }

    companion object {
        private val spans = CopyOnWriteArrayList<SpanData>()
    }
}
