package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.TestcontainersConfiguration
import dev.danya.tastebuds.core.catalog.sources.ExternalId
import dev.danya.tastebuds.core.catalog.sources.ExternalIdType
import dev.danya.tastebuds.core.catalog.sources.FoundMedia
import org.flywaydb.core.Flyway
import org.jooq.DSLContext
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.core.io.ByteArrayResource
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.ActiveProfiles
import java.net.URI
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import javax.sql.DataSource
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration::class)
internal class StarterCatalogTest(
    @Autowired private val store: MediaStore,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val dataSource: DataSource,
    @Autowired private val database: DSLContext,
    @Autowired private val flyway: Flyway,
) {
    @BeforeEach
    fun clear() {
        listOf("media_entry", "media_mention", "media", "starter_catalog").forEach { jdbc.sql("delete from $it").update() }
    }

    private fun load(vararg lines: String) = load(StarterCatalog(ByteArrayResource(lines.joinToString("\n", postfix = "\n").toByteArray())))

    private fun load(catalog: StarterCatalog = StarterCatalog()) = dataSource.connection.use(catalog::load)

    private fun search(text: String) = store.search(SearchText(text), MediaKind.entries.toSet(), after = null, size = 20).map { it.media }

    private data class Details(
        val title: String,
        val year: Int?,
        val creators: String,
        val description: String?,
        val tags: String,
        val cover: String?,
    )

    private fun details(text: String = "") =
        jdbc
            .sql(
                "select title, year, creators::text as creators, description, tags::text as tags, cover_url as cover from media" +
                    " where search_title = :title or :title = ''",
            ).param("title", text)
            .query(Details::class.java)
            .single()

    /** An answer to a search that finds the same film. */
    private val live =
        FoundMedia(ExternalId(ExternalIdType.ANILIST, "199"), MediaKind.ANIME, "Sen to Chihiro", 2002, listOf("Hayao Miyazaki"), 90).copy(
            otherTitles = listOf("Spirited Away"),
            description = "A girl works for a witch",
            tags = listOf("fantasy", "adventure", "drama"),
            coverUrl = "https://s4.anilist.co/199.jpg",
        )

    private fun find(media: FoundMedia) = MediaWriter(database).write(listOf(media))

    private fun count(table: String) = jdbc.sql("select count(*) from $table").query(Int::class.javaObjectType).single()

    @Test
    fun `after a start the works that everybody knows come first, and every kind has some`() {
        flyway.migrate()

        val searches = listOf("dune", "home", "breaking bad", "bohemian rhapsody", "moonlight sonata", "spirited away")
        assertEquals(
            listOf("Dune", "Home", "Breaking Bad", "Bohemian Rhapsody", "Piano Sonata No. 14", "Spirited Away"),
            searches.map { search(it).first().title },
        )
        val kinds = jdbc.sql("select distinct kind from media").query(String::class.java).set()
        assertEquals(MediaKind.entries.map { it.name }.toSet(), kinds)
    }

    @Test
    fun `covers come only from the servers that the app may load pictures from`() {
        load()

        val covers = jdbc.sql("select cover_url from media where cover_url is not null").query(String::class.java).list()

        assertEquals(
            setOf("covers.openlibrary.org", "coverartarchive.org", "s4.anilist.co", "upload.wikimedia.org"),
            covers.map { URI(it).host }.toSet(),
        )
    }

    @Test
    fun `two pods that load at once, and every later load, leave one row for each work`() {
        val loaded =
            Executors.newVirtualThreadPerTaskExecutor().use { threads ->
                threads.invokeAll(List(2) { Callable { load() } }).map { it.get() }
            }

        assertEquals(0, loaded.min())
        assertEquals(loaded.max(), count("media"))
        assertEquals(0, load())
        assertEquals(loaded.max(), count("media"))
    }

    @Test
    fun `a newer file adds and updates works and removes none`() {
        load(
            """{"id": "Q1", "kind": "BOOK", "title": "Doon", "links": 90}""",
            """{"id": "Q2", "kind": "FILM", "title": "Gone", "links": 9}""",
        )
        val book = search("doon").single()

        load(
            """{"id": "Q1", "kind": "BOOK", "title": "Dune", "links": 90}""",
            """{"id": "Q3", "kind": "FILM", "title": "New", "links": 9}""",
        )

        assertEquals(listOf(book.copy(title = "Dune")), search("dune"))
        assertEquals(listOf("Gone", "New"), listOf("gone", "new").flatMap(::search).map { it.title })
        assertEquals(3, count("media"))
    }

    @Test
    fun `a newer file replaces all that it says about a work, also with nothing, and an earlier one can come back`() {
        val first =
            """{"id": "Q1", "kind": "BOOK", "title": "Dune", "links": 90, "year": 1965, "creators": ["Frank Herbert"], """ +
                """"description": "A novel", "tags": ["desert", "silly"], "cover": "https://covers.openlibrary.org/b/id/1-M.jpg"}"""
        load(first)
        val all = Details("Dune", 1965, "{\"Frank Herbert\"}", "A novel", "{desert,silly}", "https://covers.openlibrary.org/b/id/1-M.jpg")
        assertEquals(all, details())

        load("""{"id": "Q1", "kind": "BOOK", "title": "Dune", "links": 90, "tags": ["desert"]}""")
        assertEquals(Details("Dune", year = null, creators = "{}", description = null, tags = "{desert}", cover = null), details())

        load(first)
        assertEquals(all, details())
    }

    @Test
    fun `what searches find joins the work, and other sources add only what the file leaves out`() {
        load(
            """{"id": "Q155653", "kind": "ANIME", "title": "Spirited Away", "year": 2001, "links": 110, """ +
                """"description": "2001 film", "tags": ["bathhouse"], "ids": {"ANILIST": ["199"]}}""",
        )

        find(live.copy(id = ExternalId(ExternalIdType.WIKIDATA, "Q155653"), coverUrl = "https://upload.wikimedia.org/logo.png"))
        assertEquals(Details("Spirited Away", 2001, "{}", "2001 film", "{bathhouse}", cover = null), details())

        find(live)
        assertEquals(Details("Spirited Away", 2001, "{\"Hayao Miyazaki\"}", "2001 film", "{bathhouse}", live.coverUrl), details())
    }

    @Test
    fun `the file replaces what searches found before, and the sources can correct what it no longer has`() {
        find(live)
        val id = search("sen to chihiro").single().id

        load(
            """{"id": "Q155653", "kind": "ANIME", "title": "Spirited Away", "links": 110, "tags": ["bathhouse"], """ +
                """"ids": {"ANILIST": ["199"]}}""",
        )
        assertEquals(
            Details("Spirited Away", year = null, creators = "{}", description = null, tags = "{bathhouse}", cover = live.coverUrl),
            details(),
        )

        load("""{"id": "Q1", "kind": "BOOK", "title": "Dune", "links": 90}""")
        find(live.copy(id = ExternalId(ExternalIdType.WIKIDATA, "Q155653"), title = "Spirited Away (film)", tags = listOf("adventure")))
        assertEquals("{adventure}", details("spirited away film").tags)
        assertEquals(id, search("spirited away film").single().id)
    }

    @Test
    fun `a cover that Wikidata gave a search goes when the file leaves it out`() {
        find(live.copy(id = ExternalId(ExternalIdType.WIKIDATA, "Q1"), coverUrl = "https://upload.wikimedia.org/advert.jpg"))

        load("""{"id": "Q1", "kind": "ANIME", "title": "Spirited Away", "links": 110}""")

        assertEquals(null, details().cover)
    }

    @Test
    fun `a broken line stops the load by its number, and nothing is stored`() {
        val good = """{"id": "Q1", "kind": "BOOK", "title": "Dune", "links": 90}"""
        val broken =
            listOf(
                """{"id": "Q2", "kind": "BOOK", "ti""",
                """{"id": "Q2", "kind": "BOOK", "links": 5}""",
                """{"id": "Q2", "kind": "BOOK", "title": " ", "links": 5}""",
                """{"id": "Q2", "kind": "CLOTH", "title": "Dune", "links": 5}""",
                """{"id": "tt2", "kind": "BOOK", "title": "Dune", "links": 5}""",
                """{"id": "Q2", "kind": "FILM", "title": "Dune", "links": 5, "tmdb": "438631"}""",
                "",
            )

        broken.forEach { line ->
            val problem = assertFailsWith<IllegalStateException>(line) { load(good, line, good) }
            assertContains(problem.message.orEmpty(), "Line 2 of ")
        }

        assertEquals(0, count("media"))
        assertEquals(1, load(good), "the broken files don't count as loaded")
    }
}
