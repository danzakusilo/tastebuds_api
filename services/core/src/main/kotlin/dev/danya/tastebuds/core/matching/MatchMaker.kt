package dev.danya.tastebuds.core.matching

import dev.danya.tastebuds.core.catalog.KnownWork
import dev.danya.tastebuds.core.catalog.MediaCatalog
import dev.danya.tastebuds.core.platform.AnonSessionPrincipal
import dev.danya.tastebuds.core.platform.ClientAddress
import dev.danya.tastebuds.core.platform.ConditionalOnRole
import dev.danya.tastebuds.core.platform.Role
import dev.danya.tastebuds.core.platform.SecretHash
import dev.danya.tastebuds.core.takes.OwnTake
import dev.danya.tastebuds.core.takes.Tastes
import dev.danya.tastebuds.core.vibes.Note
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
        val works = catalog.works(favourites).sortedBy { favourites.indexOf(it.summary.id) }
        val picks = finder.find(works, session, lot)

        fun save(
            status: MatchStatus,
            question: MatchQuestion? = null,
        ) = matches.save(session, status, question, isFallback(picks), finder.version, picks)

        val withText = takes.filter { it.text != null }
        val match =
            if (withText.isEmpty()) {
                save(MatchStatus.QUICK)
            } else {
                transactions.execute {
                    // From here on nobody can replace a text, so the ones that are counted are the ones that are read. Whoever wants
                    // to replace or delete one waits until the match is there, and then takes it back.
                    val areHeld = withText.all { tastes.holdText(it.id, it.text!!) }
                    if (areHeld && notes.accepts(notesOn(works, withText), session.sessionId, addresses)) {
                        save(MatchStatus.REFINING, MatchQuestion(favourites, withText.map { it.id }, lot))
                            .also { events.publishEvent(RefinementRequested(it.id)) }
                    } else {
                        save(MatchStatus.SKIPPED)
                    }
                }
            }
        report(match.status, favourites.size, picks)
        return match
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

internal fun notesOn(
    works: List<KnownWork>,
    takes: List<OwnTake>,
): List<Note> {
    val workOf = works.associate { it.summary.id to it.summary }
    return takes.mapNotNull { take -> take.text?.let { Note(take.id, workOf.getValue(take.mediaId), it) } }
}
