package dev.danya.tastebuds.core.matching

import dev.danya.tastebuds.core.catalog.MediaCatalog
import dev.danya.tastebuds.core.catalog.MediaSummary
import dev.danya.tastebuds.core.platform.AnonSessionPrincipal
import dev.danya.tastebuds.core.platform.ClientAddresses
import dev.danya.tastebuds.core.platform.ConditionalOnRole
import dev.danya.tastebuds.core.platform.Role
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.json.JsonMapper
import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID

internal class QuickMatchRequest(
    val mediaIds: List<UUID?>?,
)

/** The shape is fixed by `tastebuds_spec` F01 §6. */
internal class QuickMatchResponse(
    val id: UUID,
    val algoVersion: String,
    val status: MatchStatus,
    val fallback: Boolean,
    val picks: List<PickResponse>,
)

internal class PickResponse(
    val media: MediaSummary,
    val tier: Tier,
    val explanation: String,
    val vibeTags: List<String>,
    val supporterCount: Int,
)

/**
 * Picks for the favourites of the session that asks. Open to anonymous sessions (SecurityConfiguration). What clients can rely
 * on is in docs/security/ANON_SESSIONS.md.
 */
@RestController
@RequestMapping("/v1/matches")
@ConditionalOnRole(Role.API)
internal class QuickMatchController(
    private val maker: MatchMaker,
    private val places: MatchPlaces,
    private val matches: QuickMatchStore,
    private val catalog: MediaCatalog,
    private val addresses: ClientAddresses,
    private val json: JsonMapper,
) {
    @PostMapping("/quick")
    fun match(
        @RequestBody body: QuickMatchRequest,
        @AuthenticationPrincipal session: AnonSessionPrincipal,
        request: HttpServletRequest,
    ): QuickMatchResponse {
        val ids = body.mediaIds?.filterNotNull().orEmpty()
        if (ids.size !in 1..MOST_FAVOURITES || ids.size != body.mediaIds?.distinct()?.size) {
            throw MatchRefused("mediaIds must have 1 to $MOST_FAVOURITES different ids.")
        }
        return respond(places.use(session) { maker.match(ids, session, addresses.of(request)) })
    }

    @GetMapping("/{id}")
    fun read(
        @PathVariable id: UUID,
        @AuthenticationPrincipal session: AnonSessionPrincipal,
    ): ResponseEntity<QuickMatchResponse> {
        val response = respond(matches.find(session, id) ?: throw MatchNotFound())
        val hash = MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(response))
        return ResponseEntity
            .ok()
            .eTag(HexFormat.of().formatHex(hash, 0, ETAG_BYTES))
            // Otherwise nobody may keep the answer, and the ETag would be of no use.
            .cacheControl(CacheControl.noCache().cachePrivate())
            .body(response)
    }

    private fun respond(match: QuickMatch): QuickMatchResponse {
        val works = catalog.works(match.picks.map { it.mediaId }).associate { it.summary.id to it.summary }
        val picks =
            match.picks.mapNotNull { pick ->
                works[pick.mediaId]?.let { PickResponse(it, pick.tier, pick.explanation, pick.vibeTags, pick.supporterCount) }
            }
        return QuickMatchResponse(match.id, match.algoVersion, match.status, match.fallback, picks)
    }

    private companion object {
        const val MOST_FAVOURITES = 3
        const val ETAG_BYTES = 16
    }
}
