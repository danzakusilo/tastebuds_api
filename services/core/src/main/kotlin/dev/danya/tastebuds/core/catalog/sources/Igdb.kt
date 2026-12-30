package dev.danya.tastebuds.core.catalog.sources

import org.springframework.http.HttpHeaders
import java.net.URI
import java.time.Duration

/** Covers of games, from https://api-docs.igdb.com. It belongs to Twitch, which gives us a token for our id and secret. */
internal class Igdb(
    private val client: SourceClient,
    private val address: URI,
    private val tokenAddress: URI,
    private val clientId: String,
    private val clientSecret: String,
) : CoverSource {
    private class Token(
        val value: String,
        val endsAt: Long,
    )

    @Volatile
    private var token: Token? = null

    override val service = CoverService.IGDB

    /** The most that they send in one answer. */
    override val idsPerRequest = 500

    /** They allow 4 requests a second. */
    override val requestsAtOnce = 1
    override val interval: Duration = Duration.ofSeconds(1)

    override fun covers(ids: List<String>): Map<String, String> {
        val slugs = ids.joinToString(",") { "\"$it\"" }
        val query = "fields slug,cover.image_id,themes.slug; where slug = ($slugs); limit $idsPerRequest;"
        val games =
            try {
                client.postText(
                    address.resolve("/v4/games"),
                    query,
                    mapOf(
                        "Client-ID" to clientId,
                        HttpHeaders.AUTHORIZATION to "Bearer ${token()}",
                    ),
                )
            } catch (e: KeyRefusal) {
                // They can take a token back before its time is over. The next request gets a new one.
                token = null
                throw e
            }
        if (!games.isArray) throw SourceFailure("sent no list of games")
        return games
            // Anyone can change the id in Wikidata to that of an erotic game.
            .filter { game -> game.path("themes").none { it.text("slug") == "erotic" } }
            .mapNotNull { game ->
                val image = game.path("cover").text("image_id")?.takeIf(IMAGE::matches)
                val slug = game.text("slug")
                if (image == null || slug == null) null else slug to "https://images.igdb.com/igdb/image/upload/t_cover_big/$image.jpg"
            }.toMap()
    }

    private fun token(): String {
        token?.takeIf { System.nanoTime() - it.endsAt < 0 }?.let { return it.value }
        val answer =
            try {
                // Their example has the secret in the address. In the body, nothing can log it by accident.
                client.postForm(
                    tokenAddress,
                    "client_id" to clientId,
                    "client_secret" to clientSecret,
                    "grant_type" to "client_credentials",
                )
            } catch (e: QueryRefusal) {
                // An unknown id is a 400.
                throw KeyRefusal(e.status).initCause(e)
            }
        val value = answer.text("access_token")?.takeIf(::isSendable) ?: throw SourceFailure("sent no access token")
        val seconds = answer.path("expires_in").longValue(0).coerceIn(0, LONGEST_TOKEN_SECONDS)
        token = Token(value, System.nanoTime() + Duration.ofSeconds(seconds - SPARE_SECONDS).toNanos())
        return value
    }

    private companion object {
        /** They last for about 2 months. A new one each day costs nothing. */
        const val LONGEST_TOKEN_SECONDS = 86_400L
        const val SPARE_SECONDS = 60L
        val IMAGE = Regex("[A-Za-z0-9_-]{1,100}")
    }
}
