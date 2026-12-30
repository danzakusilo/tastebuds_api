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

        assertEquals(count("media_entry"), loaded.max())
        assertEquals(0, loaded.min())
        assertEquals(0, load())
        assertEquals(count("media_entry"), loaded.max())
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
    fun `what a search finds later joins the work, and its few genres don't replace the many tags`() {
        load(
            """{"id": "Q155653", "kind": "ANIME", "title": "Spirited Away", "year": 2001, "links": 110, """ +
                """"tags": ["fantasy", "bathhouse", "Japan"], "ids": {"ANILIST": ["199"]}, "titles": ["千と千尋の神隠し"]}""",
        )
        val stored = search("spirited away").single()

        val live =
            FoundMedia(ExternalId(ExternalIdType.ANILIST, "199"), MediaKind.ANIME, "Spirited Away", 2001, listOf("Hayao Miyazaki"), 90)
        MediaWriter(database).write(listOf(live.copy(tags = listOf("adventure"))))
        MediaWriter(database).write(listOf(live.copy(id = ExternalId(ExternalIdType.WIKIDATA, "Q155653"), tags = listOf("adventure"))))

        assertEquals(listOf(stored.copy(creators = listOf("Hayao Miyazaki"))), search("spirited away"))
        assertEquals(1, count("media"))
        assertEquals("{fantasy,bathhouse,Japan}", jdbc.sql("select tags::text from media").query(String::class.java).single())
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
