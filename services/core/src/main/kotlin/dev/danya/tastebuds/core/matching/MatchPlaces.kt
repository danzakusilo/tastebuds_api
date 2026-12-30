package dev.danya.tastebuds.core.matching

import dev.danya.tastebuds.core.platform.AnonSessionPrincipal
import org.springframework.stereotype.Component
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore

/** Keeps matches from using all connections to the database, which the other requests need too. */
@Component
internal class MatchPlaces {
    private val sessions: MutableSet<UUID> = ConcurrentHashMap.newKeySet()
    private val places = Semaphore(MOST_AT_ONCE)

    /** Runs [match], or refuses at once when [session] has one running or all places are taken. Nobody waits here. */
    fun <T> use(
        session: AnonSessionPrincipal,
        match: () -> T,
    ): T {
        if (!sessions.add(session.sessionId)) throw TooManyMatches()
        try {
            if (!places.tryAcquire()) throw TooManyMatches()
            try {
                return match()
            } finally {
                places.release()
            }
        } finally {
            sessions.remove(session.sessionId)
        }
    }

    private companion object {
        /** For each instance, of the 10 connections that it has. */
        const val MOST_AT_ONCE = 3
    }
}
