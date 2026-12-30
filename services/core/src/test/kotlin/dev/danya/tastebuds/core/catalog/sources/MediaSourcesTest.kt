package dev.danya.tastebuds.core.catalog.sources

import dev.danya.tastebuds.core.catalog.MediaKind
import dev.danya.tastebuds.core.catalog.SearchText
import dev.danya.tastebuds.core.catalog.sources.FakeMediaSources.Answer
import dev.danya.tastebuds.core.catalog.sources.FakeMediaSources.Companion.recorded
import dev.danya.tastebuds.core.catalog.sources.FakeMediaSources.Companion.recordedWikidata
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.Duration
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

/** What each source makes of real answers, recorded from it (Open Library's and the others' on 2026-12-30). */
class MediaSourcesTest {
    private val fake = FakeMediaSources()
    private val client = SourceClient("test-agent/1")
    private val wikidata = Wikidata(client, fake.wikidata, requestsPerMinute = 10)
    private val aniList = AniList(client, fake.aniList)
    private val openLibrary = OpenLibrary(client, fake.openLibrary)
    private val musicBrainz = MusicBrainz(client, fake.musicBrainz)
    private val dune = SearchText("dune")
    private val everyKind = MediaKind.entries.toSet()

    @AfterEach
    fun close() {
        client.close()
        fake.close()
    }

    @Test
    fun `Wikidata's items get their kind, first year, creators and the ids of the other sources`() {
        fake.answer("wikidata", ::recordedWikidata)

        val answer = wikidata.search(dune, everyKind)
        val found = answer.media.associateBy { it.id.value }

        // "The Hobbit trilogy" is a series of films, which is none of our kinds.
        assertEquals(setOf("Q190192", "Q60834962", "Q155653", "Q187745", "Q186162", "Q18357077"), found.keys)
        val novel = found.getValue("Q190192")
        assertEquals(listOf(MediaKind.BOOK, "Dune", 1965, listOf("Frank Herbert")), novel.summary())
        assertEquals("1965 science fiction novel by Frank Herbert", novel.description)
        assertEquals(listOf("soft science fiction", "planetary romance", "social science fiction"), novel.tags)
        assertContains(novel.otherTitles, "Дюна")
        assertEquals(setOf("OL893527W", "OL893415W", "OL893461W"), novel.ids(ExternalIdType.OPEN_LIBRARY_WORK))
        // This title has no English label, only one for all languages.
        assertEquals(listOf(MediaKind.FILM, "Dune", 2021, listOf("Denis Villeneuve")), found.getValue("Q60834962").summary())
        assertEquals(listOf(MediaKind.MUSIC_TRACK, "Bohemian Rhapsody", 1975, listOf("Queen")), found.getValue("Q187745").summary())
        assertEquals(listOf(MediaKind.MUSIC_WORK, "La traviata", 1853, listOf("Giuseppe Verdi")), found.getValue("Q186162").summary())
        assertEquals(listOf(MediaKind.PODCAST, "Serial", 2014, listOf("Sarah Koenig")), found.getValue("Q18357077").summary())
        assertFalse(answer.isCutOff)
        assertTrue(novel.popularity > found.getValue("Q18357077").popularity)
    }

    @Test
    fun `a poster in Wikidata is the cover of a film, and a logo is not`() {
        val film = """"P31": [${statement("""{"id": "Q11424"}""")}], "P154": [${statement(""""Rashomon logo.svg"""")}]"""
        val poster = """"P3383": [${statement(""""Rashomon poster.jpg"""")}]"""

        assertEquals(null, onlyWork(film).coverUrl)

        // The starter file has the same address, which was tried on 2026-12-30.
        val address = "https://upload.wikimedia.org/wikipedia/commons/thumb/6/61/Rashomon_poster.jpg/250px-Rashomon_poster.jpg"
        assertEquals(address, onlyWork("$film, $poster").coverUrl)
    }

