package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.catalog.sources.Wikidata
import org.springframework.boot.context.properties.ConfigurationProperties
import java.net.URI
import java.time.Duration

@ConfigurationProperties("tastebuds.catalog")
data class CatalogProperties(
    /** The name that we send to the sources. An operator adds contact details, which the sources ask for. */
    val userAgent: String,
    /** How long a search waits for all sources together. */
    val sourcesTimeout: Duration,
    /** What Wikimedia allows this deployment, which depends on [userAgent]. One search takes 3. */
    val wikidataRequestsPerMinute: Int,
    val sources: Sources,
) {
    init {
        require(wikidataRequestsPerMinute >= Wikidata.REQUESTS_PER_SEARCH) {
            "tastebuds.catalog.wikidata-requests-per-minute must be at least ${Wikidata.REQUESTS_PER_SEARCH}"
        }
    }

    data class Sources(
        val openLibrary: URI,
        val musicBrainz: URI,
        val aniList: URI,
        val wikidata: URI,
    )
}
