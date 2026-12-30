package dev.danya.tastebuds.core.vibes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NoteFeelTest {
    private val nothing = FloatArray(VibeAxis.entries.size)

    private fun floats(vararg axes: Pair<VibeAxis, Float>) =
        nothing.copyOf().also { all ->
            axes.forEach { (axis, value) ->
                all[axis.ordinal] =
                    value
            }
        }

    private val work = Feel(floats(VibeAxis.TENSION to 0.8f, VibeAxis.ENERGY to 0.6f))

    @Test
    fun `what a text says replaces what we know, as far as it is sure`() {
        val sure = NoteFeel(floats(VibeAxis.TENSION to -1f), floats(VibeAxis.TENSION to 1f)).on(work)!!
        assertEquals(-1.0, sure[VibeAxis.TENSION], 0.001)

        val vague = NoteFeel(floats(VibeAxis.TENSION to -1f), floats(VibeAxis.TENSION to 0.1f)).on(work)!!
        assertTrue(vague[VibeAxis.TENSION] > 0.5)
    }

    @Test
    fun `what a text leaves out counts less`() {
        val feel = NoteFeel(floats(VibeAxis.WARMTH to 1f), floats(VibeAxis.WARMTH to 1f)).on(work)!!

        assertEquals(0.3, feel[VibeAxis.ENERGY], 0.001)
    }

    @Test
    fun `a text is enough for a work that we know nothing about, unless it says nothing either`() {
        assertEquals(1.0, NoteFeel(floats(VibeAxis.WARMTH to 1f), floats(VibeAxis.WARMTH to 1f)).on(null)!![VibeAxis.WARMTH])
        assertNull(NoteFeel(nothing, floats(VibeAxis.WARMTH to 1f)).on(null))
    }
}
