package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.RecordedSpans
import dev.danya.tastebuds.core.TestcontainersConfiguration
import dev.danya.tastebuds.core.catalog.sources.CoverId
import dev.danya.tastebuds.core.catalog.sources.CoverService
import dev.danya.tastebuds.core.catalog.sources.ExternalId
import dev.danya.tastebuds.core.catalog.sources.ExternalIdType
import dev.danya.tastebuds.core.catalog.sources.FakeMediaSources
import dev.danya.tastebuds.core.catalog.sources.FakeMediaSources.Answer
import dev.danya.tastebuds.core.catalog.sources.FoundMedia
import dev.danya.tastebuds.core.catalog.sources.SourceClient
import dev.danya.tastebuds.core.platform.WorkerJobs
import dev.danya.tastebuds.observability.WideEvent
import dev.danya.tastebuds.observability.WideEventSink
import org.jooq.DSLContext
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.core.io.ByteArrayResource
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.config.ScheduledTaskHolder
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import javax.sql.DataSource
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTime

@SpringBootTest(
    properties = [
        "tastebuds.role=worker",
        "tastebuds.tmdb.access-token=tmdb-key",
        "tastebuds.igdb.client-id=igdb-id",
        "tastebuds.igdb.client-secret=igdb-key",
    ],
)
@ActiveProfiles("test")
@Import(TestcontainersConfiguration::class, RecordedSpans::class, CoversJobTest.Events::class)
@ExtendWith(OutputCaptureExtension::class)
internal class CoversJobTest(
    @Autowired private val job: CoversJob,
    @Autowired private val store: CoverStore,
    @Autowired private val turns: CoverTurns,
    @Autowired private val catalog: MediaCatalog,
    @Autowired private val jobs: WorkerJobs,
    @Autowired private val client: SourceClient,
    @Autowired private val schedule: ScheduledTaskHolder,
    @Autowired private val spans: RecordedSpans,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val database: DSLContext,
    @Autowired private val dataSource: DataSource,
) {
    @TestConfiguration(proxyBeanMethods = false)
    class Events {
        @Bean
        fun recordingSink() = WideEventSink { events += it }
    }

    @BeforeEach
    fun clear() {
        listOf("media_entry", "media_mention", "media", "starter_catalog", "cover_service").forEach { jdbc.sql("delete from $it").update() }
        fake.reset()
        forget()
    }

    private fun forget() {
        fake.received.clear()
        events.clear()
    }

    /** What a search finds in Wikidata. */
    private fun find(
        title: String,
        id: CoverId?,
        cover: String? = null,
        popularity: Int = 50,
        kind: MediaKind = MediaKind.FILM,
    ) = MediaWriter(database).write(
        listOf(
            FoundMedia(
                ExternalId(ExternalIdType.WIKIDATA, "Q-$title"),
                kind,
                title,
                year = 2000,
                creators = emptyList(),
                popularity = popularity,
                coverUrl = cover,
                coverId = id,
            ),
        ),
    )

    private fun loadStarterCatalog(vararg lines: String) =
        dataSource.connection.use { StarterCatalog(ByteArrayResource(lines.joinToString("\n").toByteArray())).load(it) }

    private fun tmdb(id: String) = CoverId(CoverService.TMDB, id)

    private fun igdb(id: String) = CoverId(CoverService.IGDB, id)

    private fun posters(vararg files: Pair<String, String>) {
        val byId = files.toMap()
        fake.answer("tmdb") { request ->
            val file = byId[request.substringAfter("/3/").substringBefore("?")]
            if (file == null) {
                Answer("""{"status_code": 34}""", status = 404)
            } else {
                Answer("""{"adult": false, "poster_path": "/$file.jpg"}""")
            }
        }
    }

    private fun poster(file: String) = "https://image.tmdb.org/t/p/w342/$file.jpg"

    private fun covers(): Map<String, String?> =
        jdbc
            .sql("select title, cover_url from media")
            .query { row, _ -> row.getString(1) to row.getString(2) }
            .list()
            .toMap()

    /** What TMDB was asked for since the last time. */
    private fun asked(): List<String> =
        fake.received
            .filter { it.source == "tmdb" }
            .map { it.text.substringAfter("/3/").substringBefore("?") }
            .sorted()
            .also { fake.received.clear() }

    private fun pass(time: String) {
        jdbc.sql("update cover_service set free_at = free_at - ?::interval").param(time).update()
        jdbc
            .sql("update cover_lookup set due_at = due_at - ?::interval, received_at = received_at - ?::interval")
            .params(time, time)
            .update()
    }

    private fun jobWith(
        tmdbToken: String? = null,
        igdbId: String? = null,
    ) = CoversJob(
        store,
        turns,
        jobs,
        client,
        TmdbProperties(tmdbToken, fake.tmdb),
        IgdbProperties(igdbId, igdbId?.let { "igdb-key" }, fake.igdb, fake.twitch),
    )

    @Test
    fun `works from the starter file and from searches get their pictures, and only their ids are sent`() {
        loadStarterCatalog(
            """{"id": "Q1", "kind": "FILM", "title": "Matrix", "links": 9, "tmdb": "movie/603"}""",
            """{"id": "Q2", "kind": "FILM", "title": "Rashomon", "links": 9, "tmdb": "movie/548", """ +
                """"cover": "https://upload.wikimedia.org/r.jpg"}""",
            """{"id": "Q3", "kind": "GAME", "title": "Celeste", "links": 9, "igdb": "celeste"}""",
            """{"id": "Q4", "kind": "GAME", "title": "Unknown", "links": 9, "igdb": "nobody-knows"}""",
            """{"id": "Q5", "kind": "GAME", "title": "Vandalised", "links": 9, "igdb": "strip"}""",
        )
        find("Dark", tmdb("tv/70523"), kind = MediaKind.TV)
        posters("movie/603" to "matrix", "movie/548" to "rashomon", "tv/70523" to "dark")
        fake.answer(
            "igdb",
            """
            [{"id": 1, "slug": "celeste", "cover": {"id": 2, "image_id": "co3byy"}, "themes": [{"id": 1, "slug": "action"}]},
             {"id": 3, "slug": "nobody-knows"},
             {"id": 4, "slug": "strip", "cover": {"id": 5, "image_id": "co1"}, "themes": [{"id": 1, "slug": "action"}, {"id": 2, "slug": "erotic"}]}]
            """,
        )

        job.fetchCovers()

        val expected =
            mapOf(
                "Matrix" to poster("matrix"),
                "Rashomon" to "https://upload.wikimedia.org/r.jpg",
                "Celeste" to "https://images.igdb.com/igdb/image/upload/t_cover_big/co3byy.jpg",
                "Unknown" to null,
                "Vandalised" to null,
                "Dark" to poster("dark"),
            )
        assertEquals(expected, covers())
        val query = """fields slug,cover.image_id,themes.slug; where slug = ("celeste","nobody-knows","strip"); limit 500;"""
        val sent =
            setOf(
                "/oauth2/token?\nclient_id=igdb-id&client_secret=igdb-key&grant_type=client_credentials" to null,
                "/v4/games?\n$query" to "Bearer igdb-token",
                "/3/movie/603?\n" to "Bearer tmdb-key",
                "/3/tv/70523?\n" to "Bearer tmdb-key",
            )
        assertEquals(sent, fake.received.map { it.text to it.authorization }.toSet())
        val event = mapOf("work.kind" to "job", "job.name" to "fetch_covers", "app.role" to "worker", "outcome" to "success")
        assertEquals(
            listOf("igdb" to 3L, "tmdb" to 2L).map { (name, works) ->
                event + mapOf("catalog.covers.answered" to works, "catalog.source.$name" to "answered")
            },
            events.map { it.snapshot() - WideEvent.DURATION_MS },
        )

        forget()
        pass("1 day")
        job.fetchCovers()
        assertEquals(0, fake.received.size + events.size, "there is nothing left to do")
        val scheduled = schedule.scheduledTasks.map { it.toString() }
        listOf("fetchCovers", "deleteCovers").forEach { assertContains(scheduled, "${CoversJob::class.java.name}.$it") }
    }

    @Test
    fun `works with the same id stay apart, and it is asked for once`() {
        fake.answer("igdb", """[{"slug": "fortnite", "cover": {"image_id": "co1"}}]""")
        find("Fortnite", igdb("fortnite"), kind = MediaKind.GAME)
        find("Fortnite Battle Royale", igdb("fortnite"), kind = MediaKind.GAME)

        job.fetchCovers()

        assertEquals(2, covers().size)
        assertEquals(1, covers().values.toSet().size)
        assertContains(fake.received.last().text, """where slug = ("fortnite");""")
    }

    @Test
    fun `a new starter file keeps a picture, and one with another id replaces it`() {
        posters("movie/1" to "wrong", "movie/2" to "right")
        loadStarterCatalog("""{"id": "Q1", "kind": "FILM", "title": "Dune", "links": 9, "tmdb": "movie/1"}""")
        job.fetchCovers()

        loadStarterCatalog("""{"id": "Q1", "kind": "FILM", "title": "Dune", "links": 10}""")
        assertEquals(mapOf<String, String?>("Dune" to poster("wrong")), covers())

        loadStarterCatalog("""{"id": "Q1", "kind": "FILM", "title": "Dune", "links": 9, "tmdb": "movie/2"}""")
        assertEquals(mapOf<String, String?>("Dune" to null), covers())
        pass("1 minute")
        job.fetchCovers()
        assertEquals(mapOf<String, String?>("Dune" to poster("right")), covers())
    }

    @Test
    fun `when somebody corrects or removes a wrong id in Wikidata, its picture goes with the next search`() {
        posters("movie/1" to "wrong", "movie/2" to "right")
        find("Dune", tmdb("movie/1"))
        job.fetchCovers()

        // Another source that knows the same film says nothing about ids.
        val live = FoundMedia(ExternalId(ExternalIdType.ANILIST, "1"), MediaKind.FILM, "Dune", 2000, listOf("Somebody"), 50)
        MediaWriter(database).write(listOf(live.copy(otherIds = setOf(ExternalId(ExternalIdType.WIKIDATA, "Q-Dune")))))
        assertEquals(mapOf<String, String?>("Dune" to poster("wrong")), covers())

        find("Dune", tmdb("movie/2"))
        assertEquals(mapOf<String, String?>("Dune" to null), covers())
        pass("1 minute")
        job.fetchCovers()
        assertEquals(mapOf<String, String?>("Dune" to poster("right")), covers())

        asked()
        find("Dune", id = null)
        assertEquals(mapOf<String, String?>("Dune" to null), covers())
        pass("200 days")
        job.fetchCovers()
        assertEquals(emptyList(), asked())
    }

    @Test
    fun `a film that turns out to be an anime loses its poster, also through the starter file`() {
        posters("movie/1" to "dune")
        find("Dune", tmdb("movie/1"))
        job.fetchCovers()
        find("Dune", id = null, kind = MediaKind.ANIME)
        assertEquals(mapOf<String, String?>("Dune" to null), covers())

        clear()
        posters("movie/1" to "dune")
        loadStarterCatalog("""{"id": "Q1", "kind": "FILM", "title": "Dune", "links": 9, "tmdb": "movie/1"}""")
        job.fetchCovers()
        assertEquals(mapOf<String, String?>("Dune" to poster("dune")), covers())
        loadStarterCatalog("""{"id": "Q1", "kind": "ANIME", "title": "Dune", "links": 9}""")
        assertEquals(mapOf<String, String?>("Dune" to null), covers())
    }

    @Test
    fun `a free cover that replaces a poster stays, however old the poster gets and also without a key`() {
        val free = "https://upload.wikimedia.org/d.jpg"
        posters("movie/1" to "dune")
        find("Dune", tmdb("movie/1"))
        job.fetchCovers()
        find("Dune", tmdb("movie/1"), cover = free)

        jdbc.sql("update media set cover_url = null, cover_source = null").update()
        pass("1 minute")
        job.fetchCovers()
        assertEquals(mapOf<String, String?>("Dune" to poster("dune")), covers(), "without the free one, it is asked for at once")

        find("Dune", tmdb("movie/1"), cover = free)
        events.clear()
        pass("181 days")
        job.fetchCovers()
        job.deleteCovers()
        jobWith().use { it.deleteCovers() }
        assertEquals(mapOf<String, String?>("Dune" to free), covers())
        assertEquals(0, events.size, "there is nothing to delete")

        // An api of the release before sets the cover and leaves the lookup as it is.
        jdbc.sql("update cover_lookup set received_at = now()").update()
        jobWith().use { it.deleteCovers() }
        assertEquals(mapOf<String, String?>("Dune" to free), covers())
    }

    @Test
    fun `a picture that is too old is shown nowhere, also when no worker deletes it`() {
        val free = "https://upload.wikimedia.org/r.jpg"
        posters("movie/1" to "dune")
        find("Dune", tmdb("movie/1"))
        find("Rashomon", tmdb("movie/2"), cover = free)
        job.fetchCovers()

        fun shown(): Set<String?> {
            val found = listOf("dune", "rashomon").flatMap { MediaStore(database).search(SearchText(it), setOf(MediaKind.FILM), null, 9) }
            val known = catalog.works(found.map { it.media.id }).map { it.summary.coverUrl }.toSet()
            return found.map { it.media.coverUrl }.toSet().also { assertEquals(it, known) }
        }

        pass("179 days")
        assertEquals(setOf<String?>(poster("dune"), free), shown())
        pass("2 days")
        assertEquals(setOf(null, free), shown())
    }

    @Test
    fun `a cover of IGDB is renewed after 20 days, and gone after 30 when that doesn't work`() {
        fake.answer("igdb", """[{"slug": "celeste", "cover": {"image_id": "co1"}}]""")
        find("Celeste", igdb("celeste"), kind = MediaKind.GAME)
        job.fetchCovers()
        forget()

        pass("19 days")
        job.fetchCovers()
        assertEquals(0, fake.received.size)
        pass("1 day")
        job.fetchCovers()
        assertTrue(fake.received.isNotEmpty())

        pass("29 days")
        job.deleteCovers()
        assertTrue(covers().getValue("Celeste").orEmpty().endsWith("/co1.jpg"))
        pass("2 days")
        job.deleteCovers()
        assertEquals(mapOf<String, String?>("Celeste" to null), covers())
    }

    @Test
    fun `a cover that a work gets while we ask stays`() {
        find("Dune", tmdb("movie/1"))
        fake.answer("tmdb") {
            jdbc.sql("update media set cover_url = 'https://upload.wikimedia.org/d.jpg', cover_source = 'WIKIDATA'").update()
            Answer("""{"poster_path": "/late.jpg"}""")
        }

        job.fetchCovers()

        assertEquals(mapOf<String, String?>("Dune" to "https://upload.wikimedia.org/d.jpg"), covers())
    }

    @Test
    fun `a work without a usable picture is asked about again after a month`() {
        val answers =
            mapOf(
                "movie/1" to """{"poster_path": null}""",
                "movie/2" to """{"poster_path": "/adult.jpg", "adult": true}""",
                "movie/3" to """{"poster_path": "//example.org/x.jpg"}""",
            )
        fake.answer("tmdb") { request ->
            answers[request.substringAfter("/3/").substringBefore("?")]?.let { Answer(it) } ?: Answer("", status = 404)
        }
        repeat(4) { find("Film $it", tmdb("movie/${it + 1}")) }

        job.fetchCovers()

        assertEquals(setOf(null), covers().values.toSet())
        assertEquals(4, asked().size)
        pass("29 days")
        job.fetchCovers()
        assertEquals(0, asked().size)
        pass("1 day")
        job.fetchCovers()
        assertEquals(4, asked().size)
    }

    @Test
    fun `a picture is renewed after five months, and gone after six when that doesn't work`() {
        find("Dune", tmdb("movie/1"))
        posters("movie/1" to "old")
        job.fetchCovers()
        asked()

        pass("149 days")
        job.fetchCovers()
        assertEquals(emptyList(), asked())

        pass("1 day")
        posters("movie/1" to "new")
        job.fetchCovers()
        assertEquals(mapOf<String, String?>("Dune" to poster("new")), covers())

        pass("150 days")
        fake.answer("tmdb") { Answer("", status = 500) }
        job.fetchCovers()
        job.deleteCovers()
        assertEquals(mapOf<String, String?>("Dune" to poster("new")), covers())

        pass("31 days")
        events.clear()
        job.deleteCovers()
        assertEquals(mapOf<String, String?>("Dune" to null), covers())
        assertEquals(1L, events.single()["catalog.covers.deleted"])
    }

    @Test
    fun `without a key nothing is asked, and the pictures of that service go away`() {
        find("Dune", tmdb("movie/1"))
        find("Rashomon", tmdb("movie/2"), cover = "https://upload.wikimedia.org/r.jpg")
        find("Celeste", igdb("celeste"), kind = MediaKind.GAME)
        posters("movie/1" to "dune")
        fake.answer("igdb", """[{"slug": "celeste", "cover": {"image_id": "co1"}}]""")
        job.fetchCovers()
        val before = covers()
        forget()

        jobWith(igdbId = "igdb-id").use {
            it.deleteCovers()
            it.deleteCovers()
        }
        assertEquals(before + ("Dune" to null), covers())
        assertEquals(1, events.size, "a run that finds nothing to delete says nothing")

        jobWith().use {
            it.deleteCovers()
            it.fetchCovers()
        }
        assertEquals(before + mapOf("Dune" to null, "Celeste" to null), covers())
        assertEquals(0, fake.received.size)

        pass("1 minute")
        job.fetchCovers()
        assertEquals(before, covers(), "with a key they come back at once")
    }

    @Test
    fun `a service that refuses us gets the pause it asks for, and one that refuses the key ten minutes`() {
        find("Dune", tmdb("movie/1"))

        listOf(
            Triple(Answer("", 429, headers = mapOf("Retry-After" to "7200")), "2 hours", "refused"),
            Triple(Answer("", 401), "10 minutes", "key_refused"),
            Triple(Answer("not JSON"), "1 hour", "failed"),
        ).forEach { (answer, pause, outcome) ->
            forget()
            fake.answer("tmdb") { answer }
            job.fetchCovers()
            assertEquals(
                listOf(outcome, "success", 0L),
                listOf("catalog.source.tmdb", "outcome", "catalog.covers.answered").map {
                    events.single()[it]
                },
            )
            assertEquals(1, asked().size)

            jdbc.sql("update cover_service set free_at = free_at - ?::interval + interval '5 seconds'").param(pause).update()
            jdbc.sql("update cover_lookup set due_at = due_at - ?::interval + interval '5 seconds'").param(pause).update()
            job.fetchCovers()
            assertEquals(0, asked().size, "it is too early")
            pass("10 seconds")
        }
        posters("movie/1" to "dune")
        job.fetchCovers()
        assertEquals(mapOf<String, String?>("Dune" to poster("dune")), covers())
    }

    @Test
    fun `a film whose answer is always broken doesn't hold up the others`() {
        find("Broken", tmdb("movie/666"), popularity = 100)
        repeat(8) { find("Film $it", tmdb("movie/${it + 1}")) }
        fake.answer("tmdb") { if ("movie/666?" in it) Answer("", status = 500) else Answer("""{"poster_path": "/fine.jpg"}""") }

        job.fetchCovers()
        pass("5 minutes")
        job.fetchCovers()

        assertEquals(setOf("Broken"), covers().filterValues { it == null }.keys)
    }

    @Test
    fun `two workers together ask for each film once and keep to the limit`() {
        repeat(23) { find("Film $it", tmdb("movie/${it + 1}")) }
        fake.answer("tmdb") { Answer("""{"poster_path": "/fine.jpg"}""") }

        val time =
            measureTime {
                jobWith(tmdbToken = "tmdb-key").use { other ->
                    listOf(job, other).map { Thread.ofVirtual().start(it::fetchCovers) }.forEach { it.join(Duration.ofSeconds(20)) }
                }
            }

        assertEquals((1..23).map { "movie/$it" }.sorted(), asked())
        assertEquals(setOf<String?>(poster("fine")), covers().values.toSet())
        assertTrue(time >= (4 * 334).milliseconds, "took $time")
    }

    @Test
    fun `the token of IGDB is used until they refuse it`() {
        fun askAbout(title: String) {
            find(title, igdb(title.lowercase()), kind = MediaKind.GAME)
            pass("10 minutes")
            job.fetchCovers()
        }

        fun tokens() = fake.received.count { it.source == "twitch" }.also { fake.received.clear() }
        // Another test may have left a token.
        fake.answer("igdb") { Answer("", status = 401) }
        askAbout("Refused")
        fake.reset()

        askAbout("One")
        assertEquals(1, tokens())
        askAbout("Two")
        assertEquals(0, tokens())

        fake.answer("igdb") { Answer("", status = 401) }
        askAbout("Three")
        fake.answer("igdb", "[]")
        askAbout("Four")
        assertEquals(1, tokens())

        fake.answer("igdb") { Answer("", status = 401) }
        askAbout("Five")
        fake.answer("twitch") { Answer("""{"status": 400, "message": "invalid client"}""", status = 400) }
        events.clear()
        askAbout("Six")
        assertEquals("key_refused", events.single()["catalog.source.igdb"])
    }

    @Test
    fun `no key is in a log, an event, a span or an error`(output: CapturedOutput) {
        find("Dune", tmdb("movie/1"))
        find("Celeste", igdb("celeste"), kind = MediaKind.GAME)
        spans.clear()

        listOf("twitch" to 403, "igdb" to 401, "igdb" to 500, "tmdb" to 401, "tmdb" to 500).forEach { (source, status) ->
            fake.reset()
            fake.answer(source) { Answer("""{"client_secret": "igdb-key", "token": "tmdb-key igdb-token"}""", status) }
            pass("1 hour")
            job.fetchCovers()
        }

        val keys = listOf("tmdb-key", "igdb-key", "igdb-token")
        keys.forEach { key ->
            assertFalse(key in output.all, key)
            assertFalse(key in events.joinToString { it.snapshot().toString() }, key)
            assertFalse(key in spans.toString(), key)
        }
        assertFalse(fake.received.any { "igdb-key" in it.text.substringBefore("\n") }, "an address can end up in a log anywhere")
        listOf(
            { TmdbProperties("tmdb-key\nmore", fake.tmdb) },
            { IgdbProperties("igdb-id", "igdb-key é", fake.igdb, fake.twitch) },
            { IgdbProperties(null, "igdb-key", fake.igdb, fake.twitch) },
        ).forEach { create ->
            val message = assertFailsWith<IllegalArgumentException> { create() }.message.orEmpty()
            assertContains(message, "tastebuds.")
            keys.forEach { assertFalse(it in message, message) }
        }
        listOf(TmdbProperties("tmdb-key", fake.tmdb), IgdbProperties("igdb-id", "igdb-key", fake.igdb, fake.twitch)).forEach {
            assertFalse("-key" in it.toString())
        }
    }

    companion object {
        private val events = CopyOnWriteArrayList<WideEvent>()
        private val fake = FakeMediaSources()

        @JvmStatic
        @DynamicPropertySource
        fun addresses(registry: DynamicPropertyRegistry) {
            registry.add("tastebuds.tmdb.url") { fake.tmdb }
            registry.add("tastebuds.igdb.url") { fake.igdb }
            registry.add("tastebuds.igdb.token-url") { fake.twitch }
        }
    }
}
