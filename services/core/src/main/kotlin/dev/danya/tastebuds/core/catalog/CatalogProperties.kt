package dev.danya.tastebuds.core.catalog

import org.springframework.boot.context.properties.ConfigurationProperties
import java.net.URI
import java.time.Duration

@ConfigurationProperties("tastebuds.catalog")
data class CatalogProperties(
    /** The name that we send to the sources. An operator adds contact details, which the sources ask for. */
    val userAgent: String,
    /** How long a search waits for all sources together. */
    val sourcesTimeout: Duration,
    val sources: Sources,
) {
    data class Sources(
        val openLibrary: URI,
        val musicBrainz: URI,
        val aniList: URI,
        val wikidata: URI,
    )
}
