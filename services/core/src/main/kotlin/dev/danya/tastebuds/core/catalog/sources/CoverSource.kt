package dev.danya.tastebuds.core.catalog.sources

import java.time.Duration

/** Who has pictures of works, for those who have a key. The names are stored. */
internal enum class CoverService(
    /**
     * What an id looks like. We know it from Wikidata, where anyone can write anything, and it gets into an address or a query.
     * TMDB counts films and series apart, so its id says which of the two it is.
     */
    private val form: Regex,
    renewAfterDays: Long,
    longestUseDays: Long,
) {
    /** Its terms allow 6 months, which are 181 days at least. */
    TMDB(Regex("(movie|tv)/[1-9][0-9]{0,8}"), renewAfterDays = 150, longestUseDays = 180),

    /** It keeps a picture that it has replaced for only 30 days. */
    IGDB(Regex("[a-z0-9][a-z0-9$~-]{0,99}"), renewAfterDays = 20, longestUseDays = 30),
    ;

    /** How long we use a picture before we ask for it again. */
    val renewAfter: Duration = Duration.ofDays(renewAfterDays)

    /** How long we use one that we couldn't renew. */
    val longestUse: Duration = Duration.ofDays(longestUseDays)

    fun hasForm(id: String) = form.matches(id)
}

/** What a [service] calls a work. It is only good for asking there, and says nothing about which works are the same. */
internal data class CoverId(
    val service: CoverService,
    val value: String,
) {
    init {
        require(service.hasForm(value)) { "This is not an id of $service" }
    }

    companion object {
        /**
         * The shortest of [ids], or null when none is one of [service]. A game often lists its later editions too, and
         * those have longer ids: `pac-man`, `pac-man--5`.
         */
        fun ofFirstEdition(
            service: CoverService,
            ids: List<String>,
        ): CoverId? =
            ids
                .filter(service::hasForm)
                .minWithOrNull(compareBy({ it.length }, { it }))
                ?.let { CoverId(service, it) }
    }
}

/** Asks one [service] for pictures. */
internal interface CoverSource {
    val service: CoverService

    /** How many works one request can ask about. */
    val idsPerRequest: Int
    val requestsAtOnce: Int

    /** From the start of [requestsAtOnce] requests to the next ones, for all workers together. */
    val interval: Duration

    /** The addresses of the pictures, by id. An id without a picture is left out. Throws when there is no proper answer. */
    fun covers(ids: List<String>): Map<String, String>
}