    @Test
    fun `a film or series has the id of its poster, a game that of its first edition, and an id of another form doesn't count`() {
        fun coverIdOf(
            kind: String,
            vararg ids: Pair<String, List<String>>,
        ) = onlyWork(
            (ids.toList() + ("P31" to listOf(kind))).joinToString { (property, values) ->
                """"$property": [${values.joinToString { statement(if (it == kind) """{"id": "$it"}""" else "\"$it\"") }}]"""
            },
        ).coverId?.value
        val (film, series, game) = listOf("Q11424", "Q5398426", "Q7889")

        assertEquals("movie/603", coverIdOf(film, "P4983" to listOf("7"), "P4947" to listOf("603")))
        assertEquals("tv/1396", coverIdOf(series, "P4983" to listOf("1396"), "P4947" to listOf("5")))
        assertEquals("movie/5", coverIdOf(series, "P4947" to listOf("5")), "a special that TMDB has as a film")
        assertEquals("pac-man", coverIdOf(game, "P5794" to listOf("pac-man--12", "pac-man", "pac-man--5")))
        assertEquals(null, coverIdOf("Q8261", "P4947" to listOf("603")), "a novel")
        val odd = listOf("0", "603?api_key=x", "../list/1", "6 3", "", "12345678901")
        assertEquals(null, coverIdOf(film, "P4947" to odd))
        assertEquals(null, coverIdOf(game, "P5794" to listOf("Pac-Man", "x); fields *; where id = (1", "-a", "a".repeat(101))))
    }

    @Test
    fun `Wikidata's details are asked for the works that can have exactly this title and for the best known others`() {
        val pages =
            (1..50).map {
                """{"title": "Q$it", "index": $it, "pageprops": {"wb-sitelinks": "${it + 9}"}, "entityterms": {"label": ["Dune $it"]}}"""
            } +
                """{"title": "Q99", "index": 51, "entityterms": {"label": ["DUNE!"]}}""" +
                """{"title": "Q98", "index": 52}"""
        fake.answer("wikidata") { request ->
            Answer(if ("action=query" in request) """{"query": {"pages": [${pages.joinToString()}]}}""" else """{"entities": {}}""")
        }

        assertTrue(wikidata.search(dune, everyKind).isCutOff)

        val asked =
            fake.received
                .last()
                .text
                .substringAfter("ids=")
                .substringBefore("&")
                .split("|")
        assertEquals(listOf("Q99", "Q98") + (50 downTo 33).map { "Q$it" }, asked)
    }

    @Test
    fun `Wikidata's preferred statements count alone, but the first year is among all that are not wrong`() {
        val claims =
            """
            "P31": [${statement("""{"id": "Q8261"}""")}, ${statement("""{"id": "Q7366"}""", "preferred")}],
            "P577": [${statement(""""+1953-01-01"""", "deprecated")}, ${statement(""""+1954-01-01"""")},
                     ${statement(""""+1956-01-01"""", "preferred")}]
            """

        val song = onlyWork(claims)

        assertEquals(MediaKind.MUSIC_TRACK to 1954, song.kind to song.year)
    }

    @Test
    fun `an anime film does not take the MusicBrainz id of its music`() {
        fake.answer("wikidata", ::recordedWikidata)

        val film = wikidata.search(dune, everyKind).media.single { it.title == "Spirited Away" }

        assertEquals(MediaKind.ANIME, film.kind)
        assertEquals(
            setOf(ExternalIdType.ANILIST to "199", ExternalIdType.MYANIMELIST to "199"),
            film.otherIds.map { it.type to it.value }.toSet(),
        )
    }

    @Test
    fun `Wikidata searches for the start of the last word, among the classes of the kinds`() {
        wikidata.search(SearchText("Moonlight: son"), setOf(MediaKind.MUSIC_WORK))
        wikidata.search(SearchText("it"), setOf(MediaKind.PODCAST))

        val (work, podcast) = fake.received.map { it.text }
        assertContains(work, "gsrsearch=moonlight son* haswbstatement:P31=Q105543609|")
        assertContains(work, " -haswbstatement:P7937=Q7366&")
        assertContains(podcast, "gsrsearch=it haswbstatement:P31=Q24634210|P31=Q1555508&")
    }

    @Test
    fun `a problem that Wikidata reports with status 200 is not an empty answer`() {
        fake.answer("wikidata", """{"error": {"code": "cirrussearch-too-busy-error"}}""")

        val failure = assertFailsWith<SourceFailure> { wikidata.search(dune, everyKind) }

        assertEquals("reported cirrussearch-too-busy-error", failure.message)
    }

