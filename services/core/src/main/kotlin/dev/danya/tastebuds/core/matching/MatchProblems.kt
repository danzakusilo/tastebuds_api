package dev.danya.tastebuds.core.matching

import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.web.ErrorResponseException

/** Favourites that we can't match. [detail] is shown to the client. */
internal class MatchRefused(
    detail: String,
) : ErrorResponseException(HttpStatus.BAD_REQUEST, ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail), null)

/** Also the answer for a match of somebody else, so that nobody can find out that it exists. */
internal class MatchNotFound :
    ErrorResponseException(
        HttpStatus.NOT_FOUND,
        ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "You have no match with this id."),
        null,
    )

/** Another match of this session is running, or too many of others are. It is over in a moment. */
internal class TooManyMatches :
    ErrorResponseException(
        HttpStatus.TOO_MANY_REQUESTS,
        ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, "Too many matches at once. Try again in a moment."),
        null,
    ) {
    override fun getHeaders() = HttpHeaders().apply { set(HttpHeaders.RETRY_AFTER, "1") }
}
