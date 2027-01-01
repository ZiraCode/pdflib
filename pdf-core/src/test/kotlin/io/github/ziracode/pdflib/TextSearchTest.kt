package io.github.ziracode.pdflib

import io.github.ziracode.pdflib.internal.SearchMatch
import io.github.ziracode.pdflib.internal.TextSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Same cases as the search tests of Lector de Documentos. */
class TextSearchTest {

    private fun find(query: String, vararg texts: String) = TextSearch.Index(texts.toList()).search(query)

    private fun highlighted(text: String, m: SearchMatch) = text.substring(m.start, m.end)

    @Test
    fun ignoresCase() {
        val m = find("factura", "Factura 12 y FACTURA 13")
        assertEquals(listOf("Factura", "FACTURA"), m.map { highlighted("Factura 12 y FACTURA 13", it) })
    }

    @Test
    fun ignoresAccentsInBothDirections() {
        assertEquals(1, find("cafe", "un Café con leche").size)
        assertEquals(1, find("café", "un cafe con leche").size)
        assertEquals(1, find("espanol", "idioma español").size)
        assertEquals(1, find("ESPAÑOL", "idioma espanol").size)
        assertEquals("Café", highlighted("un Café", find("cafe", "un Café").single()))
    }

    @Test
    fun decomposedAccentsMapBackToTheOriginalRange() {
        val text = "Café y cafe" // "Café" written as e + combining acute
        val matches = find("cafe", text)
        assertEquals(2, matches.size)
        assertEquals("Café", highlighted(text, matches[0]))
        assertEquals("cafe", highlighted(text, matches[1]))
    }

    @Test
    fun nonBreakingSpacesMatchOrdinarySpaces() {
        assertEquals(1, find("1 234", "Total: 1 234 EUR").size)
        assertEquals(1, find("1 234", "Total: 1 234 EUR").size)
    }

    @Test
    fun reportsItemAndRangeForEveryMatch() {
        val matches = find("ab", "xxab", "none", "abab")
        assertEquals(listOf(SearchMatch(0, 2, 4), SearchMatch(2, 0, 2), SearchMatch(2, 2, 4)), matches)
    }

    @Test
    fun emptyOrBlankQueryFindsNothing() {
        assertTrue(find("", "abc").isEmpty())
        assertTrue(find("   ", "abc def").isEmpty())
    }

    @Test
    fun queryWithSurroundingSpacesIsTrimmed() {
        assertEquals(1, find("  abc ", "xx abc yy").size)
    }

    @Test
    fun cjkAndOtherScriptsWork() {
        assertEquals(1, find("文書", "日本語の文書です").size)
        assertEquals(1, find("мир", "Привет, МИР").size)
    }

    @Test
    fun matchesAreCapped() {
        val text = "a".repeat(100)
        assertEquals(10, TextSearch.Index(listOf(text)).search("a", maxMatches = 10).size)
    }
}
