package dev.danya.tastebuds.core.matching

import org.springframework.modulith.events.Externalized
import java.util.UUID

/**
 * Somebody waits for the texts on the favourites of this match to be read. It goes to Kafka as it is, so it has the id and nothing
 * else: the worker looks up the rest, and does nothing when it has been deleted by then.
 */
@Externalized("${RefinementRequested.TOPIC}::#{matchId}")
internal class RefinementRequested(
    val matchId: UUID,
) {
    companion object {
        const val TOPIC = "matching.recompute-requested"
    }
}
