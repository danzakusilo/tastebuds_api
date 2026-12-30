package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.catalog.sources.isSendable
import org.springframework.boot.context.properties.ConfigurationProperties
import java.net.URI

/** Where the posters of films and series come from. Not a data class, because its toString would show the key. */
@ConfigurationProperties("tastebuds.tmdb")
class TmdbProperties(
    accessToken: String?,
    val url: URI,
) {
    /** Null when there is none, and then we don't use TMDB. */
    internal val accessToken = keyOrNull("tastebuds.tmdb.access-token", accessToken)
}

/** Where the covers of games come from. Not a data class, because its toString would show the key. */
@ConfigurationProperties("tastebuds.igdb")
class IgdbProperties(
    clientId: String?,
    clientSecret: String?,
    val url: URI,
    val tokenUrl: URI,
) {
    /** Null when there is none, and then we don't use IGDB. */
    internal val clientId = keyOrNull("tastebuds.igdb.client-id", clientId)
    internal val clientSecret = keyOrNull("tastebuds.igdb.client-secret", clientSecret)

    init {
        require((this.clientId == null) == (this.clientSecret == null)) {
            "tastebuds.igdb.client-id and tastebuds.igdb.client-secret belong together, and only one of them is set"
        }
    }
}

private fun keyOrNull(
    name: String,
    value: String?,
): String? {
    val key = value?.trim()?.ifEmpty { null } ?: return null
    require(isSendable(key)) { "$name has characters that no key has" }
    return key
}
