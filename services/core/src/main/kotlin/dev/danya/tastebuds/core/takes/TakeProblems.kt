package dev.danya.tastebuds.core.takes

import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.web.ErrorResponseException
import java.net.URI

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

/** The session has as many takes as it may have. The type lets a client tell this from other conflicts. */
internal class TooManyTakes(
    most: Int,
) : ErrorResponseException(
        HttpStatus.CONFLICT,
        ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "You can have at most $most takes. Delete one to save another.").apply {
            type = URI.create("urn:tastebuds:too-many-takes")
            title = "Too Many Takes"
        },
        null,
    )

/** Saving nothing without a word would lose what somebody wrote. */
internal class IdempotencyKeyReused :
    ErrorResponseException(
        HttpStatus.UNPROCESSABLE_CONTENT,
        ProblemDetail.forStatusAndDetail(
            HttpStatus.UNPROCESSABLE_CONTENT,
            "This Idempotency-Key was used for a take with other content. Nothing was saved.",
        ),
        null,
    )
