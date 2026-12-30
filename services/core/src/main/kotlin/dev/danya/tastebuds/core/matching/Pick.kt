package dev.danya.tastebuds.core.matching

import java.util.UUID

/** How safe a pick is, see `tastebuds_spec` F01 §4 S4. */
internal enum class Tier { SAFE, LIKELY, POSSIBLE }

/** A work that somebody could love, as it is stored with the match. It says nothing about who the people behind it are. */
internal class Pick(
    val mediaId: UUID,
    val tier: Tier,
    val explanation: String,
    val vibeTags: List<String>,
    /** How many people who love a favourite love this work too. */
    val supporterCount: Int,
)

/** Whether nobody who loves a favourite is behind any of [picks]. */
internal fun isFallback(picks: List<Pick>) = picks.none { it.supporterCount > 0 }
