package dev.danya.tastebuds.core.catalog

import dev.danya.tastebuds.core.platform.AnonSessionPrincipal
import dev.danya.tastebuds.core.platform.ClientAddresses
import dev.danya.tastebuds.core.platform.ConditionalOnRole
import dev.danya.tastebuds.core.platform.Role
import jakarta.servlet.http.HttpServletRequest
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/** One work in a list of results. The shape is fixed by `tastebuds_spec` F01 §6. */
internal data class MediaSummary(
    val id: UUID,
    val kind: MediaKind,
    val title: String,
    val year: Int?,
    val creators: List<String>,
    val coverUrl: String?,
) {
    /** Width divided by height. No source tells it, and the contract allows null. */
    val coverAspect: Double? = null
}

internal data class MediaPage(
    val items: List<MediaSummary>,
    /** Asks for the page after this one. Null on the last page. */
    val nextCursor: String?,
    /**
     * True when a source is still being asked, also when there are no [items] yet. Then the same search finds more in a few
     * seconds, and it doesn't count as a new one. Always false after the first page.
     */
    val moreExpected: Boolean,
)

/** Open to anonymous sessions (SecurityConfiguration). */
@RestController
@RequestMapping("/v1/media")
@ConditionalOnRole(Role.API)
internal class MediaSearchController(
    private val mediaSearch: MediaSearch,
    private val addresses: ClientAddresses,
) {
    @GetMapping("/search")
    fun search(
        @RequestParam q: String,
        @RequestParam(required = false) kind: List<String>?,
        @RequestParam(required = false) cursor: String?,
        @AuthenticationPrincipal session: AnonSessionPrincipal,
        request: HttpServletRequest,
    ): MediaPage {
        val text = SearchText(q)
        if (text.typed.codePointCount(0, text.typed.length) !in SHORTEST_TEXT..LONGEST_TEXT) {
            throw SearchRefused("q must have $SHORTEST_TEXT to $LONGEST_TEXT characters.")
        }
        return mediaSearch.search(text, kindsOf(kind), cursor, SearchCaller(session.sessionId, addresses.of(request)))
    }

    private fun kindsOf(names: List<String>?): Set<MediaKind> {
        if (names == null) return MediaKind.entries.toSet()
        val kinds = names.map { name -> MediaKind.entries.find { it.name == name } }
        // An empty `kind=` arrives as an empty list.
        if (kinds.isEmpty() || null in kinds) throw SearchRefused(UNKNOWN_KIND)
        return kinds.filterNotNull().toSet()
    }

    private companion object {
        const val SHORTEST_TEXT = 2
        const val LONGEST_TEXT = 200
        val UNKNOWN_KIND = "kind must be one of ${MediaKind.entries.joinToString()}."
    }
}
