package dev.danya.tastebuds.core.catalog.sources

import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import tools.jackson.databind.JsonNode
import java.net.URI
import java.time.Duration

/**
 * Posters of films and series, from https://developer.themoviedb.org. Its terms allow us only pictures, for 6 months, so
 * nothing else of its answers may be stored or shown.
 */
internal class Tmdb(
    private val client: SourceClient,
    private val address: URI,
    private val accessToken: String,
) : CoverSource {
    override val service = CoverService.TMDB
    override val idsPerRequest = 1

    /** With [interval], 15 requests a second. They allow about 40, and say that this can change. */
    override val requestsAtOnce = 5
    override val interval: Duration = Duration.ofMillis(334)

    override fun covers(ids: List<String>): Map<String, String> {
        val id = ids.single()
        val poster = work(id)?.let(::posterOf)
        return if (poster == null) emptyMap() else mapOf(id to poster)
    }

    /** Null when they don't know the id. */
    private fun work(id: String): JsonNode? =
        try {
            client.get(URI("$address/3/$id"), headers = mapOf(HttpHeaders.AUTHORIZATION to "Bearer $accessToken"))
        } catch (e: QueryRefusal) {
            if (e.status == HttpStatus.NOT_FOUND.value()) null else throw e
        }

    private fun posterOf(work: JsonNode): String? {
        if (!work.has(POSTER)) throw SourceFailure("sent no '$POSTER'")
        // Anyone can change the id in Wikidata to that of a pornographic film.
        val isPornographic = work.path("adult").booleanValue(false)
        val file = work.text(POSTER)?.takeIf { !isPornographic && FILE.matches(it) }
        return file?.let { "https://image.tmdb.org/t/p/$SIZE$it" }
    }

    private companion object {
        const val POSTER = "poster_path"

        /** The app shows covers up to 88 dp wide, which is 264 pixels on most phones. */
        const val SIZE = "w342"
        val FILE = Regex("/[A-Za-z0-9_-]{1,100}\\.(jpg|png)")
    }
}
