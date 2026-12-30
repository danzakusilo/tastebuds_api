package dev.danya.tastebuds.core.takes

import dev.danya.tastebuds.core.catalog.MediaCatalog
import dev.danya.tastebuds.core.platform.AnonSessionPrincipal
import dev.danya.tastebuds.core.platform.ConditionalOnRole
import dev.danya.tastebuds.core.platform.Role
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * The takes of the session that asks, at most one for each work. Whose take it is comes only from the token. Open to
 * anonymous sessions (SecurityConfiguration). What clients can rely on is in docs/security/ANON_SESSIONS.md.
 */
@RestController
@RequestMapping("/v1/me/takes/{mediaId}")
@ConditionalOnRole(Role.API)
internal class TakeController(
    private val takes: TakeStore,
    private val media: MediaCatalog,
    private val properties: TakesProperties,
) {
    @GetMapping
    fun read(
        @PathVariable mediaId: UUID,
        @AuthenticationPrincipal session: AnonSessionPrincipal,
    ): Take = takes.find(session, mediaId) ?: throw TakeNotFound()

    @PutMapping
    fun save(
        @PathVariable mediaId: UUID,
        @RequestHeader("Idempotency-Key", required = false) idempotencyKey: String?,
        @RequestBody request: TakeRequest,
        @AuthenticationPrincipal session: AnonSessionPrincipal,
    ): Take {
        if (idempotencyKey?.matches(IDEMPOTENCY_KEY) == false) {
            throw TakeRefused("Idempotency-Key must have 1 to 100 visible ASCII characters.")
        }
        val take = request.toTake()
        checkPlaceFor(mediaId, session)
        val stored = takes.save(session, mediaId, take, idempotencyKey)
        if (!stored.isSameAs(take)) throw IdempotencyKeyReused()
        return stored
    }

    private fun checkPlaceFor(
        mediaId: UUID,
        session: AnonSessionPrincipal,
    ) {
        if (!media.contains(mediaId)) throw UnknownMedia()
        val isFull = takes.count(session) >= properties.maxPerSession
        if (isFull && takes.find(session, mediaId) == null) throw TooManyTakes(properties.maxPerSession)
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @PathVariable mediaId: UUID,
        @AuthenticationPrincipal session: AnonSessionPrincipal,
    ) {
        if (!takes.delete(session, mediaId)) throw TakeNotFound()
    }

    private companion object {
        val IDEMPOTENCY_KEY = Regex("[!-~]{1,100}")
    }
}
