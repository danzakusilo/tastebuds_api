package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.TestcontainersConfiguration
import dev.danya.tastebuds.core.catalog.sources.ExternalId
import dev.danya.tastebuds.core.catalog.sources.ExternalIdType
import dev.danya.tastebuds.core.catalog.sources.FoundMedia
import dev.danya.tastebuds.core.catalog.sources.MediaSource
import dev.danya.tastebuds.core.catalog.sources.SourceGuard
import io.micrometer.observation.ObservationRegistry
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.ActiveProfiles
import java.time.Duration
import java.util.UUID
import kotlin.test.assertEquals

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
        override val guard = SourceGuard(1)

        override fun requests(
            text: SearchText,
            kinds: Set<MediaKind>,
        ) = listOf(kinds)

        override fun search(
            text: SearchText,
            kinds: Set<MediaKind>,
        ) = find()
    }

    @Test
    fun `even an error in one source leaves the search with the others`() {
        val found =
            FoundMedia(ExternalId(ExternalIdType.ANILIST, "asking-1"), MediaKind.ANIME, "Unharmed", null, emptyList(), popularity = 0)
        val sources =
            listOf(Source("broken") { throw StackOverflowError() }, Source("fine") { listOf(found) }, Source("odd") { error("unexpected") })

        val page =
            MediaSources(sources, store, { _, _, _ -> true }, Duration.ofSeconds(5), ObservationRegistry.NOOP).use {
                MediaSearch(it, store).search(SearchText("unharmed"), setOf(MediaKind.ANIME), null, SearchCaller(UUID.randomUUID(), "ip"))
            }

        assertEquals(listOf("Unharmed"), page.items.map { it.title })
    }
}
