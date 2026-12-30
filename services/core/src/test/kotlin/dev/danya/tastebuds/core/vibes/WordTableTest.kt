package dev.danya.tastebuds.core.vibes

import dev.danya.tastebuds.core.catalog.KnownWork
import dev.danya.tastebuds.core.catalog.MediaKind
import dev.danya.tastebuds.core.catalog.MediaSummary
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal class WordTableTest {
    private fun table(text: String) = WordTable(text.trimIndent(), TableVersion(1, "00000000"))

    private val table =
        table(
            """
            # a comment
            comedy: humor 10, valence 6, energy 4
            black comedy / dark comedy: humor 6, valence -6, strangeness 6
            war: tension 10, valence -10, scale 8
            house: warmth 4, scale -4, energy -4
            romance: romance 9, warmth 9, nostalgia 9, texture 9
            [heavy]
            abuse / holocaust: valence -9, tension 6, melancholy 8
            [nothing]
            film / tv / american / child / the
            [music]
            house: energy 10, pace 10, valence 6
            [compositions]
            nocturne: energy 10, pace 10, valence 6
            """,
        )

    private fun work(
        vararg tags: String,
        kind: MediaKind = MediaKind.FILM,
        title: String = "Any",
        description: String? = null,
    ) = KnownWork(MediaSummary(UUID.randomUUID(), kind, title, null, emptyList(), null), description, tags.toList(), 0)

    private fun WordTable.valence(work: KnownWork) = assertNotNull(feelOf(work))[VibeAxis.VALENCE]

    @Test
    fun `a phrase is found inside a tag, in any spelling, and the longest one counts`() {
        val dark = table.valence(work("Black-Comedy film"))

        assertTrue(dark < 0, "$dark")
        assertEquals(dark, table.valence(work("dark comedy", "Netflix")))
        assertTrue(table.valence(work("1990s TV comedy")) > 0)
    }

    @Test
    fun `a tag with a word that the table doesn't know says nothing`() {
        listOf("comedy of terrors", "cruelty and comedy", "anti-comedy").forEach { assertNull(table.feelOf(work(it)), it) }
    }

    @Test
    fun `a heavy word counts wherever it stands, and the work is not called warm or funny`() {
        listOf("child sexual abuse", "Holocaust survivors in Sweden").forEach { tag ->
            val feel = assertNotNull(table.feelOf(work("romance", "comedy", "comedy film", tag)), tag)

            assertTrue(feel[VibeAxis.VALENCE] <= 0)
            assertTrue(feel[VibeAxis.MELANCHOLY] > 0)
            val silenced = listOf(VibeAxis.WARMTH, VibeAxis.HUMOR, VibeAxis.NOSTALGIA, VibeAxis.ROMANCE, VibeAxis.TEXTURE)
            assertEquals(List(5) { 0.0 }, silenced.map { feel[it] }, tag)
        }
        assertTrue(table.valence(work("comedy", description = "1997 film about the Holocaust")) <= 0)
    }

    @Test
    fun `the first tags count more than later ones`() {
        val padding = Array(8) { "unknown $it" }

        assertTrue(table.valence(work("comedy", *padding, "war")) > table.valence(work("war", *padding, "comedy")))
    }

    @Test
    fun `a work that says too little about itself has no feel`() {
        assertNull(table.feelOf(work()))
        assertNull(table.feelOf(work("Netflix", "2016", "")))
        assertNull(table.feelOf(work("child", "film")))
    }

    @Test
    fun `a word can mean something else for music`() {
        assertTrue(assertNotNull(table.feelOf(work("house")))[VibeAxis.ENERGY] < 0)
        assertTrue(assertNotNull(table.feelOf(work("house", kind = MediaKind.MUSIC_TRACK)))[VibeAxis.ENERGY] > 0)
    }

    @Test
    fun `a short description counts up to the first unknown word, and a summary of the plot does not`() {
        assertTrue(table.valence(work(description = "1957 American war film by Stanley Kubrick")) < 0)
        assertNull(table.feelOf(work(description = "1957 film by Comedy War")))
        assertNull(table.feelOf(work(description = "They meet again after the war. " + "And then more happens. ".repeat(10))))
    }

    @Test
    fun `only the title of a composition says what it is`() {
        assertNotNull(table.feelOf(work(kind = MediaKind.MUSIC_WORK, title = "Nocturne in E-flat major")))
        assertNull(table.feelOf(work(kind = MediaKind.MUSIC_ALBUM, title = "Nocturne")))
    }

    @Test
    fun `a mistake in the table is reported with its place`() {
        val end = "\n[heavy]\n[nothing]\n[music]\n[compositions]"
        mapOf(
            "drama: melancholy 5\ndrama: melancholy 4" to "twice in the table: drama",
            "drama: melancholy 50" to "not from -10 to 10:  melancholy 50",
        ).forEach { (text, problem) ->
            assertEquals(problem, assertFailsWith<IllegalArgumentException> { table(text + end) }.message)
        }
    }

    @Test
    fun `works that everybody knows feel as they should`() {
        val words = WordTable.load()
        val nocturne = words.feelOf(work(kind = MediaKind.MUSIC_WORK, title = "Nocturne No. 20 in C-sharp minor"))
        val arrival = words.feelOf(work("science fiction film", "drama film", "mystery film", "grief", "alien"))
        val party = words.feelOf(work("dance-pop", "electropop", kind = MediaKind.MUSIC_ALBUM))
        val requiem = words.feelOf(work("requiem", kind = MediaKind.MUSIC_WORK))

        assertNotNull(nocturne)
        assertNotNull(arrival)
        assertTrue(nocturne.closenessTo(assertNotNull(requiem)) > nocturne.closenessTo(assertNotNull(party)))
        assertTrue(arrival.closenessTo(nocturne) > arrival.closenessTo(party))
        assertContains(VibeAxis.entries.filter { nocturne[it] < -0.4 }, VibeAxis.ENERGY)
    }
}
