package dev.danya.tastebuds.core.catalog

import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.web.ErrorResponseException
import java.net.URI
import java.time.Duration

/** A search that we don't run. [detail] is shown to the client and never contains what was searched for. */
internal class SearchRefused(
    detail: String,
) : ErrorResponseException(HttpStatus.BAD_REQUEST, ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail), null)

/** We know nothing ourselves, and not every source that could know something answered. "Nothing found" would be wrong. */
internal class SourcesUnavailable :
    ErrorResponseException(
        HttpStatus.SERVICE_UNAVAILABLE,
        ProblemDetail.forStatusAndDetail(
            HttpStatus.SERVICE_UNAVAILABLE,
            "We found nothing, but not all media sources answered, so something may be missing. Try again in a moment.",
        ),
        null,
    )

/**
 * Whoever searches has sent too many searches on to the sources, and we know nothing ourselves. With [isForTheDay] it can take
 * up to a day until the next one, and others at the same address may have sent them.
 */
internal class TooManySearches(
    private val retryAfter: Duration,
    isForTheDay: Boolean,
) : ErrorResponseException(HttpStatus.TOO_MANY_REQUESTS, if (isForTheDay) problemOfTheDay() else problemOfTheMinute(), null) {
    override fun getHeaders() =
        HttpHeaders().apply { set(HttpHeaders.RETRY_AFTER, "${retryAfter.plusMillis(MILLIS_ROUND_UP).toSeconds()}") }

    private companion object {
        const val MILLIS_ROUND_UP = 999L

        fun problemOfTheMinute() =
            ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, "Too many new searches. Try again in a moment.")

        fun problemOfTheDay() =
            ProblemDetail
                .forStatusAndDetail(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "Too many new searches came from your internet connection in the last 24 hours. " +
                        "Until there is room again, a search finds only what is already known here.",
                ).apply {
                    type = URI.create("urn:tastebuds:daily-search-limit")
                    title = "Daily Search Limit"
                }
    }
}
