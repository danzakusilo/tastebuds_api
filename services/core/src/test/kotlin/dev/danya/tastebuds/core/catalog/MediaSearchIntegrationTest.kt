package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.RecordedSpans
import dev.danya.tastebuds.core.RedisTestcontainersConfiguration
import dev.danya.tastebuds.core.TestcontainersConfiguration
import dev.danya.tastebuds.core.catalog.sources.FakeMediaSources
import dev.danya.tastebuds.core.catalog.sources.FakeMediaSources.Answer
import dev.danya.tastebuds.core.catalog.sources.FakeMediaSources.Companion.aniListPage
import dev.danya.tastebuds.core.catalog.sources.FakeMediaSources.Companion.anime
import dev.danya.tastebuds.core.catalog.sources.FakeMediaSources.Companion.recorded
import dev.danya.tastebuds.core.platform.RedisRequestBudget
import dev.danya.tastebuds.core.platform.RequestLimit
import dev.danya.tastebuds.core.platform.ratelimit.RateLimitProperties
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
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
import java.net.InetAddress
import java.net.Socket
import java.time.Duration
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.measureTimedValue
import kotlin.time.toJavaDuration

@SpringBootTest(
    properties = ["tastebuds.catalog.sources-timeout=2s", "tastebuds.catalog.wikidata-requests-per-minute=30"],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration::class, RedisTestcontainersConfiguration::class, RecordedSpans::class)
