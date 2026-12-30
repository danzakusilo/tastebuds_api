package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.TestcontainersConfiguration
import dev.danya.tastebuds.core.catalog.sources.ExternalId
import dev.danya.tastebuds.core.catalog.sources.ExternalIdType
import dev.danya.tastebuds.core.catalog.sources.Found
import dev.danya.tastebuds.core.catalog.sources.FoundMedia
import dev.danya.tastebuds.core.catalog.sources.MediaSource
import dev.danya.tastebuds.core.catalog.sources.SourceGuard
import dev.danya.tastebuds.core.platform.RequestLimit
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.ActiveProfiles
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What is stored for what the sources find, and in which order a search shows it. */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration::class)
internal class MediaStoreTest(
    @Autowired private val store: MediaStore,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val dataSource: DataSource,
) {
    private object AnySource : MediaSource {
        override val name = "any"
        override val limit = RequestLimit(1, Duration.ofMinutes(1))
        override val guard = SourceGuard(1)

        override fun requests(
            text: SearchText,
            kinds: Set<MediaKind>,
        ) = listOf(kinds)

        override fun search(
            text: SearchText,
            kinds: Set<MediaKind>,
        ) = nothing
    }

    private companion object {
        val nothing = Found(emptyList(), isCutOff = false)
    }

    private val everyKind = MediaKind.entries.toSet()

    @BeforeEach
    fun clear() {
        jdbc.sql("delete from media_entry").update()
        jdbc.sql("delete from media_mention").update()
        jdbc.sql("delete from media").update()
        jdbc.sql("delete from answered_search").update()
    }

    private fun save(vararg found: FoundMedia) =
        store.save(SourceRequest(AnySource, everyKind, SearchText("any")), Found(found.toList(), isCutOff = false))

    private fun search(text: String) = store.search(SearchText(text), everyKind, after = null, size = 100).map { it.media }

    private fun titles(text: String) = search(text).map { it.title }

    private fun media(
        title: String,
        popularity: Int = 0,
        id: ExternalId = anilist(title),
    ) = FoundMedia(id, MediaKind.ANIME, title, year = null, creators = emptyList(), popularity = popularity)

    private fun book(
        id: ExternalId,
        title: String,
        year: Int? = 1965,
        vararg otherIds: ExternalId,
    ) = FoundMedia(id, MediaKind.BOOK, title, year, creators = listOf("Frank Herbert"), popularity = 0, otherIds = otherIds.toSet())

    private fun anilist(value: String) = ExternalId(ExternalIdType.ANILIST, value)

    private fun wikidata(value: String) = ExternalId(ExternalIdType.WIKIDATA, value)

    private fun openLibrary(value: String) = ExternalId(ExternalIdType.OPEN_LIBRARY_WORK, value)

    /** The title of the work that a source gave each of its ids to. */
    private fun titlesByGivenId() =
        jdbc
            .sql("select e.external_id, m.title from media_entry e join media m on m.id = e.media_id")
            .query { row, _ -> row.getString(1) to row.getString(2) }
            .list()
            .toMap()

    @Test
    fun `a well-known exact title comes first and an obscure one only after well-known longer ones`() {
        save(
            media("Children of Dune", popularity = 65),
            media("Dune", popularity = 0),
            media("The Dune", popularity = 0),
            media("Dune", popularity = 82, id = anilist("known")),
            media("Dune: Part Two", popularity = 80),
            media("Dunes", popularity = 60),
            media("Arrakis", popularity = 10).copy(otherTitles = listOf("Dune")),
        )

        assertEquals(
            listOf("Dune", "Dune: Part Two", "Dune", "Children of Dune", "Arrakis", "Dunes", "The Dune"),
            titles("dune"),
        )
    }

    @Test
    fun `every word has to start a word of a title, a creator or the year`() {
        save(media("Mononoke Hime").copy(year = 1997, creators = listOf("Studio Ghibli"), otherTitles = listOf("Princess Mononoke")))

        listOf("princess mono", "mononoke ghibli", "hime 1997", "MONONOKÉ").forEach { assertEquals(1, search(it).size, it) }
        listOf("noke", "mononoke dune").forEach { assertEquals(0, search(it).size, it) }
    }

    @Test
    fun `wildcards, quotes and other scripts are ordinary text`() {
        save(
            media("100% Wolf"),
            media("1000 Wolves"),
            media("Snake_Eyes"),
            media("SnakeXEyes"),
            media("'; drop table media; --"),
            media("!!!"),
            media("Преступление и наказание"),
            media("進撃の巨人"),
        )

        assertEquals(listOf("100% Wolf", "1000 Wolves"), titles("100%").sorted())
        assertEquals(emptyList(), titles("%%"))
        assertEquals(emptyList(), titles("__"))
        assertEquals(listOf("Snake_Eyes"), titles("snake_eyes"))
        assertEquals(listOf("'; drop table media; --"), titles("'; drop table media; --"))
        assertEquals(listOf("!!!"), titles("!!"))
        assertEquals(listOf("Преступление и наказание"), titles("ПРЕСТУПЛЕНИЕ нак"))
        assertEquals(listOf("進撃の巨人"), titles("巨人"))
    }

    @Test
    fun `Dune Messiah stays its own book although the Wikidata item of Dune lists its id, whoever answers first`() {
        val dune = book(openLibrary("OL893527W"), "Dune")
        val messiah = book(openLibrary("OL893461W"), "Dune Messiah", 1969)
        val item = book(wikidata("Q190192"), "Dune", 1965, dune.id, messiah.id)

        listOf(listOf(dune, messiah, item), listOf(item, messiah, dune), listOf(messiah, item, dune)).forEach { order ->
            clear()
            order.forEach { save(it) }

            assertEquals(
                mapOf("OL893527W" to "Dune", "Q190192" to "Dune", "OL893461W" to "Dune Messiah"),
                titlesByGivenId(),
                "first ${order.first().id.value}",
            )
            assertEquals(2, search("dune").size)
        }
    }

    @Test
    fun `an item with many foreign ids changes none of the works that have them`() {
        val books = (1..30).map { book(openLibrary("OL${it}W"), "Book $it", 1900 + it) }
        save(*books.toTypedArray())
        val before = search("frank herbert")

        save(book(wikidata("Q666"), "Swallows everything", 1965, *books.map { it.id }.toTypedArray()).copy(popularity = 100))

        assertEquals(before.toSet(), search("book").toSet())
        assertEquals(1, search("swallows").size)
        assertEquals(31, search("frank herbert").size)
    }

    @Test
    fun `the same kind, title, year and author is the same book, and any difference makes it another one`() {
        val book = book(openLibrary("OL1W"), "The Sparrow", 1996).copy(creators = listOf("Mary Doria Russell"))
        save(book)

        save(book.copy(id = wikidata("Q1"), title = "the sparrow", creators = listOf("Somebody", "MARY DORIA RUSSELL")))
        assertEquals(1, search("the sparrow").size)

        val others =
            listOf(
                book.copy(kind = MediaKind.MUSIC_ALBUM),
                book.copy(title = "The Sparrow II"),
                book.copy(year = 1997),
                book.copy(year = null),
                book.copy(creators = listOf("Ivan Turgenev")),
                book.copy(creators = emptyList()),
            )
        others.forEachIndexed { index, other -> save(other.copy(id = wikidata("Q1$index"))) }
        assertEquals(1 + others.size, search("the sparrow").size)
    }

    @Test
    fun `an item with the ids and titles of many works doesn't collect them when they arrive later`() {
        val books = (1..30).map { book(openLibrary("OL${it}W"), "Book $it", 1900 + it) }
        save(
            book(
                wikidata("Q666"),
                "Collects everything",
                1965,
                *books.map { it.id }.toTypedArray(),
            ).copy(otherTitles = books.map { it.title }),
        )

        books.forEach { save(it) }

        assertEquals(30, titlesByGivenId().filterKeys { it.startsWith("OL") }.size)
        // One of them can be the same work as the item, for all we know. The others are not.
        assertEquals(29, titlesByGivenId().values.count { it.startsWith("Book") })
    }

    @Test
    fun `another source fills what is empty and changes nothing that is there`() {
        save(book(openLibrary("OL1W"), "Dune", year = null).copy(tags = listOf("sand")))
        val before = search("dune").single()

        save(
            book(wikidata("Q1"), "Dune (novel)", 1965, openLibrary("OL1W")).copy(
                kind = MediaKind.MUSIC_WORK,
                creators = listOf("Somebody else"),
                otherTitles = listOf("Dune", "Дюна"),
                description = "A novel",
                tags = listOf("science fiction"),
            ),
        )

        assertEquals(before.copy(year = 1965), search("дюна").single())
        val stored = jdbc.sql("select description, tags::text as tags from media").query { row, _ -> row.getString(1) to row.getString(2) }
        assertEquals("A novel" to "{sand}", stored.single())
    }

    @Test
    fun `the source that describes a work can correct everything`() {
        val wrong =
            book(
                openLibrary("OL1W"),
                "Doon",
                1956,
            ).copy(otherTitles = listOf("Sandworms"), popularity = 90, tags = listOf("cooking", "gardening"))
        save(wrong)
        save(book(wikidata("Q1"), "Doon", 1965, openLibrary("OL1W")).copy(otherTitles = listOf("Дюна"), popularity = 20))
        val id = search("sandworms").single().id

        val right =
            book(openLibrary("OL1W"), "Dune", 1965).copy(
                kind = MediaKind.MUSIC_WORK,
                creators = listOf("F. Herbert"),
                popularity = 50,
                tags = listOf("deserts"),
                coverUrl = "https://covers.openlibrary.org/b/id/1-M.jpg",
            )
        save(right)

        val corrected = search("dune").single()
        assertEquals(MediaSummary(id, MediaKind.MUSIC_WORK, "Dune", 1965, listOf("F. Herbert"), right.coverUrl), corrected)
        assertEquals(emptyList(), search("sandworms"), "its old titles are gone")
        assertEquals(listOf(corrected), search("дюна"), "those of the other source are not")
        val stored = jdbc.sql("select popularity, tags::text from media").query { row, _ -> row.getInt(1) to row.getString(2) }
        assertEquals(50 to "{deserts}", stored.single())
    }

    @Test
    fun `an item that fits several works joins the oldest and leaves the others alone`() {
        val (one, two) = media("One Piece", id = anilist("1")) to media("One Piece", id = anilist("2"))
        save(one)
        val oldest = search("one piece").single().id
        save(two)

        save(media("One Piece", id = wikidata("Q1")).copy(otherIds = setOf(one.id, two.id), year = 1999))

        val (withYear, without) = search("one piece").partition { it.year == 1999 }
        assertEquals(oldest, withYear.single().id)
        assertEquals(1, without.size)
    }

    @Test
    fun `two Wikidata items stay two works, even when they have the same title and list the same id`() {
        val shared = setOf(anilist("16498"))

        save(media("Titan", id = wikidata("Q1")).copy(otherIds = shared), media("Titan", id = wikidata("Q2")).copy(otherIds = shared))

        assertEquals(2, search("titan").size)
    }

    @Test
    fun `searches that store the same works at the same moment leave one row each`() {
        val works = (1..30).map { media("Parallel $it") }
        val start = CountDownLatch(1)

        val saved: List<Future<*>> =
            Executors.newVirtualThreadPerTaskExecutor().use { threads ->
                (1..8)
                    .map {
                        threads.submit {
                            start.await()
                            save(*works.shuffled().toTypedArray())
                        }
                    }.also { start.countDown() }
            }

        saved.forEach { it.get() }
        assertEquals(30, search("parallel").size)
    }

    @Test
    fun `nonsense from a source is cleaned, cut to size or left out`() {
        save(
            media("Bad\u0000Ti\u202Etle\u200B", id = anilist("1"))
                .copy(creators = listOf("A\u0085B\u2066"), description = "\uFEFFfine", coverUrl = "javascript:alert(1)"),
            media("Long " + "y".repeat(10_000), id = anilist("2")),
            media("Bad id", id = anilist("3\u0000")),
            media("\u202E\u0000", id = anilist("4")),
            media("می\u200Cخواهم", id = anilist("5")),
        )

        val bad = search("bad").single()
        assertEquals(listOf("Bad Title", listOf("A B"), null), listOf(bad.title, bad.creators, bad.coverUrl))
        assertEquals(
            "fine",
            jdbc
                .sql("select description from media where id = ?")
                .param(bad.id)
                .query(String::class.java)
                .single(),
        )
        assertTrue(search("long").single().title.length <= 300)
        assertEquals("می\u200Cخواهم", search("خواهم").single().title, "Persian needs its joiners")
        assertEquals(3, jdbc.sql("select count(*) from media").query(Int::class.java).single())
    }

    @Test
    fun `a common word shows the best known of its many works, and those with exactly this title`() {
        val works = (1..1_100).map { media("Common $it", popularity = if (it == 1_100) 90 else it % 50) }
        save(*works.toTypedArray())

        save(media("Common", popularity = 0))

        assertEquals(listOf("Common 1100", "Common"), titles("common").take(2))
    }

    @Test
    fun `writers that wait for their turn leave the connections to those who search`() {
        save(media("Findable"))
        val writers = Executors.newVirtualThreadPerTaskExecutor()
        dataSource.connection.use { other ->
            other.autoCommit = false
            other.prepareStatement("select pg_advisory_xact_lock(${MediaStore.WRITER_LOCK})").use { it.execute() }
            repeat(30) { writers.submit { save(media("Waiting $it")) } }
            Thread.sleep(300)

            assertEquals(1, search("findable").size)

            other.rollback()
        }
        writers.close()
        assertEquals(30, search("waiting").size)
    }

    @Test
    fun `an answered search is remembered for a day, and for fewer kinds only when it was complete`() {
        val request = SourceRequest(AnySource, everyKind, SearchText("old"))
        store.save(request, nothing)
        assertEquals(setOf(request), store.answered(listOf(request)))
        val fewerKinds = SourceRequest(AnySource, setOf(MediaKind.FILM), SearchText("Old!"))
        assertEquals(setOf(fewerKinds), store.answered(listOf(fewerKinds, SourceRequest(AnySource, everyKind, SearchText("older")))))
        val cutOff = SourceRequest(AnySource, everyKind, SearchText("love"))
        store.save(cutOff, Found(emptyList(), isCutOff = true))
        val films = SourceRequest(AnySource, setOf(MediaKind.FILM), SearchText("love"))
        assertEquals(setOf(cutOff), store.answered(listOf(cutOff, films)))
        store.save(SourceRequest(AnySource, setOf(MediaKind.FILM), SearchText("film")), nothing)
        assertEquals(emptySet(), store.answered(listOf(SourceRequest(AnySource, everyKind, SearchText("film")))))

        jdbc.sql("update answered_search set answered_at = now() - interval '25 hours'").update()

        assertEquals(emptySet(), store.answered(listOf(request)))
        save()
        assertEquals(1, jdbc.sql("select count(*) from answered_search").query(Int::class.java).single(), "the old one is deleted")
    }
}