    @Test
    fun `AniList's anime keep their titles in every language and the tags that say something`() {
        fake.answer("anilist", recorded("anilist"))

        val anime = aniList.search(SearchText("Spirited: Away"), setOf(MediaKind.ANIME)).media.single()

        assertEquals(listOf(MediaKind.ANIME, "Spirited Away", 2001, listOf("Studio Ghibli")), anime.summary())
        assertContains(anime.otherTitles, "千と千尋の神隠し")
        assertContains(anime.tags, "Inn")
        assertFalse("Travel" in anime.tags, "a tag with a low rank")
        assertTrue(assertNotNull(anime.coverUrl).startsWith("https://"))
        assertContains(fake.received.single().text, "Spirited: Away")
    }

    @Test
    fun `a description that is made to be slow is cut before it is read`() {
        val description = "<".repeat(500_000)
        fake.answer("anilist", FakeMediaSources.aniListPage("""{"id": 1, "title": {"english": "Slow"}, "description": "$description"}"""))

        val (anime, time) = measureTimedValue { aniList.search(dune, setOf(MediaKind.ANIME)).media.single() }

        assertEquals("Slow", anime.title)
        assertTrue(time < 2.seconds, "took $time")
    }

    @Test
    fun `Open Library's books have their first year, authors and covers`() {
        fake.answer("openlibrary", recorded("open-library"))

        val sparrow = openLibrary.search(SearchText("the sparrow"), setOf(MediaKind.BOOK)).media.first()

        assertEquals(ExternalId(ExternalIdType.OPEN_LIBRARY_WORK, "OL2732491W"), sparrow.id)
        assertEquals(listOf(MediaKind.BOOK, "The Sparrow", 1996, listOf("Mary Doria Russell")), sparrow.summary())
        assertEquals("https://covers.openlibrary.org/b/id/809738-M.jpg", sparrow.coverUrl)
    }

    @Test
    fun `a source is only asked for what it can search for`() {
        fun asked(text: String) =
            listOf(
                wikidata,
                aniList,
                openLibrary,
                musicBrainz,
            ).filter { it.requests(SearchText(text), everyKind).isNotEmpty() }.map { it.name }

        assertEquals(listOf("wikidata", "anilist", "open_library", "musicbrainz"), asked("it!" + " a"))
        assertEquals(listOf("wikidata", "anilist", "musicbrainz"), asked("it!"))
        assertEquals(listOf("anilist"), asked("!!!"))
    }

    @Test
    fun `MusicBrainz's albums have their artists and the tags that people agree on`() {
        fake.answer("musicbrainz", recorded("musicbrainz-albums"))

        val album = musicBrainz.search(SearchText("nevermind nirvana"), setOf(MediaKind.MUSIC_ALBUM)).media.first()

        assertEquals(listOf(MediaKind.MUSIC_ALBUM, "Nevermind", 1991, listOf("Nirvana")), album.summary())
        assertEquals("https://coverartarchive.org/release-group/1b022e01-4da6-387b-8658-8678046e4cef/front-250", album.coverUrl)
        assertEquals(listOf("grunge", "alternative rock"), album.tags.take(2))
        assertFalse("metal" in album.tags, "a tag that people voted down")
        assertContains(
            fake.received.single().text,
            "/ws/2/release-group?query=(nevermind AND (nirvana OR nirvana*)) AND primarytype:(album OR ep)&",
        )
    }

    @Test
    fun `MusicBrainz's works are songs or compositions, and only the wanted ones are asked for`() {
        fake.answer("musicbrainz", recorded("musicbrainz-works"))

        val works = musicBrainz.search(SearchText("it"), setOf(MediaKind.MUSIC_TRACK, MediaKind.MUSIC_WORK)).media
        musicBrainz.search(SearchText("it"), setOf(MediaKind.MUSIC_TRACK))
        musicBrainz.search(SearchText("it"), setOf(MediaKind.MUSIC_WORK))

        assertEquals(
            listOf(
                listOf(MediaKind.MUSIC_TRACK, "Bohemian Rhapsody", null, listOf("Freddie Mercury")),
                listOf(MediaKind.MUSIC_WORK, "Moonlight Sonata", null, listOf("Ludwig van Beethoven")),
            ),
            works.map { it.summary() },
        )
        assertEquals(
            listOf("query=(it)&", "query=(it) AND type:song&", "query=(it) NOT type:song&"),
            fake.received.map { it.text.substringAfter("?").substringBefore("fmt") },
        )
    }