@ExtendWith(OutputCaptureExtension::class)
class MediaSearchIntegrationTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val flyway: Flyway,
    @Autowired private val redis: StringRedisTemplate,
    @Autowired private val rateLimit: RateLimitProperties,
    @Autowired private val spans: RecordedSpans,
    @param:LocalServerPort private val port: Int,
) {
    private val json = JsonMapper.builder().build()

    private data class Result(
        val status: Int,
        val body: JsonNode,
        val contentType: String,
        val retryAfter: String?,
    ) {
        val titles get() = body.path("items").toList().map { it.path("title").asString() }
        val ids get() = body.path("items").toList().map { it.path("id").asString() }
        val moreExpected get() = body.path("moreExpected").asBoolean()
        val nextCursor: String? get() = body.path("nextCursor").stringValue(null)
    }

    @BeforeEach
    fun reset() {
        fake.reset()
        // A search that works, so that the failures of the test before don't add up to a pause.
        redis.delete(redis.keys("catalog:*"))
        search("q" to "warming up", "kind" to "ANIME", "kind" to "BOOK", "kind" to "MUSIC_ALBUM")
        spans.waitUntilQuiet()
        redis.delete(redis.keys("catalog:*"))
        fake.reset()
        spans.clear()
        jdbc.sql("delete from media_entry").update()
        jdbc.sql("delete from media_mention").update()
        jdbc.sql("delete from media").update()
        jdbc.sql("delete from answered_search").update()
    }

    private val token: String by lazy { newSession() }

    private fun newSession(): String =
        json
            .readTree(
                mockMvc
                    .post("/v1/sessions/anonymous")
                    .andReturn()
                    .response.contentAsString,
            ).path("token")
            .asString()

    private fun search(
        vararg parameters: Pair<String, String>,
        session: String = token,
        address: String = "127.0.0.1",
    ): Result {
        val response =
            mockMvc
                .get("/v1/media/search") {
                    header(HttpHeaders.AUTHORIZATION, "Bearer $session")
                    with { it.apply { remoteAddr = address } }
                    parameters.forEach { (name, value) -> param(name, value) }
                }.andReturn()
                .response
        return Result(
            response.status,
            json.readTree(response.getContentAsString(Charsets.UTF_8)),
            response.contentType.orEmpty(),
            response.getHeader(HttpHeaders.RETRY_AFTER),
        )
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
        assertEquals(setOf("items", "nextCursor", "moreExpected"), dune.body.propertyNames().toSet())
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
        spans.waitUntilQuiet()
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
    fun `a search that makes no sense is refused with the reason`() {
        fake.answer("anilist", aniListPage(*(1..21).map { anime(it, "Refused $it") }.toTypedArray()))
        val cursor = assertNotNull(search("q" to "refused", "kind" to "ANIME").nextCursor)
        fake.received.clear()

        assertRefused("Required parameter 'q'")
        assertRefused("q must have 2 to 200 characters.", "q" to " a ")
        assertRefused("q must have 2 to 200 characters.", "q" to "a".repeat(201))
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
        ) { Answer("""{"docs": [{"key": "/works/OL1W", "title": "Resilient too"}]}""", delay = Duration.ofMillis(3_000)) }

        // Not songs, because MusicBrainz would get a second request for them.
        val search = arrayOf("q" to "resilient", "kind" to "ANIME", "kind" to "BOOK", "kind" to "MUSIC_ALBUM")
        val (result, time) = measureTimedValue { search(*search) }

        assertEquals(listOf("Resilient"), result.titles)
        assertTrue(time.toJavaDuration() < Duration.ofMillis(2_800), "took $time")
        val catalog = wideEvents(output).last { it.at("/http/route").asString() == "/v1/media/search" }.at("/catalog")
        assertEquals(
            mapOf("wikidata" to "failed", "anilist" to "answered", "open_library" to "too_late", "musicbrainz" to "failed"),
            catalog.path("source").properties().associate { it.key to it.value.asString() },
        )
        assertEquals("answered with status 500", catalog.at("/failure/wikidata").asString())
        assertEquals("StreamReadException", catalog.at("/failure/musicbrainz").asString())
    }

    @Test
    fun `a search that comes back for what was late asks nobody again and doesn't count`() {
        fake.answer("anilist", aniListPage(anime(1, "Resilient")))
        fake.answer("wikidata") { Answer("", status = 500) }
        fake.answer(
            "openlibrary",
        ) { Answer("""{"docs": [{"key": "/works/OL1W", "title": "Resilient too"}]}""", delay = Duration.ofMillis(3_000)) }

        fun search() = search("q" to "resilient", "kind" to "ANIME", "kind" to "BOOK")
        val first = search()
        assertEquals(listOf("Resilient") to true, first.titles to first.moreExpected)
        assertEquals(setOf("wikidata", "anilist", "openlibrary"), askedSources())
        fake.received.clear()

        val whileOneIsAsked = search()
        val whenItIsOver = search()

        listOf(whileOneIsAsked, whenItIsOver).forEach {
            assertEquals(setOf("Resilient", "Resilient too") to false, it.titles.toSet() to it.moreExpected)
        }
        assertEquals(emptySet(), askedSources())
        assertEquals(1, redis.opsForZSet().size(redis.keys("catalog:budget:session:*").single()))
    }

    @Test
    fun `nothing found yet is an empty page as long as a source is late, and the next look finds it`() {
        val answer = Answer("""{"docs": [{"key": "/works/OL1W", "title": "Unhurried"}]}""", delay = Duration.ofMillis(3_000))
        fake.answer("openlibrary") { answer }
        fake.answer("wikidata") { Answer("", status = 500) }

        val tooEarly = search("q" to "unhurried", "kind" to "BOOK")
        val later = search("q" to "unhurried", "kind" to "BOOK")

        assertEquals(Triple(200, emptyList<String>(), true), Triple(tooEarly.status, tooEarly.titles, tooEarly.moreExpected))
        assertEquals(listOf("Unhurried") to false, later.titles to later.moreExpected)
    }

    @Test
    fun `when no source answers and nothing is stored the search says so, and the next one asks again`() {
        fake.answer("anilist") { Answer("", status = 500) }
        fake.answer("wikidata") { Answer("", status = 500) }

        val failed = search("q" to "unreachable", "kind" to "ANIME")

        assertEquals(503, failed.status)
        assertContains(failed.contentType, MediaType.APPLICATION_PROBLEM_JSON_VALUE)
        assertContains(failed.body.path("detail").asString(), "not all media sources answered")
        fake.reset()
        fake.answer("anilist", aniListPage(anime(1, "Unreachable")))
        assertEquals(listOf("Unreachable"), search("q" to "unreachable", "kind" to "ANIME").titles)
        fake.answer("anilist") { Answer("", status = 500) }
        assertEquals(listOf("Unreachable"), search("q" to "unreach", "kind" to "ANIME").titles, "what is stored is better than nothing")
    }

    @Test
    fun `songs that had no turn at MusicBrainz are asked for right after the albums`() {
        fake.answer("musicbrainz") { Answer(if ("/work?" in it) recorded("musicbrainz-works") else recorded("musicbrainz-albums")) }
        val music = arrayOf("kind" to "MUSIC_ALBUM", "kind" to "MUSIC_TRACK")

        assertEquals(listOf("Nevermind"), search("q" to "nevermind", *music).titles.take(1))
        waitUntil("the songs are stored") { countAnswered() == 3 }

        redis.delete(redis.keys("catalog:*"))
        fake.received.clear()
        search("q" to "nevermind", *music)
        assertEquals(emptyList(), fake.received)
    }

    @Test
    fun `a search with only a song waits for it, also when the albums were asked for before`() {
        fake.answer("musicbrainz") {
            Answer(if ("/work?" in it) recorded("musicbrainz-works") else """{"release-groups": []}""")
        }
        val both = arrayOf("q" to "bohemian rhapsody", "kind" to "MUSIC_ALBUM", "kind" to "MUSIC_TRACK")

        assertEquals(listOf("Bohemian Rhapsody"), search(*both).titles)

        fake.received.clear()
        search("q" to "moonlight sonata", "kind" to "MUSIC_ALBUM")
        assertEquals(listOf("Moonlight Sonata"), search("q" to "moonlight sonata", "kind" to "MUSIC_ALBUM", "kind" to "MUSIC_WORK").titles)
        assertEquals(1, fake.received.count { "/release-group?" in it.text })
    }

    @Test
    fun `a search for fewer kinds is answered by what is remembered for more`() {
        search("q" to "remembered", "kind" to "FILM", "kind" to "GAME")
        fake.received.clear()

        search("q" to "remembered", "kind" to "GAME")

        assertEquals(emptyList(), fake.received)
    }

    @Test
    fun `one session can send only some searches on, and still finds what is stored`(output: CapturedOutput) {
        fake.answer("anilist", aniListPage(anime(1, "Limited")))
        repeat(MediaSources.PER_SESSION.requests) { search("q" to "limited $it", "kind" to "ANIME") }
        fake.received.clear()

        assertEquals(listOf("Limited"), search("q" to "limited", "kind" to "ANIME").titles)
        val refused = search("q" to "unlimited", "kind" to "ANIME")
        assertEquals(429, refused.status)
        assertContains(refused.contentType, MediaType.APPLICATION_PROBLEM_JSON_VALUE)
        assertTrue(assertNotNull(refused.retryAfter).toInt() in 1..60)

        assertEquals(emptyList(), fake.received)
        assertEquals("over_limit", wideEvents(output).last { it.has("catalog") }.at("/catalog/source/anilist").asString())
        fake.answer("anilist", aniListPage(anime(2, "Unlimited")))
        assertEquals(200, search("q" to "unlimited", "kind" to "ANIME", session = newSession(), address = "10.0.0.2").status)
    }

    @Test
    fun `an address gets half of Wikidata's limit, and all addresses together get the whole`(output: CapturedOutput) {
        fun ask(
            address: String,
            number: Int,
        ) = search("q" to "podcast $address $number", "kind" to "PODCAST", session = newSession(), address = address).status

        assertEquals(List(5) { 200 } + 429, List(6) { ask("10.0.0.1", it) })
        assertEquals(List(5) { 200 }, List(5) { ask("10.0.0.2", it) })
        fake.received.clear()

        assertEquals(200, ask("10.0.0.3", 1), "it still waits for its turn")
        assertEquals("busy", wideEvents(output).last { it.has("catalog") }.at("/catalog/source/wikidata").asString())
        spans.waitUntilQuiet()
        assertEquals(503, ask("10.0.0.3", 1))
        assertEquals(emptyList(), fake.received)
    }

    @Test
    fun `what the networks of one IPv6 customer have used up is refused to each of them, but not to others`() {
        fake.answer("anilist", aniListPage(anime(1, "Something else")))
        val budget = RedisRequestBudget(redis, "catalog")
        val network = "ip6:2001:db8:1::/48"

        fun search(
            text: String,
            address: String,
        ) = search("q" to "$text $address", "kind" to "ANIME", address = address)

        budget.take(160, mapOf("address:$network" to RequestLimit(160, Duration.ofMinutes(1))))
        val inThisMinute = search("minute", "2001:db8:1:ffff::1")
        budget.take(4_000, mapOf("day:$network" to RequestLimit(4_000, Duration.ofDays(1))))
        // The limit of the minute is still used up too, but "in a moment" would be wrong now.
        val today = search("day", "2001:db8:1:ffff::1")

        assertEquals(listOf(429, 429), listOf(inThisMinute.status, today.status))
        assertContains(inThisMinute.body.path("detail").asString(), "Try again in a moment.")
        assertEquals("urn:tastebuds:daily-search-limit", today.body.path("type").asString())
        assertContains(today.body.path("detail").asString(), "in the last 24 hours")
        assertTrue(assertNotNull(today.retryAfter).toInt() in 86_000..86_400, "${today.retryAfter}")
        listOf("2001:db8:2:ffff::1", "10.0.0.1").forEach { assertEquals(200, search("elsewhere", it).status, it) }
    }

    @Test
    fun `a text with too little in it finds nothing and asks nobody`() {
        fake.answer("anilist", aniListPage(anime(1, "A")))

        val result = search("q" to "a!")

        assertEquals(200 to emptyList(), result.status to result.ids)
        assertEquals(emptyList(), fake.received)
    }

    @Test
    fun `when an answer can't be stored the log says so without the answer`(output: CapturedOutput) {
        fake.answer("anilist", aniListPage(anime(1, "Unstorable canary")))
        val owner = JdbcClient.create(flyway.configuration.dataSource)
        owner.sql("alter table core.media add constraint no_canary check (title not like '%canary%')").update()
        try {
            assertEquals(503, search("q" to "unstorable", "kind" to "ANIME").status)
        } finally {
            owner.sql("alter table core.media drop constraint no_canary").update()
        }

        assertContains(output.all, "SQL state 23514")
        assertFalse("canary" in output.all)
    }

    @Test
    fun `badly encoded text is refused and appears nowhere`(output: CapturedOutput) {
        val word = "encodedcanary"
        // MockMvc doesn't decode an address like Tomcat does.
        val statuses =
            listOf("$word%", "$word%C3%28", "$word\"{").map { text ->
                Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
                    val request = "GET /v1/media/search?q=$text HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer $token\r\n"
                    socket.getOutputStream().write("${request}Connection: close\r\n\r\n".toByteArray())
                    socket.getInputStream().readAllBytes().decodeToString()
                }
            }

        statuses.forEach { assertTrue(it.startsWith("HTTP/1.1 400 "), it) }
        assertContains(statuses.first(), "A parameter of the request is not properly encoded.")
        assertFalse(word in output.all || word in spans.toString() || statuses.any { word in it })
    }

    @Test
    fun `the words of a search and the address it came from are in no log line, wide event, span or stored search`(output: CapturedOutput) {
        val word = "xylophonecanary"
        fake.answer("anilist", aniListPage(anime(1, "Something else")))
        fake.answer("wikidata") { Answer("""{"error": "$word"}""") }
        fake.answer("openlibrary", """not json: $word""")

        search("q" to word, address = "198.51.100.77")
        search("q" to word, "cursor" to "garbage", address = "198.51.100.77")
        search("q" to word, "kind" to "FILM", address = "2001:db8:77::1")
        search("q" to word.repeat(20), address = "2001:db8:77::1")
        spans.waitUntilQuiet()

        assertTrue(fake.received.any { word in it.text }, "the sources need the words")
        assertTrue(wideEvents(output).count { it.at("/http/route").asString() == "/v1/media/search" } >= 4)
        val secrets = listOf(word, "198.51.100.77", "2001:db8:77")
        secrets.forEach { assertFalse(it in output.all, it) }
        val searched = spans.ended.filter { it.name == "catalog.source" }
        assertTrue(searched.map { it.attributes.asMap().values }.any { "anilist" in it && "answered" in it }, "$searched")
        assertTrue(spans.ended.any { it.spanId == searched.first().parentSpanId }, "a source's span belongs to its request")
        secrets.forEach { assertFalse(it in spans.toString(), it) }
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
