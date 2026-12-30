package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.catalog.sources.AniList
import dev.danya.tastebuds.core.catalog.sources.MusicBrainz
import dev.danya.tastebuds.core.catalog.sources.OpenLibrary
import dev.danya.tastebuds.core.catalog.sources.SourceClient
import dev.danya.tastebuds.core.catalog.sources.Wikidata
import dev.danya.tastebuds.core.platform.ConditionalOnRole
import dev.danya.tastebuds.core.platform.Role
import io.micrometer.observation.ObservationRegistry
import org.jooq.DSLContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.core.StringRedisTemplate

@Configuration(proxyBeanMethods = false)
@ConditionalOnRole(Role.API)
internal class CatalogConfiguration {
    @Bean
    fun sourceClient(properties: CatalogProperties) = SourceClient(properties.userAgent)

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
        val budget = RedisRequestBudget(redis)
        val sources =
            listOf(
                Wikidata(client, addresses.wikidata, budget, properties.wikidataRequestsPerMinute),
                AniList(client, addresses.aniList, budget),
                OpenLibrary(client, addresses.openLibrary, budget),
                MusicBrainz(client, addresses.musicBrainz, budget),
            )
        return MediaSources(sources, store, budget, properties.sourcesTimeout, observations)
    }

    @Bean
    fun mediaSearch(
        sources: MediaSources,
        store: MediaStore,
    ) = MediaSearch(sources, store)
}
