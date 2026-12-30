package dev.danya.tastebuds.core.matching

import dev.danya.tastebuds.core.catalog.MediaCatalog
import dev.danya.tastebuds.core.platform.AnonSessionPrincipal
import dev.danya.tastebuds.core.platform.ClientAddress
import dev.danya.tastebuds.core.platform.ConditionalOnRole
import dev.danya.tastebuds.core.platform.Role
import dev.danya.tastebuds.core.platform.SecretHash
import dev.danya.tastebuds.core.takes.OwnTake
import dev.danya.tastebuds.core.takes.Tastes
import dev.danya.tastebuds.core.vibes.NoteReader
import dev.danya.tastebuds.observability.WideEvent
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionOperations
import java.util.UUID

/** Answers at once with picks that don't count the texts on the favourites, and has those read if that is possible. */
@Component
@ConditionalOnRole(Role.API)
internal class MatchMaker(
    private val tastes: Tastes,
    private val finder: PickFinder,
    private val catalog: MediaCatalog,
    private val notes: NoteReader,
    private val matches: QuickMatchStore,
    private val secrets: SecretHash,
    private val events: ApplicationEventPublisher,
    private val transactions: TransactionOperations,
) {
    /** The first of [favourites] has the first turn. [addresses] are only counted. */
    fun match(
        favourites: List<UUID>,
        session: AnonSessionPrincipal,
        addresses: List<ClientAddress>,
    ): QuickMatch {
        val takes = tastes.takesOf(session, favourites)
        if (takes.size < favourites.size) throw MatchRefused("You have no take on one of these items. Save one first.")
        val lot = secrets.hash("choose people", favourites.sorted().joinToString().toByteArray())
        val picks = finder.find(catalog.works(favourites).sortedBy { favourites.indexOf(it.summary.id) }, session, lot)
        val withText = takes.filter { it.text != null }
        val match =
            when {
                withText.isEmpty() -> save(session, MatchStatus.QUICK, picks)
                notes.accepts(withText.map { it.id }, session.sessionId, addresses) ->
                    saveForRefinement(session, picks, withText, MatchQuestion(favourites, withText.map { it.id }, lot))
                else -> save(session, MatchStatus.SKIPPED, picks)
            }
        report(match.status, favourites.size, picks)
        return match
    }

    private fun save(
        session: AnonSessionPrincipal,
        status: MatchStatus,
        picks: List<Pick>,
        question: MatchQuestion? = null,
    ) = matches.save(session, status, question, isFallback(picks), finder.version, picks)

    private fun saveForRefinement(
        session: AnonSessionPrincipal,
        picks: List<Pick>,
        counted: List<OwnTake>,
        question: MatchQuestion,
    ): QuickMatch =
        transactions.execute {
            // Another text than the one that was counted is not read, or somebody could have more read than the limits allow. Whoever
            // replaces or deletes a text after this finds the match, and takes it back.
            if (counted.all { tastes.holdText(it.id, it.text!!) }) {
                save(session, MatchStatus.REFINING, picks, question).also { events.publishEvent(RefinementRequested(it.id)) }
            } else {
                save(session, MatchStatus.SKIPPED, picks)
            }
        }

    private fun report(
        status: MatchStatus,
        favourites: Int,
        picks: List<Pick>,
    ) {
        val event = WideEvent.current() ?: return
        event.put("matching.status", status)
        event.put("matching.favourites", favourites)
        reportPicks(event, finder.version, picks)
    }
}

internal fun reportPicks(
    event: WideEvent,
    algoVersion: String,
    picks: List<Pick>,
) {
    event.put("matching.algo_version", algoVersion)
    event.put("matching.fallback", isFallback(picks))
    Tier.entries.forEach { tier -> event.put("matching.picks.${tier.name.lowercase()}", picks.count { it.tier == tier }) }
}
