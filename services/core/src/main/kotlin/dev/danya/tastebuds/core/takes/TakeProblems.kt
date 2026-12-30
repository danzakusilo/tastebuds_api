package dev.danya.tastebuds.core.takes

import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.web.ErrorResponseException

/** A take that we don't save. [detail] is shown to the client and never contains what somebody wrote. */
internal class TakeRefused(
    detail: String,
) : ErrorResponseException(HttpStatus.BAD_REQUEST, ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail), null)

/** Also the answer for a take of somebody else, so that nobody can find out that it exists. */
internal class TakeNotFound :
    ErrorResponseException(
        HttpStatus.NOT_FOUND,
        ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "You have no take on this item."),
        null,
    )

internal class UnknownMedia :
    ErrorResponseException(
        HttpStatus.NOT_FOUND,
        ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "There is no item with this id."),
        null,
    )
