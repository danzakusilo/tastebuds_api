package dev.danya.tastebuds.core.catalog

import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.web.ErrorResponseException

/** A search that we don't run. [detail] is shown to the client and never contains what was searched for. */
internal class SearchRefused(
    detail: String,
) : ErrorResponseException(HttpStatus.BAD_REQUEST, ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail), null)

/** No source answered and we know nothing ourselves. "Nothing found" would be wrong. */
internal class SourcesUnavailable :
    ErrorResponseException(
        HttpStatus.SERVICE_UNAVAILABLE,
        ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, "The media sources can't be reached. Try again in a moment."),
        null,
    )
