package dev.danya.tastebuds.core.matching

import dev.danya.tastebuds.core.catalog.KnownWork
import dev.danya.tastebuds.core.catalog.MediaKind
import dev.danya.tastebuds.core.catalog.MediaSummary
import dev.danya.tastebuds.core.vibes.Feel
import dev.danya.tastebuds.core.vibes.WordTable
import dev.danya.tastebuds.core.vibes.WorkVibe
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** What we say about works on genocide, slavery and abuse, with the tags that they have in Wikidata. */
internal class TerribleSubjectsTest {
    private val words = WordTable.load()

    private val works =
        read(
            """
            FILM | Schindler's List | drama film; war film; biographical film; epic film; anti-war film; World War II; The Holocaust; film based on a novel; Poland; Auschwitz
            FILM | 12 Years a Slave | drama film; biographical film; racism; slavery in the United States; film based on a book; New York City; Louisiana; 19th century
            FILM | The Pianist | drama film; war film; biographical film; musical film; historical film; The Holocaust; film based on a book; World War II; 1945
            FILM | Life Is Beautiful | drama film; comedy film; love; The Holocaust; parent–child relationship; World War II; 1945
            FILM | The Boy in the Striped Pajamas | drama film; World War II; The Holocaust; film based on a novel
            FILM | The Color Purple | drama film; epic film; LGBTQ-related film; racism; film based on a novel; Georgia; 1909
            FILM | Requiem for a Dream | tragedy; drama film; horror film; independent film; mystery film; prostitution; toxicomania; failure; film based on a novel; psychiatric hospital; Florida; Brooklyn; 21st century
            FILM | Downfall | drama film; war film; biographical film; historical film; Adolf Hitler; World War II; failure; film based on a literary work; Berlin; 20th century
            FILM | Hotel Rwanda | drama film; biographical film; hotel; 1994
            FILM | Gone with the Wind | drama film; war film; romance film; melodrama; historical film; slavery in the United States; revenge; film based on a novel; London; Atlanta
            ANIME | Grave of the Fireflies | drama film; anti-war film; drama anime and manga; flashback film; ghost film; World War II; Pacific War; film based on a literary work; 20th century
            BOOK | Maus | biography; memoir; graphic novel; The Holocaust; psychological trauma; United States; Poland
            BOOK | Diary of Anne Frank | autobiography; Holocaust literature; The Holocaust; World War II
            BOOK | Uncle Tom's Cabin | serialized fiction; novel; slavery in the United States
            BOOK | The Boy in the Striped Pyjamas | historical fiction; Holocaust literature; children's fiction; novel; Auschwitz; child
            BOOK | Lolita | erotica; detective fiction; tragicomedy; metafiction; novel; morality; child abuse; fairy tale; United States; 1950s
            BOOK | All Quiet on the Western Front | roman à clef; war novel; historical fiction; novel; World War I; Western Front
            TV | Roots | drama television series; slavery in the United States; television series based on a novel; Virginia
            """,
        )

    /** Works that share something with those above, and have what must not be said about those. */
    private val others =
        read(
            """
            FILM | A love story in a war | romance film; war film; melodrama; tragedy
            FILM | A sad musical comedy | musical film; comedy film; drama film; tragedy
            BOOK | A tender childhood | coming-of-age story; friendship; memoir; grief
            TV | Dark and funny | black comedy; crime; drama; psychological thriller; friendship
            MUSIC_ALBUM | A lament | requiem; ballad; folk; blues; gospel
            GAME | War | war; epic; adventure; horror
            """,
        )

    private val forbidden =
        listOf("warm", "funny", "laugh", "playful", "nostalgic", "looks back", "romantic", "love at the heart", "joyful", "lighter") +
            listOf("light-hearted", "the same light", ", light feel", "weigh on you", "calm", "breathe", "lush", "rich in detail")

    private fun read(text: String): List<Pair<String, WorkVibe>> =
        text.trim().lines().map { line ->
            val (kind, title, tags) = line.split(" | ").map { it.trim() }
            val summary = MediaSummary(UUID.randomUUID(), MediaKind.valueOf(kind), title, null, emptyList(), null)
            title to WorkVibe(summary.id, summary.kind, 0, words.feelOf(KnownWork(summary, null, tags.split("; "), 0)))
        }

    private fun pick(
        vibe: WorkVibe,
        favourite: Feel,
    ) = Candidate(vibe, null, Favourites(MediaKind.entries.toSet(), listOf(favourite)))

    private fun assertFitting(
        said: String,
        about: String,
    ) = assertTrue(forbidden.none { it in said }, "$about: $said")

    /** Everything that a match could say as the reason, not only the first sentence. */
    private fun reasonsFor(candidate: Candidate) = Reasons().let { reasons -> List(12) { reasons.explain(candidate) } }.distinct()

    @Test
    fun `they are never called warm, funny, nostalgic or a joy, as a favourite and as a pick`() {
        var reasons = 0
        works.forEach { (title, vibe) ->
            val feel = assertNotNull(vibe.feel, title)
            (works + others).filter { it.second != vibe }.forEach { (otherTitle, other) ->
                val asPick = pick(vibe, assertNotNull(other.feel, otherTitle))
                val asFavourite = pick(other, feel)
                vibeWords(asPick).forEach { assertFitting(it, title) }
                (listOf(asPick, asFavourite).filter { it.isClose }.flatMap(::reasonsFor)).forEach {
                    assertFitting(it, "$title and $otherTitle")
                    reasons++
                }
            }
        }
        assertTrue(reasons > 100, "only $reasons reasons were looked at")
    }
}
