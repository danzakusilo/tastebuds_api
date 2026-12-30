package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.TestcontainersConfiguration
import dev.danya.tastebuds.core.catalog.sources.ExternalId
import dev.danya.tastebuds.core.catalog.sources.ExternalIdType
import dev.danya.tastebuds.core.catalog.sources.Found
import dev.danya.tastebuds.core.catalog.sources.FoundMedia
import dev.danya.tastebuds.core.catalog.sources.MediaSource
import dev.danya.tastebuds.core.catalog.sources.SourceGuard
import io.micrometer.observation.ObservationRegistry
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.test.context.ActiveProfiles
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration::class)
internal class AskingSourcesTest(
    @Autowired private val store: MediaStore,
) {
    private class Source(
        override val name: String,
        private val find: () -> List<FoundMedia>,
    ) : MediaSource {
        override val limit = RequestLimit(10, Duration.ofMinutes(1))
        override val requestsPerSearch = 3
        override val guard = SourceGuard(1)

        override fun requests(
            text: SearchText,
            kinds: Set<MediaKind>,
        ) = listOf(kinds)

        override fun search(
            text: SearchText,
            kinds: Set<MediaKind>,
        ) = Found(find(), isCutOff = false)
    }

    private val nothing = Source("empty") { emptyList() }
    private val broken = Source("broken") { throw StackOverflowError() }

    private fun search(
        text: String,
        vararg sources: MediaSource,
        budget: RequestBudget = RequestBudget { _, _ -> BudgetAnswer.Granted },
        afterwards: () -> Unit = {},
    ) = MediaSources(sources.toList(), store, budget, Duration.ofSeconds(5), ObservationRegistry.NOOP).use {
        MediaSearch(
            it,
            store,
        ).search(SearchText(text), setOf(MediaKind.ANIME), null, SearchCaller(UUID.randomUUID(), "ip")).also { afterwards() }
    }

    @Test
    fun `even an error in one source leaves the search with the others`() {
        val id = ExternalId(ExternalIdType.ANILIST, "asking-1")
        val fine = Source("fine") { listOf(FoundMedia(id, MediaKind.ANIME, "Unharmed", null, emptyList(), popularity = 0)) }

        val page = search("unharmed", broken, fine, Source("odd") { error("unexpected") })

        assertEquals(listOf("Unharmed"), page.items.map { it.title })
    }

    @Test
    fun `nobody waits for the sources when a famous work has such a title, but their answers are stored`() {
        fun anime(
            title: String,
            popularity: Int,
        ) = FoundMedia(ExternalId(ExternalIdType.ANILIST, title), MediaKind.ANIME, title, null, emptyList(), popularity)
        search("clockwork", Source("first") { listOf(anime("Clockwork Lighthouse", popularity = 50), anime("Obscure Lighthouse", 49)) })
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val slow =
            Source("slow") {
                asked.countDown()
                assertTrue(answer.await(4, TimeUnit.SECONDS), "the search waited for this answer")
                listOf(anime("Clockwork Lightship", 10))
            }

        // The threads of the sources are awaited when the search is over, so the latch has to open before that.
        val page =
            search("clockwork lighth", slow, broken) {
                asked.await(4, TimeUnit.SECONDS)
                answer.countDown()
            }

        assertEquals(listOf("Clockwork Lighthouse"), page.items.map { it.title })
        assertEquals(listOf("Clockwork Lightship"), search("clockwork lightship").items.map { it.title })
        // Of this one nobody can say whether it is meant, so the search waits.
        val better = Source("better") { listOf(anime("Obscure Lighthouse Keeper", 80)) }
        assertEquals(listOf("Obscure Lighthouse Keeper", "Obscure Lighthouse"), search("obscure", better).items.map { it.title })
    }

    @Test
    fun `nothing is found only when every source has said so`() {
        assertEquals(emptyList(), search("nowhere to be found", nothing).items)

        assertFailsWith<SourcesUnavailable> { search("nowhere to be found", nothing, broken) }
        // It is remembered that this source has nothing, but the others can't be asked now.
        assertFailsWith<SourcesUnavailable> {
            search("nowhere to be found", nothing, broken, budget = {
                _,
                _,
                ->
                BudgetAnswer.Unavailable
            })
        }
        assertEquals(emptyList(), search("nowhere to be found", nothing, budget = { _, _ -> BudgetAnswer.Unavailable }).items)
    }

    @Test
    fun `one address gets half of what a source allows, in whole searches, and is told when it can ask again`() {
        val limits = mutableMapOf<String, RequestLimit>()
        val budget =
            RequestBudget { _, asked ->
                limits += asked
                if ("address:ip:empty" in
                    asked
                ) {
                    BudgetAnswer.Refused("address:ip:empty", Duration.ofMillis(4_200))
                } else {
                    BudgetAnswer.Granted
                }
            }

        val refusal = assertFailsWith<TooManySearches> { search("half of it", nothing, budget = budget) }

        assertEquals("5", refusal.headers.getFirst(HttpHeaders.RETRY_AFTER))
        assertEquals(RequestLimit(6, Duration.ofMinutes(1)), limits["address:ip:empty"])
        assertEquals(nothing.limit, limits["empty"])
    }
}
