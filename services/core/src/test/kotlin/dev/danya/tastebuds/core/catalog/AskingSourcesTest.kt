package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.TestcontainersConfiguration
import dev.danya.tastebuds.core.catalog.sources.ExternalId
import dev.danya.tastebuds.core.catalog.sources.ExternalIdType
import dev.danya.tastebuds.core.catalog.sources.Found
import dev.danya.tastebuds.core.catalog.sources.FoundMedia
import dev.danya.tastebuds.core.catalog.sources.MediaSource
import dev.danya.tastebuds.core.catalog.sources.SourceGuard
import dev.danya.tastebuds.core.platform.ClientAddress
import io.micrometer.observation.ObservationRegistry
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.test.context.ActiveProfiles
import java.net.URI
import java.time.Duration
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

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
    ) = MediaSources(sources.toList(), store, budget, PER_DAY, Duration.ofSeconds(5), ObservationRegistry.NOOP).use {
        MediaSearch(it, store).search(SearchText(text), setOf(MediaKind.ANIME), null, SearchCaller(UUID.randomUUID(), addresses))
    }

    @Test
    fun `even an error in one source leaves the search with the others`() {
        val id = ExternalId(ExternalIdType.ANILIST, "asking-1")
        val fine = Source("fine") { listOf(FoundMedia(id, MediaKind.ANIME, "Unharmed", null, emptyList(), popularity = 0)) }

        val page = search("unharmed", broken, fine, Source("odd") { error("unexpected") })

        assertEquals(listOf("Unharmed"), page.items.map { it.title })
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
        val budget = RefusingBudget("address:ip:empty")

        val refusal = assertFailsWith<TooManySearches> { search("half of it", nothing, budget = budget) }

        assertEquals("5", refusal.headers.getFirst(HttpHeaders.RETRY_AFTER))
        assertEquals(RequestLimit(6, Duration.ofMinutes(1)), budget.limits["address:ip:empty"])
        assertEquals(nothing.limit, budget.limits["empty"])
    }

    @Test
    fun `an address has a limit for the day, and the network around it four times every limit of an address`() {
        val typeOfTheDay = URI("urn:tastebuds:daily-search-limit")
        mapOf("day:ip" to typeOfTheDay, "day:network" to typeOfTheDay, "address:network" to null, "address:network:empty" to null)
            .forEach { (name, type) ->
                val refusal = assertFailsWith<TooManySearches>(name) { search("refused by $name", nothing, budget = RefusingBudget(name)) }
                assertEquals(type, refusal.body.type.takeIf { it != URI("about:blank") }, name)
            }
        val budget = RefusingBudget(null)
        search("allowed", nothing, budget = budget)

        assertEquals(RequestLimit(PER_DAY, Duration.ofDays(1)), budget.limits["day:ip"])
        listOf("day:ip" to "day:network", "address:ip" to "address:network", "address:ip:empty" to "address:network:empty")
            .forEach { (address, network) -> assertEquals(budget.limits.getValue(address) * 4, budget.limits[network], network) }
    }

    /** Refuses as soon as the budget called [name] is asked for. */
    private class RefusingBudget(
        private val name: String?,
    ) : RequestBudget {
        val limits = mutableMapOf<String, RequestLimit>()

        override fun take(
            requests: Int,
            limits: Map<String, RequestLimit>,
        ): BudgetAnswer {
            this.limits += limits
            return if (name != null && name in limits) BudgetAnswer.Refused(name, Duration.ofMillis(4_200)) else BudgetAnswer.Granted
        }
    }

    private companion object {
        const val PER_DAY = 1_000
        val addresses = listOf(ClientAddress("ip", clients = 1), ClientAddress("network", clients = 4))
    }
}
