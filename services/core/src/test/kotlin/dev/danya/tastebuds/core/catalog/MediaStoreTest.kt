package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.TestcontainersConfiguration
import dev.danya.tastebuds.core.catalog.sources.ExternalId
import dev.danya.tastebuds.core.catalog.sources.ExternalIdType
import dev.danya.tastebuds.core.catalog.sources.FoundMedia
import dev.danya.tastebuds.core.catalog.sources.MediaSource
import dev.danya.tastebuds.core.catalog.sources.SourceGuard
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.ActiveProfiles
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** What is stored for what the sources find, and in which order a search shows it. */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration::class)
internal class MediaStoreTest(
    @Autowired private val store: MediaStore,
    @Autowired private val jdbc: JdbcClient,
) {
    private object AnySource : MediaSource {
        override val name = "any"
        override val guard = SourceGuard(1)

        override fun requests(kinds: Set<MediaKind>) = listOf(kinds)

        override fun search(
            text: SearchText,
            kinds: Set<MediaKind>,
        ) = emptyList<FoundMedia>()
    }

    private val everyKind = MediaKind.entries.toSet()

    @BeforeEach
    fun clear() {
        jdbc.sql("delete from media_external_id").update()
        jdbc.sql("delete from media").update()
        jdbc.sql("delete from answered_search").update()
    }

    private fun save(vararg found: FoundMedia) = store.save(SourceRequest(AnySource, everyKind, SearchText("any")), found.toList())

    private fun search(text: String) = store.search(SearchText(text), everyKind, after = null, size = 100).map { it.media }

    private fun titles(text: String) = search(text).map { it.title }

    private fun media(
        title: String,
        popularity: Int = 0,
        ids: Set<ExternalId> = setOf(anilist(title)),
    ) = FoundMedia(MediaKind.ANIME, title, year = null, creators = emptyList(), popularity = popularity, ids = ids)

    private fun anilist(value: String) = ExternalId(ExternalIdType.ANILIST, value)

    private fun wikidata(value: String) = ExternalId(ExternalIdType.WIKIDATA, value)

    @Test
    fun `a well-known exact title comes first and an obscure one only after well-known longer ones`() {
        save(
            media("Children of Dune", popularity = 65),
            media("Dune", popularity = 0),
            media("The Dune", popularity = 0),
            media("Dune", popularity = 82, ids = setOf(anilist("known"))),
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
        assertEquals(emptyList(), titles("||"))
    }

    @Test
    fun `a work that two sources know becomes one row through an id, and an equal title is not enough`() {
        val novel =
            media(
                "Dune",
                ids = setOf(ExternalId(ExternalIdType.OPEN_LIBRARY_WORK, "OL1W")),
            ).copy(kind = MediaKind.BOOK, tags = listOf("sand"))
        val otherNovel = novel.copy(ids = setOf(ExternalId(ExternalIdType.OPEN_LIBRARY_WORK, "OL2W")))
        val item =
            novel.copy(
                title = "Dune (novel)",
                year = 1965,
                popularity = 82,
                ids = novel.ids + wikidata("Q190192"),
                tags = listOf("science fiction"),
                preferred = true,
            )
        save(novel, otherNovel)
        val before = search("dune").map { it.id }.toSet()

        save(item)

        val (first, second) = search("dune")
        assertEquals(before, setOf(first.id, second.id))
        assertEquals(listOf("Dune (novel)", 1965), listOf(first.title, first.year))
        assertEquals(listOf("Dune", null), listOf(second.title, second.year))
        assertEquals(
            "{\"science fiction\",sand}",
            jdbc
                .sql("select tags::text from media where id = ?")
                .param(first.id)
                .query(String::class.java)
                .single(),
        )
    }

    @Test
    fun `what the best source says is replaced by itself but only completed by others`() {
        val ids = setOf(anilist("1"))
        save(media("Right", ids = ids).copy(preferred = true))
        save(media("Wrong", ids = ids).copy(year = 2001, creators = listOf("Somebody")))

        val completed = search("right").single()
        assertEquals(listOf("Right", 2001, listOf("Somebody")), listOf(completed.title, completed.year, completed.creators))
        assertEquals(completed.id, search("wrong").single().id)

        save(media("Corrected", ids = ids).copy(preferred = true))

        assertEquals("Corrected", search("right").single().title)
    }

    @Test
    fun `the best known of several entries for one work describes it`() {
        val season1 = media("Titan", popularity = 90).copy(preferred = true)
        val season2 = media("Titan Season 2", popularity = 80).copy(preferred = true)
        save(media("The Titan Series", popularity = 20, ids = season1.ids + season2.ids + wikidata("Q1")))

        save(season2, season1)

        assertEquals(listOf("Titan"), titles("titan"))
    }

    @Test
    fun `two rows that turn out to be one work keep both ids and show up once`() {
        val (one, two) = media("One Piece") to media("Wan Pisu")
        save(one)
        save(two)
        val (oneId, twoId) = search("one piece").single().id to search("wan pisu").single().id
        assertNotEquals(oneId, twoId)

        save(media("One Piece", ids = one.ids + two.ids + wikidata("Q2")))

        assertEquals(listOf(oneId), search("wan pisu").map { it.id })
        assertEquals(
            oneId.toString(),
            jdbc
                .sql("select merged_into::text from media where id = ?")
                .param(twoId)
                .query(String::class.java)
                .single(),
        )
        assertEquals(1, jdbc.sql("select count(distinct media_id) from media_external_id").query(Int::class.java).single())
        save(two)
        assertEquals(listOf(oneId), search("pisu").map { it.id })
    }

    @Test
    fun `two Wikidata items stay two works, even when they list the same id`() {
        val shared = anilist("16498")

        save(media("Titan", ids = setOf(wikidata("Q1"), shared)), media("Titan, season 1", ids = setOf(wikidata("Q2"), shared)))

        assertEquals(setOf("Titan", "Titan, season 1"), titles("titan").toSet())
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
            media("Bad\u0000Title", ids = setOf(anilist("1"))).copy(creators = listOf("A\u0007B"), coverUrl = "javascript:alert(1)"),
            media("Long " + "y".repeat(10_000), ids = setOf(anilist("2"))),
            media("Bad id", ids = setOf(anilist("3\u0000"))),
        )

        val bad = search("bad").single()
        assertEquals(listOf("Bad Title", listOf("A B"), null), listOf(bad.title, bad.creators, bad.coverUrl))
        assertTrue(search("long").single().title.length <= 300)
    }

    @Test
    fun `an answered search is remembered for a day and then forgotten`() {
        val request = SourceRequest(AnySource, everyKind, SearchText("old"))
        store.save(request, emptyList())
        assertEquals(setOf(request), store.answered(listOf(request)))

        jdbc.sql("update answered_search set answered_at = now() - interval '25 hours'").update()

        assertEquals(emptySet(), store.answered(listOf(request)))
        save()
        assertEquals(1, jdbc.sql("select count(*) from answered_search").query(Int::class.java).single(), "the old one is deleted")
    }
}
