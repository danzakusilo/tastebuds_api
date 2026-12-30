package dev.danya.tastebuds.core.matching

import dev.danya.tastebuds.core.TestcontainersConfiguration
import dev.danya.tastebuds.core.catalog.MediaKind
import dev.danya.tastebuds.core.catalog.MediaKind.BOOK
import dev.danya.tastebuds.core.catalog.MediaKind.FILM
import dev.danya.tastebuds.core.catalog.MediaKind.GAME
import dev.danya.tastebuds.core.catalog.MediaKind.MUSIC_WORK
import dev.danya.tastebuds.core.platform.AnonSessionPrincipal
import dev.danya.tastebuds.core.takes.addMedia
import dev.danya.tastebuds.core.vibes.VibesJob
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
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.system.measureTimeMillis
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** What somebody gets for their favourites, in small made-up worlds with known answers. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration::class, QuickMatchIntegrationTest.Spans::class)
@ExtendWith(OutputCaptureExtension::class)
internal class QuickMatchIntegrationTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val vibesJob: VibesJob,
    @Autowired private val matches: QuickMatchStore,
    @Autowired private val places: MatchPlaces,
    @Autowired private val flyway: Flyway,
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

    private val json = JsonMapper.builder().build()
    private val bleak = listOf("psychological horror", "tragedy")
    private val sunny = listOf("romantic comedy", "feel good")
    private lateinit var me: String

    @BeforeEach
    fun startWithNothing() {
        // Also the starter catalogue. A delete would look through all takes, also deleted ones, for each of up to 10,000 works.
        JdbcClient.create(flyway.configuration.dataSource).sql("truncate core.quick_match, core.media cascade").update()
        me = newSession()
    }

    private fun send(
        method: HttpMethod,
        path: String,
        session: String?,
        body: String? = null,
        etag: String? = null,
    ): MockHttpServletResponse =
        mockMvc
            .request(method, path) {
                session?.let { header(HttpHeaders.AUTHORIZATION, "Bearer $it") }
                etag?.let { header(HttpHeaders.IF_NONE_MATCH, it) }
                contentType = MediaType.APPLICATION_JSON
                content = body
            }.andReturn()
            .response

    private fun MockHttpServletResponse.json(): JsonNode = json.readTree(getContentAsString(Charsets.UTF_8))

    private fun newSession(): String = send(HttpMethod.POST, "/v1/sessions/anonymous", null).json().path("token").asString()

    private fun saveTake(
        media: UUID,
        body: String = """{"rating": 5}""",
        session: String = me,
    ) = assertEquals(200, send(HttpMethod.PUT, "/v1/me/takes/$media", session, body).status)

    private fun ask(
        favourites: List<Any>,
        session: String? = me,
    ) = send(HttpMethod.POST, "/v1/matches/quick", session, json.writeValueAsString(mapOf("mediaIds" to favourites.map { "$it" })))

    /** What [me] gets for [favourites], after saving them and after the worker has seen all works. */
    private fun match(vararg favourites: UUID): JsonNode {
        vibesJob.computeVibes()
        favourites.forEach { saveTake(it) }
        val answer = ask(favourites.toList())
        assertEquals(200, answer.status, answer.contentAsString)
        return answer.json()
    }

    private fun JsonNode.picks(tier: Tier? = null) = path("picks").filter { tier == null || it.path("tier").asString() == tier.name }

    private fun List<JsonNode>.titles() = map { it.path("media").path("title").asString() }

    /** Other people, each with a session of their own, who love all of [loved]. */
    private fun people(
        count: Int,
        vararg loved: UUID,
    ) = repeat(count) {
        val person = UUID.randomUUID()
        loved.forEach { addTake(person, it, "4.5") }
    }

    private fun addTake(
        person: UUID,
        media: UUID,
        rating: String,
    ) = jdbc
        .sql(
            "insert into take (id, owner_id, media_id, rating, spoiler, expires_at) " +
                "values (gen_random_uuid(), ?, ?, ?::numeric, false, now() + interval '1 day')",
        ).params(person, media, rating)
        .update()

    @Test
    fun `people and feel together decide the tier`() {
        val sparrow = jdbc.addMedia("The Sparrow", BOOK, bleak)
        val trusted = jdbc.addMedia("Loved by many and close", BOOK, bleak)
        val opposite = jdbc.addMedia("Loved by many", BOOK, sunny)
        val few = jdbc.addMedia("Loved by two and close", BOOK, bleak)
        jdbc.addMedia("Only close", BOOK, bleak)
        jdbc.addMedia("Close film", FILM, bleak)
        jdbc.addMedia("Neither", BOOK, sunny)
        jdbc.addMedia("Unknown", BOOK)
        people(3, sparrow, trusted, opposite)
        people(2, sparrow, few)

        val match = match(sparrow)

        assertEquals(listOf("Loved by many and close"), match.picks(Tier.SAFE).titles())
        assertEquals(setOf("Loved by many", "Loved by two and close", "Only close"), match.picks(Tier.LIKELY).titles().toSet())
        assertEquals("Loved by many", match.picks(Tier.LIKELY).titles().last(), "three people count less than a close feel")
        assertEquals(listOf("Close film"), match.picks(Tier.POSSIBLE).titles())
        assertEquals("QUICK" to false, match.path("status").asString() to match.path("fallback").asBoolean())
        val safe = match.picks(Tier.SAFE).single()
        assertEquals(3, safe.path("supporterCount").asInt())
        val different = match.picks().single { it.path("media").path("title").asString() == "Loved by many" }
        assertEquals("loved by people who love what you love", different.path("explanation").asString())
        val words = safe.path("vibeTags").toList().map { it.asString() }
        assertEquals(setOf("melancholic", "bleak", "strange"), words.toSet())
        val reasons = match.picks().map { it.path("explanation").asString() }
        assertEquals(reasons.distinct(), reasons)
        assertEquals(
            setOf("id", "kind", "title", "year", "creators", "coverUrl", "coverAspect"),
            safe.path("media").propertyNames().toSet(),
        )
    }

    @Test
    fun `what fewer than three people love changes nothing in the answer`() {
        val favourite = jdbc.addMedia("Obscure", BOOK, bleak)
        val close = List(4) { jdbc.addMedia("Close $it", BOOK, bleak) }
        val secret = jdbc.addMedia("Only two love this", BOOK, sunny)
        val before = match(favourite)
        people(2, favourite, secret, close.last())

        val after = ask(listOf(favourite)).json()

        listOf("picks", "fallback").forEach { assertEquals(before.path(it), after.path(it)) }
    }

    @Test
    fun `the number of people is rounded down`() {
        val favourite = jdbc.addMedia("Favourite")
        val four = jdbc.addMedia("Four")
        val twelve = jdbc.addMedia("Twelve")
        people(4, favourite, four, twelve)
        people(8, favourite, twelve)

        val counts = match(favourite).picks().associate { it.path("media").path("title").asString() to it.path("supporterCount").asInt() }

        assertEquals(mapOf("Four" to 3, "Twelve" to 10), counts)
    }

    @Test
    fun `sharing a rare favourite counts more than sharing a famous one`() {
        val rare = jdbc.addMedia("Rare")
        val famous = jdbc.addMedia("Famous")
        val byRare = jdbc.addMedia("Loved with the rare one")
        val byFamous = jdbc.addMedia("Loved with the famous one")
        people(200, famous)
        people(4, famous, byFamous)
        people(3, rare, byRare)

        assertEquals(listOf("Loved with the rare one", "Loved with the famous one"), match(rare, famous).picks().titles())
    }

    @Test
    fun `people who love everything count less than people who love a few things`() {
        val favourite = jdbc.addMedia("Favourite")
        val byChoosy = jdbc.addMedia("Three choosy people")
        val byGreedy = jdbc.addMedia("Four people who love everything")
        people(3, favourite, byChoosy)
        repeat(4) { people(1, favourite, byGreedy, *Array(150) { jdbc.addMedia() }) }

        assertEquals(listOf("Three choosy people", "Four people who love everything"), match(favourite).picks().titles())
    }

    @Test
    fun `nearly empty sessions don't count more than real people`() {
        val favourite = jdbc.addMedia("Favourite")
        val pushed = jdbc.addMedia("Pushed by empty sessions")
        val real = Array(10) { jdbc.addMedia("Real $it") }
        people(3, favourite, pushed)
        people(4, favourite, *real)

        assertFalse("Pushed by empty sessions" in match(favourite).picks().titles())
    }

    @Test
    fun `a work that everybody loves does not win only because of that`() {
        val favourite = jdbc.addMedia("Favourite")
        val telling = jdbc.addMedia("Loved mostly by these people")
        val everywhere = jdbc.addMedia("Loved by everybody")
        people(3, favourite, telling)
        people(4, favourite, everywhere)
        people(300, everywhere)

        assertEquals(listOf("Loved mostly by these people", "Loved by everybody"), match(favourite).picks().titles())

        jdbc
            .sql(
                "update take set expires_at = now() where owner_id not in (select owner_id from take where media_id = ?)",
            ).param(favourite)
            .update()
        val afterTheyLeft = ask(listOf(favourite)).json()
        assertEquals("Loved by everybody", afterTheyLeft.picks().titles().first(), "sessions that have ended are nobody")
    }

    @Test
    fun `when a favourite has too many fans, their ids don't decide who counts`() {
        val favourite = jdbc.addMedia("Favourite")
        val byLowIds = jdbc.addMedia("Loved by those with low ids")
        val byHighIds = jdbc.addMedia("Loved by those with high ids")
        listOf("00000000" to byLowIds, "ffffffff" to byHighIds).forEach { (prefix, media) ->
            jdbc
                .sql(
                    "insert into take (id, owner_id, media_id, rating, spoiler, expires_at) " +
                        "select gen_random_uuid(), (? || substr(md5(n::text), 9))::uuid, " +
                        "loved, 5, false, now() + interval '1 day' from generate_series(1, 600) n, unnest(?::uuid[]) loved",
                ).params(prefix, arrayOf(favourite, media))
                .update()
        }

        val first = match(favourite)

        assertEquals(setOf("Loved by those with low ids", "Loved by those with high ids"), first.picks().titles().toSet())
        assertEquals(first.path("picks"), ask(listOf(favourite)).json().path("picks"))
    }

    @Test
    fun `what people love is picked also before the worker has seen it`() {
        val favourite = jdbc.addMedia("Favourite", BOOK, bleak)
        people(3, favourite, jdbc.addMedia("Loved and close", BOOK, bleak))
        match(favourite)
        jdbc.sql("update media_vibe set version = 0").update()

        val match = ask(listOf(favourite)).json()

        assertEquals(listOf("Loved and close"), match.picks(Tier.SAFE).titles())
    }

    @Test
    fun `when too many matches run at once, the next one is asked to come back`() {
        val favourite = jdbc.addMedia("Favourite")
        saveTake(favourite)
        val others = List(3) { AnonSessionPrincipal(UUID.randomUUID(), Instant.MAX) }

        places.use(others[0]) {
            assertFailsWith<TooManyMatches>("one at a time for a session") { places.use(others[0]) {} }
            places.use(others[1]) {
                places.use(others[2]) {
                    val refused = ask(listOf(favourite))
                    refused.assertProblem(429, "Too many matches at once. Try again in a moment.")
                    assertEquals("1", refused.getHeader(HttpHeaders.RETRY_AFTER))
                }
            }
        }

        assertEquals(200, ask(listOf(favourite)).status)
    }

    @Test
    fun `a match waits a moment for a place`() {
        val others = List(4) { AnonSessionPrincipal(UUID.randomUUID(), Instant.MAX) }
        lateinit var last: CompletableFuture<String>

        places.use(others[0]) {
            places.use(others[1]) {
                places.use(others[2]) {
                    last = CompletableFuture.supplyAsync { places.use(others[3]) { "matched" } }
                    assertFailsWith<TimeoutException> { last.get(200, TimeUnit.MILLISECONDS) }
                }
            }
        }

        assertEquals("matched", last.get(5, TimeUnit.SECONDS))
    }

    @Test
    fun `neither favourites nor what the session dislikes nor the film of the book is picked`() {
        val favourites = arrayOf(jdbc.addMedia("Dune", BOOK, bleak), jdbc.addMedia("Solaris", BOOK, bleak))
        val hated = jdbc.addMedia("Hated", BOOK, bleak)
        val film = jdbc.addMedia("DUNE", FILM, bleak)
        val other = jdbc.addMedia("Other", BOOK, bleak)
        people(5, *favourites, hated, film, other)
        saveTake(hated, """{"rating": 2.5}""")

        assertEquals(listOf("Other"), match(*favourites).picks().titles())
    }

    @Test
    fun `a composition with the same title by somebody else is another work`() {
        val requiem = listOf("requiem")
        val favourite = jdbc.addMedia("Requiem", MUSIC_WORK, requiem, creators = listOf("Mozart"))
        jdbc.addMedia("Requiem", MUSIC_WORK, requiem, creators = listOf("Mozart"))
        jdbc.addMedia("Requiem", MUSIC_WORK, requiem, creators = listOf("Verdi"))

        val creators =
            match(favourite).picks().map {
                it
                    .path("media")
                    .path("creators")
                    .path(0)
                    .asString()
            }

        assertEquals(listOf("Verdi"), creators)
    }

    @Test
    fun `somebody who doesn't like the favourite, or whose session has ended, is not asked`() {
        val favourite = jdbc.addMedia("Favourite")
        val other = jdbc.addMedia("Other")
        people(3, favourite, other)
        jdbc.sql("update take set expires_at = now()").update()
        repeat(3) {
            val critic = UUID.randomUUID()
            addTake(critic, favourite, "3.5")
            addTake(critic, other, "5")
        }

        assertEquals(emptyList(), match(favourite).picks())
    }

    @Test
    fun `when nobody loves the same, the picks share the feel and the answer says so`() {
        val nocturne = jdbc.addMedia("Nocturne in C minor", MUSIC_WORK)
        jdbc.addMedia("Another nocturne in D minor", MUSIC_WORK)
        jdbc.addMedia("Quiet game", GAME, listOf("walking simulator", "loneliness", "grief"))
        jdbc.addMedia("Loud game", GAME, listOf("first-person shooter"))
        people(4, jdbc.addMedia("Something else"))

        val match = match(nocturne)

        assertTrue(match.path("fallback").asBoolean())
        assertEquals(listOf("Another nocturne in D minor"), match.picks(Tier.LIKELY).titles())
        assertEquals(listOf("Quiet game"), match.picks(Tier.POSSIBLE).titles())
        assertEquals(setOf(0), match.picks().map { it.path("supporterCount").asInt() }.toSet())
    }

    @Test
    fun `two favourites that are alike leave places for a third one`() {
        val third = jdbc.addMedia("C", BOOK, sunny)
        val favourites = arrayOf(jdbc.addMedia("A", BOOK, bleak), jdbc.addMedia("B", BOOK, bleak), third)
        repeat(50) { jdbc.addMedia("Close to A and B $it", BOOK, bleak, popularity = 90) }
        repeat(2) { jdbc.addMedia("Close to C $it", BOOK, sunny) }

        val titles = match(*favourites).picks(Tier.LIKELY).titles()

        assertEquals(listOf(false, false, true, false, false), titles.map { it.startsWith("Close to C") }, "$titles")
    }

    @Test
    fun `being close to two favourites counts a little more, but less than being much closer to one`() {
        val favourites = arrayOf(jdbc.addMedia("A", BOOK, listOf("mystery")), jdbc.addMedia("B", BOOK, listOf("surrealism")))
        jdbc.addMedia("Exactly like A", BOOK, listOf("mystery"))
        jdbc.addMedia("Exactly like B", BOOK, listOf("surrealism"))
        jdbc.addMedia("Like A and B", BOOK, listOf("mystery", "surrealism"))
        jdbc.addMedia("As much like A, and better known", BOOK, listOf("mystery", "espionage"), popularity = 20)

        // A has the first and the third turn.
        val expected = listOf("Exactly like A", "Exactly like B", "Like A and B", "As much like A, and better known")
        assertEquals(expected, match(*favourites).picks().titles())
    }

    @Test
    fun `what people love leaves two places to what feels close, if there is that much`() {
        val favourite = jdbc.addMedia("Favourite", BOOK, bleak)
        people(60, favourite, *Array(6) { jdbc.addMedia("Loved $it", BOOK, sunny, popularity = 90) })

        fun JsonNode.lovedAndClose() =
            picks(Tier.LIKELY)
                .titles()
                .partition { it.startsWith("Loved") }
                .toList()
                .map { it.size }

        jdbc.addMedia("Close", BOOK, bleak)
        assertEquals(listOf(4, 1), match(favourite).lovedAndClose())

        repeat(3) { jdbc.addMedia("Close too $it", BOOK, bleak) }
        assertEquals(listOf(3, 2), match(favourite).lovedAndClose())
    }

    @Test
    fun `one creator doesn't fill the list`() {
        val favourite = jdbc.addMedia("Favourite", BOOK, bleak)
        repeat(4) { jdbc.addMedia("Same writer $it", BOOK, bleak, creators = listOf("One Writer"), popularity = 90) }
        jdbc.addMedia("Other writer", BOOK, bleak, creators = listOf("Another Writer"))

        val titles = match(favourite).picks().titles()

        assertEquals(3, titles.size, "$titles")
        assertContains(titles, "Other writer")
    }

    @Test
    fun `the same request gives the same picks, and the match can be read again`() {
        val favourite = jdbc.addMedia("Favourite", BOOK, bleak)
        repeat(30) { jdbc.addMedia("Close $it", MediaKind.entries[it % 9], bleak) }
        val first = match(favourite)

        val second = ask(listOf(favourite)).json()
        assertEquals(first.path("picks"), second.path("picks"))
        assertNotEquals(first.path("id"), second.path("id"))

        val path = "/v1/matches/${first.path("id").asString()}"
        val read = send(HttpMethod.GET, path, me)
        assertEquals(first, read.json())
        assertEquals("no-cache, private", read.getHeader(HttpHeaders.CACHE_CONTROL))
        val etag = read.getHeader(HttpHeaders.ETAG)
        assertEquals(304, send(HttpMethod.GET, path, me, etag = etag).status)
        jdbc.sql("update media set year = 1999").update()
        assertEquals(200, send(HttpMethod.GET, path, me, etag = etag).status)
    }

    @Test
    fun `without a key nobody reads a text, and the answer says so at once`() {
        val favourite = jdbc.addMedia("Favourite")
        saveTake(favourite, """{"rating": 5, "text": "Slow, and it aches"}""")

        assertEquals("SKIPPED", ask(listOf(favourite)).json().path("status").asString())
        assertEquals(0, jdbc.sql("select count(*) from event_publication").query(Int::class.java).single())
    }

    private fun MockHttpServletResponse.assertProblem(
        status: Int,
        detail: String,
    ) {
        assertEquals(status, this.status, contentAsString)
        assertEquals(MediaType.APPLICATION_PROBLEM_JSON_VALUE, contentType?.substringBefore(';'))
        assertContains(json().path("detail").asString(), detail)
    }

    @Test
    fun `favourites that can't be matched are refused with the reason`() {
        val mine = List(4) { jdbc.addMedia("Mine $it") }.onEach { saveTake(it) }
        val theirs = jdbc.addMedia("Theirs").also { saveTake(it, session = newSession()) }
        val count = "mediaIds must have 1 to 3 different ids."

        ask(emptyList()).assertProblem(400, count)
        ask(mine).assertProblem(400, count)
        ask(listOf(mine[0], mine[0])).assertProblem(400, count)
        listOf("{}", """{"mediaIds": null}""", """{"mediaIds": [null]}""", """{"mediaIds": ["${mine[0]}", null]}""").forEach {
            send(HttpMethod.POST, "/v1/matches/quick", me, it).assertProblem(400, count)
        }
        listOf("", "[]", """{"mediaIds": ["x"]}""", """{"mediaIds": "${mine[0]}"""").forEach {
            send(HttpMethod.POST, "/v1/matches/quick", me, it).assertProblem(400, "Failed to read request")
        }
        ask(listOf(mine[0], theirs)).assertProblem(400, "You have no take on one of these items.")
        ask(listOf(UUID.randomUUID())).assertProblem(400, "You have no take on one of these items.")
        ask(listOf(mine[0]), session = null).assertProblem(401, "")
        assertEquals(0, countMatches())
    }

    @Test
    fun `nobody can reach the match of another session or find out that it exists`() {
        val id = match(jdbc.addMedia()).path("id").asString()
        val nothing = UUID.randomUUID()

        val foreign = send(HttpMethod.GET, "/v1/matches/$id", newSession())
        foreign.assertProblem(404, "You have no match with this id.")
        val missing = send(HttpMethod.GET, "/v1/matches/$nothing", me)
        assertEquals(missing.contentAsString.replace("$nothing", id), foreign.contentAsString)
        send(HttpMethod.GET, "/v1/matches/$id", null).assertProblem(401, "")
        send(HttpMethod.GET, "/v1/matches/no-id", me).assertProblem(400, "Failed to convert 'id'")
    }

    private fun countMatches() = jdbc.sql("select count(*) from quick_match").query(Int::class.java).single()

    @Test
    fun `a session keeps its latest matches, and all are deleted when it has ended`() {
        val favourite = jdbc.addMedia()
        val first = match(favourite).path("id").asString()
        val last = List(20) { ask(listOf(favourite)).json().path("id").asString() }.last()

        assertEquals(20, countMatches())
        assertEquals(404, send(HttpMethod.GET, "/v1/matches/$first", me).status)
        assertEquals(200, send(HttpMethod.GET, "/v1/matches/$last", me).status)
        assertEquals(0, matches.deleteEnded(most = 100), "the session is still there")

        jdbc.sql("update quick_match set expires_at = now()").update()
        assertEquals(20, matches.deleteEnded(most = 100))
        assertEquals(0, countMatches())
    }

    @Test
    fun `no log line, wide event or span says what the favourites are`(output: CapturedOutput) {
        val favourite = jdbc.addMedia("Xylophonecanary", BOOK, bleak)
        jdbc.addMedia("Close", BOOK, bleak)
        vibesJob.computeVibes()
        saveTake(favourite, """{"rating": 5, "text": "zebracanary"}""")
        spans.clear()
        val before = output.all.length

        assertEquals(200, ask(listOf(favourite)).status)
        assertEquals(400, ask(listOf(favourite, UUID.randomUUID())).status)

        val said = output.all.drop(before)
        assertContains(said, "matching")
        val everything = said + spans + spans.flatMap { it.events }.map { it.attributes }
        assertTrue(spans.isNotEmpty())
        listOf("canary", "$favourite").forEach { assertFalse(it in everything, it) }
    }

    @Test
    fun `it stays fast with 100,000 takes on 10,000 works`() {
        jdbc
            .sql(
                """
                insert into media (id, kind, title, creators, tags, popularity, search_title, search_titles, search_text)
                select gen_random_uuid(), (?::text[])[1 + n % 9], 'Work ' || n, '{}',
                    array[(?::text[])[1 + n % 7], (?::text[])[1 + n % 5]], n % 100, 'work ' || n, '| work |', '| work |'
                from generate_series(1, 10000) n
                """,
            ).params(
                MediaKind.entries.map { it.name }.toTypedArray(),
                arrayOf("horror", "romance", "western", "satire", "fantasy", "war", "noir"),
                arrayOf("drama", "comedy", "mystery", "coming of age", "epic"),
            ).update()
        // 5,000 people with 20 takes each. The lower the number of a work, the more people love it.
        jdbc
            .sql(
                """
                insert into take (id, owner_id, media_id, rating, spoiler, expires_at)
                select gen_random_uuid(), md5('p' || person)::uuid, media.id, 5, false, now() + interval '1 day'
                from generate_series(1, 5000) person cross join generate_series(1, 20) nth
                cross join lateral (select abs(hashint8(person * 100 + nth)) / 2147483648.0 as random) dice
                join media on search_title = 'work ' || (1 + floor(9999 * power(random, 3)))::int
                on conflict do nothing
                """,
            ).update()
        val byFame = "select media_id from take group by media_id order by count(*) desc, media_id limit 3"
        val famous = jdbc.sql(byFame).query { row, _ -> row.getObject(1, UUID::class.java) }.list()
        match(*famous.toTypedArray())

        val times = List(5) { measureTimeMillis { assertEquals(200, ask(famous).status) } }

        assertTrue(times.sorted()[2] < 500, "$times")
    }

    companion object {
        private val spans = CopyOnWriteArrayList<SpanData>()
    }
}
