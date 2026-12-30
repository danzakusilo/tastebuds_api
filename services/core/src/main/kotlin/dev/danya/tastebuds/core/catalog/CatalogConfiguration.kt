package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.catalog.sources.AniList
import dev.danya.tastebuds.core.catalog.sources.MusicBrainz
import dev.danya.tastebuds.core.catalog.sources.OpenLibrary
import dev.danya.tastebuds.core.catalog.sources.SourceClient
import dev.danya.tastebuds.core.catalog.sources.Wikidata
import dev.danya.tastebuds.core.platform.ConditionalOnRole
import dev.danya.tastebuds.core.platform.RedisRequestBudget
import dev.danya.tastebuds.core.platform.Role
import io.micrometer.observation.ObservationRegistry
import org.jooq.DSLContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.core.StringRedisTemplate

@Configuration(proxyBeanMethods = false)
internal class SourceClientConfiguration {
    /** For the searches of the api and for the covers that the worker fetches. */
    @Bean
    fun sourceClient(properties: CatalogProperties) = SourceClient(properties.userAgent)
}

@Configuration(proxyBeanMethods = false)
@ConditionalOnRole(Role.API)
internal class CatalogConfiguration {
    @Bean
    fun starterCatalog() = StarterCatalog()

    @Bean
    fun mediaStore(database: DSLContext) = MediaStore(database)

    @Bean
    fun mediaSources(
        client: SourceClient,
        properties: CatalogProperties,
        redis: StringRedisTemplate,
        store: MediaStore,
        observations: ObservationRegistry,
    ): MediaSources {
        val addresses = properties.sources
        val sources =
            listOf(
                Wikidata(client, addresses.wikidata, properties.wikidataRequestsPerMinute),
                AniList(client, addresses.aniList),
                OpenLibrary(client, addresses.openLibrary),
                MusicBrainz(client, addresses.musicBrainz),
            )
        return MediaSources(
            sources,
            store,
            RedisRequestBudget(redis, "catalog"),
            RedisSearchesUnderWay(redis),
            properties.newSearchesPerAddressAndDay,
            properties.sourcesTimeout,
            observations,
        )
    }

    @Bean
    fun mediaSearch(
        sources: MediaSources,
        store: MediaStore,
    ) = MediaSearch(sources, store)
}
