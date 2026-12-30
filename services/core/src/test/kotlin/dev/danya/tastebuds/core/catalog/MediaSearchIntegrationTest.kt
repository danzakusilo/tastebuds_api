package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.RedisTestcontainersConfiguration
import dev.danya.tastebuds.core.TestcontainersConfiguration
import dev.danya.tastebuds.core.catalog.sources.FakeMediaSources
import dev.danya.tastebuds.core.catalog.sources.FakeMediaSources.Answer
import dev.danya.tastebuds.core.catalog.sources.FakeMediaSources.Companion.aniListPage
import dev.danya.tastebuds.core.catalog.sources.FakeMediaSources.Companion.anime
import dev.danya.tastebuds.core.catalog.sources.FakeMediaSources.Companion.recorded
import dev.danya.tastebuds.core.platform.ratelimit.RateLimitProperties
import io.opentelemetry.sdk.common.CompletableResultCode
import io.opentelemetry.sdk.trace.SpanProcessor
import io.opentelemetry.sdk.trace.data.SpanData
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import io.opentelemetry.sdk.trace.export.SpanExporter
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
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.measureTimedValue
import kotlin.time.toJavaDuration

@SpringBootTest(properties = ["tastebuds.catalog.sources-timeout=1500ms"])
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration::class, RedisTestcontainersConfiguration::class, MediaSearchIntegrationTest.Spans::class)
@ExtendWith(OutputCaptureExtension::class)
class MediaSearchIntegrationTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val redis: StringRedisTemplate,
    @Autowired private val rateLimit: RateLimitProperties,
) {
    private val json = JsonMapper.builder().build()

    @TestConfiguration(proxyBeanMethods = false)
    class Spans {
        @Bean
        fun recordingSpanProcessor(): SpanProcessor =
            SimpleSpanProcessor.create(
                object : SpanExporter {
                    override fun export(finished: Collection<SpanData>): CompletableResultCode {
                        spans += finished
                        return CompletableResultCode.ofSuccess()
                    }

                    override fun flush(): CompletableResultCode = CompletableResultCode.ofSuccess()

                    override fun shutdown(): CompletableResultCode = CompletableResultCode.ofSuccess()
                },
            )
    }

    private data class Result(
        val status: Int,
        val body: JsonNode,
        val contentType: String,
    ) {
        val titles get() = body.path("items").toList().map { it.path("title").asString() }
        val ids get() = body.path("items").toList().map { it.path("id").asString() }
        val nextCursor: String? get() = body.path("nextCursor").stringValue(null)
    }

    @BeforeEach
    fun reset() {
        fake.reset()
        // A search that works, so that the failures of the test before don't add up to a pause.
        search("q" to "warming up")
        redis.delete(redis.keys("catalog:*"))
        fake.reset()
        spans.clear()
        jdbc.sql("delete from media_external_id").update()
        jdbc.sql("delete from media").update()
        jdbc.sql("delete from answered_search").update()
    }

    private val token: String by lazy {
        json
            .readTree(
                mockMvc
                    .post("/v1/sessions/anonymous")
                    .andReturn()
                    .response.contentAsString,
            ).path("token")
            .asString()
    }

    private fun search(vararg parameters: Pair<String, String>): Result {
        val response =
            mockMvc
                .get("/v1/media/search") {
                    header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                    parameters.forEach { (name, value) -> param(name, value) }
                }.andReturn()
                .response
        return Result(response.status, json.readTree(response.getContentAsString(Charsets.UTF_8)), response.contentType.orEmpty())
    }

    private fun assertRefused(
        detail: String,
        vararg parameters: Pair<String, String>,
    ) {
        val result = search(*parameters)
        assertEquals(400, result.status, "$detail: ${result.body}")
        assertContains(result.contentType, MediaType.APPLICATION_PROBLEM_JSON_VALUE)
        assertContains(result.body.path("detail").asString(), detail)
    }

    private fun askedSources() = fake.received.map { it.source }.toSet()

    @Test
    fun `a search over all kinds answers in the shape that the app reads`() {
        fake.answer("wikidata", FakeMediaSources::recordedWikidata)
        fake.answer("anilist", recorded("anilist"))

        val dune = search("q" to "dune")

        assertEquals(200, dune.status)
        assertEquals(setOf("items", "nextCursor"), dune.body.propertyNames().toSet())
        assertEquals(listOf("Dune", "Dune"), dune.titles)
        val novel = dune.body.path("items").first()
        assertEquals(setOf("id", "kind", "title", "year", "creators", "coverUrl", "coverAspect"), novel.propertyNames().toSet())
        assertEquals("BOOK", novel.path("kind").asString())
        assertEquals(1965, novel.path("year").asInt())
        assertEquals("Frank Herbert", novel.path("creators").first().asString())
        assertTrue(novel.path("coverUrl").isNull && novel.path("coverAspect").isNull && dune.body.path("nextCursor").isNull)
        assertEquals(setOf("wikidata", "anilist", "openlibrary", "musicbrainz"), askedSources())
        assertEquals(setOf<String?>("media-catalog/1.0"), fake.received.map { it.userAgent }.toSet())
    }

    @Test
    fun `one kind or several limit both the sources and the results`() {
        fake.answer("wikidata", FakeMediaSources::recordedWikidata)

        assertEquals(listOf("Dune"), search("q" to "dune", "kind" to "FILM").titles)
        assertEquals(setOf("wikidata"), askedSources())
        val both = search("q" to "dune", "kind" to "FILM", "kind" to "BOOK")

        assertEquals(
            listOf("BOOK", "FILM"),
            both.body
                .path("items")
                .toList()
                .map { it.path("kind").asString() },
        )
        assertEquals(setOf("wikidata", "openlibrary"), askedSources())
    }

    @Test
    fun `pages neither repeat nor skip an item and only the first one asks the sources`() {
        // Many have the same score, so the order depends on more than that.
        fake.answer("anilist", aniListPage(*(1..45).map { anime(it, "Paged $it", popularity = it % 3 * 100_000) }.toTypedArray()))
        val first = search("q" to "paged", "kind" to "ANIME")
        fake.received.clear()

        val second = search("q" to "paged", "kind" to "ANIME", "cursor" to assertNotNull(first.nextCursor))
        val third = search("q" to "paged", "kind" to "ANIME", "cursor" to assertNotNull(second.nextCursor))

        assertEquals(listOf(20, 20, 5), listOf(first, second, third).map { it.ids.size })
        assertEquals(45, (first.ids + second.ids + third.ids).toSet().size)
        assertEquals(null, third.nextCursor)
        assertEquals(emptyList(), fake.received)
    }

    @Test
    fun `finding nothing is an answer`() {
        val nothing = search("q" to "nothing at all")

        assertEquals(200, nothing.status)
        assertEquals(emptyList(), nothing.ids)
    }

    @Test
    fun `without a session nothing is searched`() {
        mockMvc.get("/v1/media/search?q=dune").andExpect {
            status { isUnauthorized() }
            header { string(HttpHeaders.WWW_AUTHENTICATE, "Bearer") }
            content { contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON) }
        }
        assertEquals(emptyList(), fake.received)
    }

    @Test
    fun `a search that makes no sense is refused with the reason`() {
        fake.answer("anilist", aniListPage(*(1..21).map { anime(it, "Refused $it") }.toTypedArray()))
        val cursor = assertNotNull(search("q" to "refused", "kind" to "ANIME").nextCursor)
        fake.received.clear()

        assertRefused("Required parameter 'q'")
        assertRefused("q must have 2 to 100 characters.", "q" to " a ")
        assertRefused("q must have 2 to 100 characters.", "q" to "a".repeat(101))
        assertRefused("kind must be one of FILM, TV,", "q" to "refused", "kind" to "ANIME", "kind" to "VINYL")
        assertRefused("kind must be one of", "q" to "refused", "kind" to "")
        val foreign = "The cursor doesn't belong to this search."
        listOf("", "garbage", "!".repeat(48), "A".repeat(48), cursor.dropLast(1)).forEach {
            assertRefused(foreign, "q" to "refused", "kind" to "ANIME", "cursor" to it)
        }
        assertRefused(foreign, "q" to "refused", "cursor" to cursor)
        assertRefused(foreign, "q" to "refuse", "kind" to "ANIME", "cursor" to cursor)

        assertEquals(emptyList(), fake.received)
        assertEquals(200, search("q" to "Refused!", "kind" to "ANIME", "cursor" to cursor).status)
    }

    @Test
    fun `sources that are down, slow or send nonsense don't hold up the others`(output: CapturedOutput) {
        fake.answer("anilist", aniListPage(anime(1, "Resilient")))
        fake.answer("wikidata") { Answer("", status = 500) }
        fake.answer("musicbrainz", "<html>not json</html>")
        fake.answer(
            "openlibrary",
        ) { Answer("""{"docs": [{"key": "/works/OL1W", "title": "Resilient too"}]}""", delay = Duration.ofMillis(2_500)) }

        val (result, time) = measureTimedValue { search("q" to "resilient") }

        assertEquals(listOf("Resilient"), result.titles)
        assertTrue(time.toJavaDuration() < Duration.ofMillis(2_300), "took $time")
        val catalog = wideEvents(output).last { it.at("/http/route").asString() == "/v1/media/search" }.at("/catalog")
        assertEquals(
            mapOf("wikidata" to "failed", "anilist" to "answered", "open_library" to "too_late", "musicbrainz" to "failed"),
            catalog.path("source").properties().associate { it.key to it.value.asString() },
        )
        assertEquals("answered with status 500", catalog.at("/failure/wikidata").asString())
        assertEquals("StreamReadException", catalog.at("/failure/musicbrainz").asString())
        // The late answer is kept, and only the sources that failed are asked again.
        waitUntil("the late answer is stored") { countAnswered() == 2 }
        fake.received.clear()
        assertEquals(setOf("Resilient", "Resilient too"), search("q" to "resilient").titles.toSet())
        assertFalse("openlibrary" in askedSources() || "anilist" in askedSources())
    }

    @Test
    fun `when no source answers and nothing is stored the search says so, and the next one asks again`() {
        fake.answer("anilist") { Answer("", status = 500) }
        fake.answer("wikidata") { Answer("", status = 500) }

        val failed = search("q" to "unreachable", "kind" to "ANIME")

        assertEquals(503, failed.status)
        assertContains(failed.contentType, MediaType.APPLICATION_PROBLEM_JSON_VALUE)
        assertContains(failed.body.path("detail").asString(), "media sources can't be reached")
        fake.reset()
        fake.answer("anilist", aniListPage(anime(1, "Unreachable")))
        assertEquals(listOf("Unreachable"), search("q" to "unreachable", "kind" to "ANIME").titles)
        fake.answer("anilist") { Answer("", status = 500) }
        assertEquals(listOf("Unreachable"), search("q" to "unreach", "kind" to "ANIME").titles, "what is stored is better than nothing")
    }

    @Test
    fun `the words of a search are in no log line, wide event, span or stored search`(output: CapturedOutput) {
        val word = "xylophonecanary"
        fake.answer("anilist", aniListPage(anime(1, "Something else")))
        fake.answer("wikidata") { Answer("""{"error": "$word"}""") }
        fake.answer("openlibrary", """not json: $word""")

        search("q" to word)
        search("q" to word, "cursor" to "garbage")
        search("q" to word, "kind" to "FILM")
        search("q" to word.repeat(10))

        assertTrue(fake.received.any { word in it.text }, "the sources need the words")
        assertTrue(wideEvents(output).count { it.at("/http/route").asString() == "/v1/media/search" } >= 4)
        assertFalse(word in output.all)
        val searched = spans.filter { it.name == "catalog.source" }
        assertTrue(searched.map { it.attributes.asMap().values }.any { "anilist" in it && "answered" in it }, "$searched")
        assertTrue(spans.any { it.spanId == searched.first().parentSpanId }, "a source's span belongs to its request")
        assertFalse(word in spans.toString())
        assertEquals(0, jdbc.sql("select count(*) from answered_search a where a::text like '%$word%'").query(Int::class.java).single())
        assertTrue(countAnswered() > 0)
    }

    @Test
    fun `a search costs more than other reads`() {
        assertContains(rateLimit.rules, RateLimitProperties.Rule("GET", "/v1/media/search", 2))
    }

    private fun countAnswered() = jdbc.sql("select count(*) from answered_search").query(Int::class.java).single()

    private fun wideEvents(output: CapturedOutput): List<JsonNode> =
        output.out
            .lines()
            .filter { it.startsWith("{") }
            .map { json.readTree(it) }
            .filter { it.path("message").asString() == "wide_event" }

    private fun waitUntil(
        what: String,
        condition: () -> Boolean,
    ) {
        val end = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        while (!condition()) {
            check(System.nanoTime() < end) { "gave up waiting until $what" }
            Thread.sleep(20)
        }
    }

    companion object {
        private val fake = FakeMediaSources()
        private val spans = CopyOnWriteArrayList<SpanData>()

        @JvmStatic
        @DynamicPropertySource
        fun sources(registry: DynamicPropertyRegistry) {
            registry.add("tastebuds.catalog.sources.wikidata") { fake.wikidata }
            registry.add("tastebuds.catalog.sources.ani-list") { fake.aniList }
            registry.add("tastebuds.catalog.sources.open-library") { fake.openLibrary }
            registry.add("tastebuds.catalog.sources.music-brainz") { fake.musicBrainz }
        }
    }
}