    @Test
    fun `a well-formed answer without results in it is a failure of every source`() {
        listOf("wikidata", "anilist", "openlibrary", "musicbrainz").forEach { fake.answer(it, """{"hello": [1]}""") }

        listOf(wikidata, aniList, openLibrary, musicBrainz).forEach { source ->
            assertFailsWith<IOException>(source.name) { source.search(dune, source.requests(dune, everyKind).first()) }
        }
    }

    @Test
    fun `items that make no sense are left out`() {
        val odd = """{"id": "1"}, {"id": 2}, {"id": 3, "title": {"english": 7}}, 4, null"""
        fake.answer("anilist", FakeMediaSources.aniListPage(odd, FakeMediaSources.anime(5, "Fine")))

        assertEquals(listOf("Fine"), aniList.search(dune, setOf(MediaKind.ANIME)).media.map { it.title })
    }

    @Test
    fun `a refusal says how long to wait`() {
        val waits =
            listOf(429 to "9", 503 to "1", 503 to "Wed, 21 Oct 2026 07:28:00 GMT", 429 to "-5").map { (status, retryAfter) ->
                fake.answer("anilist") { Answer("", status, headers = mapOf("Retry-After" to retryAfter)) }
                assertFailsWith<SourceRefusal> { aniList.search(dune, setOf(MediaKind.ANIME)) }.retryAfter.toSeconds()
            }

        assertEquals(listOf<Long>(9, 1, 5, 1), waits)
    }

    @Test
    fun `an answer about the text is told apart from an outage`() {
        val aboutTheText =
            listOf(400, 422, 401, 403, 408, 500).associateWith { status ->
                fake.answer("openlibrary") { Answer("", status) }
                assertFailsWith<SourceFailure> { openLibrary.search(dune, setOf(MediaKind.BOOK)) } is QueryRefusal
            }

        assertEquals(mapOf(400 to true, 422 to true, 401 to false, 403 to false, 408 to false, 500 to false), aboutTheText)
    }

    @Test
    fun `an endless answer is cut off`() {
        fake.answer("openlibrary", """{"docs": [], "more": "${"x".repeat(3 * 1024 * 1024)}"}""")

        val error = assertFailsWith<IOException> { openLibrary.search(dune, setOf(MediaKind.BOOK)) }

        assertContains(error.message.orEmpty(), "sent more than")
    }

    @Test
    fun `every request carries our name for the sources and an interrupted one ends at once`() {
        fake.answer("openlibrary") { Answer("", delay = Duration.ofSeconds(30)) }
        val request = Thread.ofVirtual().start { runCatching { openLibrary.search(dune, setOf(MediaKind.BOOK)) } }
        while (fake.received.isEmpty()) Thread.sleep(10)

        request.interrupt()

        assertTrue(request.join(Duration.ofSeconds(5)))
        assertEquals("test-agent/1", fake.received.single().userAgent)
    }

    private fun statement(
        value: String,
        rank: String = "normal",
    ) = """{"rank": "$rank", "mainsnak": {"datavalue": {"value": $value}}}"""

    /** What Wikidata finds when it knows a single item, with these claims. */
    private fun onlyWork(claims: String): FoundMedia {
        fake.answer("wikidata") { request ->
            val isSearch = "action=query" in request
            val entity = """"id": "Q1", "labels": {"en": {"value": "A title"}}, "claims": {$claims}"""
            Answer(if (isSearch) """{"query": {"pages": [{"title": "Q1"}]}}""" else """{"entities": {"Q1": {$entity}}}""")
        }
        return wikidata.search(dune, everyKind).media.single()
    }

    private fun FoundMedia.summary() = listOf(kind, title, year, creators)

    private fun FoundMedia.ids(type: ExternalIdType) = otherIds.filter { it.type == type }.map { it.value }.toSet()
}
