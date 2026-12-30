package dev.danya.tastebuds.core.catalog

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals

class SearchTextTest {
    @Test
    fun `titles that differ only in case, accents, punctuation and spaces are compared as equal`() {
        assertEquals("amelie part 2", searchForm("  Amélie: Part\u00a02 "))
        assertEquals("schindlers list", searchForm("Schindler’s List"))
        assertEquals(searchForm("Ёлки"), searchForm("елки"))
    }

    @Test
    fun `Japanese sound marks are not accents`() {
        assertEquals("ガンダム", searchForm("ｶﾞﾝﾀﾞﾑ"))
    }

    @Test
    fun `a title of punctuation keeps it, except for the bar that separates stored titles`() {
        assertEquals("!!!", searchForm("!!!"))
        assertEquals("", searchForm("|"))
    }

    @Test
    fun `the words for the sources contain no search operators`() {
        val text = SearchText("""haswbstatement:P31=Q5 -"a b" (c* OR d~2) \u0000 it's""")

        assertEquals("haswbstatement p31 q5 a b c or d 2 u0000 it's", text.words.joinToString(" "))
    }

    @Test
    fun `only a last word that is long enough and in a script with spaces can be the start of a longer one`() {
        val texts = mapOf("spirited aw" to false, "spirited awa" to true, "進撃の巨人" to false, "!!!" to false)

        assertEquals(texts, texts.mapValues { (text, _) -> SearchText(text).lastWordMayContinue })
    }

    @Test
    fun `a hash is the same for the same search and differs for other kinds`() {
        val dune = SearchText("Dune").hash(setOf(MediaKind.BOOK, MediaKind.FILM))

        assertEquals(dune, SearchText(" dune! ").hash(setOf(MediaKind.FILM, MediaKind.BOOK)))
        assertNotEquals(dune, SearchText("dune").hash(setOf(MediaKind.BOOK)))
        assertNotEquals(dune, SearchText("dune 2").hash(setOf(MediaKind.BOOK, MediaKind.FILM)))
    }

    @Test
    fun `what is left after the punctuation has to be long enough to compare titles with`() {
        val texts = mapOf("a!" to true, "a b" to false, "up" to false, "進撃" to false, "!!" to false, "||" to true)

        assertEquals(texts, texts.mapValues { (text, _) -> SearchText(text).saysTooLittle })
    }

    @Test
    fun `the text never shows in toString`() {
        assertFalse("dune" in SearchText("dune").toString())
    }
}
