package dev.danya.tastebuds.core.matching

import dev.danya.tastebuds.core.catalog.MediaKind
import dev.danya.tastebuds.core.takes.AlsoLoved
import dev.danya.tastebuds.core.vibes.Feel
import dev.danya.tastebuds.core.vibes.VibeAxis
import dev.danya.tastebuds.core.vibes.VibeAxis.ENERGY
import dev.danya.tastebuds.core.vibes.VibeAxis.MELANCHOLY
import dev.danya.tastebuds.core.vibes.VibeAxis.PACE
import dev.danya.tastebuds.core.vibes.VibeAxis.STRANGENESS
import dev.danya.tastebuds.core.vibes.WorkVibe
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.assertEquals

internal class VibeWordingTest {
    private fun feel(vararg values: Pair<VibeAxis, Double>) =
        Feel(FloatArray(VibeAxis.entries.size) { axis -> values.toMap()[VibeAxis.entries[axis]]?.toFloat() ?: 0f })

    private fun candidate(
        feel: Feel?,
        favourite: Feel?,
        kind: MediaKind = MediaKind.BOOK,
        isLoved: Boolean = false,
    ) = Candidate(
        WorkVibe(UUID.randomUUID(), kind, 0, feel),
        if (isLoved) AlsoLoved(UUID.randomUUID(), strength = 0.5, people = 3) else null,
        Favourites(setOf(MediaKind.BOOK), listOfNotNull(favourite)),
    )

    private val slowAndAching = feel(PACE to -0.8, MELANCHOLY to 0.9)

    @Test
    fun `the reason names only what both have in common, the most telling first`() {
        val pick = candidate(feel(PACE to -0.6, MELANCHOLY to 0.7, ENERGY to 0.3, STRANGENESS to 0.2), slowAndAching)

        assertEquals("the same aching, slow feel", Reasons().explain(pick))
        assertEquals("there's an ache in it", Reasons().explain(candidate(feel(MELANCHOLY to 0.7, PACE to -0.2), slowAndAching)))
    }

    @Test
    fun `picks with the same feel get different reasons as long as there are any`() {
        val feel = feel(PACE to -0.8, MELANCHOLY to 0.9, STRANGENESS to 0.5, ENERGY to -0.6)
        val reasons = Reasons()

        assertEquals(12, List(12) { reasons.explain(candidate(feel, feel)) }.distinct().size)
    }

    @Test
    fun `a pick that isn't close is there because of people, and the reason says so`() {
        val sunny = feel(PACE to 0.8, MELANCHOLY to -0.8)
        val partlyAlike = feel(PACE to 0.8, MELANCHOLY to 0.8)

        listOf(null, sunny, partlyAlike).forEach {
            assertEquals("loved by people who love what you love", Reasons().explain(candidate(it, slowAndAching, isLoved = true)))
        }
    }

    @Test
    fun `a close feel that can't be put into words is no reason for a pick`() {
        val faint = feel(PACE to -0.2, MELANCHOLY to 0.2)

        assertEquals(null, candidate(faint, slowAndAching).tier)
        assertEquals(Tier.LIKELY, candidate(faint, slowAndAching, isLoved = true).tier)
        assertEquals(Tier.LIKELY, candidate(slowAndAching, slowAndAching).tier)
    }

    @Test
    fun `vibe words begin with the common feel and fit the kind of media`() {
        val feel = feel(ENERGY to -1.0, STRANGENESS to 1.0, PACE to -0.5, MELANCHOLY to 0.5)

        assertEquals(listOf("melancholic", "slow-burn", "strange"), vibeWords(candidate(feel, slowAndAching)))
        assertEquals(listOf("melancholic", "slow", "strange"), vibeWords(candidate(feel, slowAndAching, MediaKind.MUSIC_WORK)))
        assertEquals(emptyList(), vibeWords(candidate(null, slowAndAching)))
    }
}
