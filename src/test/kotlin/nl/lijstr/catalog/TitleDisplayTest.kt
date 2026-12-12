package nl.lijstr.catalog

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TitleDisplayTest {
    @Test
    fun `latin original stays primary, localised title as subtitle`() {
        val texts = mapOf(Lang.EN to "Another Round", Lang.NL to null)
        assertEquals(DisplayTitle("Druk", "Another Round"), TitleDisplay.of("Druk", texts, Lang.EN))
        assertEquals(DisplayTitle("Druk", null), TitleDisplay.of("Druk", texts, Lang.NL))
    }

    @Test
    fun `no subtitle when the localised title is the same`() {
        val texts = mapOf(Lang.EN to "La Haine", Lang.NL to "la haine")
        assertEquals(DisplayTitle("La Haine", null), TitleDisplay.of("La Haine", texts, Lang.NL))
    }

    @Test
    fun `non-latin original shows the localised title with the original below`() {
        val texts = mapOf(Lang.EN to "Parasite", Lang.NL to "Parasiet")
        assertEquals(DisplayTitle("Parasite", "기생충"), TitleDisplay.of("기생충", texts, Lang.EN))
        assertEquals(DisplayTitle("Parasiet", "기생충"), TitleDisplay.of("기생충", texts, Lang.NL))
    }

    @Test
    fun `non-latin falls back to english, then to the original`() {
        val spirited = TitleDisplay.of("千と千尋の神隠し", mapOf(Lang.EN to "Spirited Away"), Lang.NL)
        assertEquals(DisplayTitle("Spirited Away", "千と千尋の神隠し"), spirited)
        assertEquals(DisplayTitle("Брат", null), TitleDisplay.of("Брат", emptyMap(), Lang.NL))
        val untranslated = mapOf(Lang.NL to "기생충", Lang.EN to "Parasite")
        assertEquals(DisplayTitle("Parasite", "기생충"), TitleDisplay.of("기생충", untranslated, Lang.NL))
    }

    @Test
    fun `script detection`() {
        assertTrue(TitleDisplay.isLatin("Amélie: Le Fabuleux Destin (2001)!"))
        assertTrue(TitleDisplay.isLatin("1917"))
        assertTrue(TitleDisplay.isLatin("Łódź"))
        assertFalse(TitleDisplay.isLatin("Брат"))
        assertFalse(TitleDisplay.isLatin("Ζ"))
        assertFalse(TitleDisplay.isLatin("Oldboy 올드보이"))
    }

    @Test
    fun `lang codes`() {
        assertEquals(Lang.NL, Lang.of("nl"))
        assertEquals(Lang.EN, Lang.of("fr"))
    }
}
