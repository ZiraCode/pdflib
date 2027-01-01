package io.github.ziracode.pdflib

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextExtractionTest {

    /** One US-Letter page, font /F1 = Helvetica (WinAnsi), form XObject /X1 = object 12. */
    private fun pdf(
        content: String,
        pageExtra: String = "",
        build: TestPdf.() -> Unit = {},
    ): PdfDocument {
        val t = TestPdf()
        t.pages(
            "/MediaBox [0 0 612 792] $pageExtra /Contents 11 0 R " +
                "/Resources << /Font << /F1 10 0 R >> /XObject << /X1 12 0 R >> >>",
        )
        t.obj(10, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>")
        t.stream(11, "", content.toByteArray(Charsets.ISO_8859_1))
        return PdfDocument.open(t.apply(build).build())
    }

    private fun text(content: String, pageExtra: String = "", build: TestPdf.() -> Unit = {}) =
        pdf(content, pageExtra, build).use { it.text(0).text }

    @Test
    fun simpleString_hasTextAndAccurateBox() {
        pdf("BT /F1 12 Tf 72 700 Td (Hello) Tj ET").use { d ->
            val t = d.text(0)
            assertEquals("Hello", t.text)
            val r = t.lines[0].rect(0, 5)!!
            // Helvetica H e l l o = 722+556+222+222+556 = 2278 units at 12 pt
            assertEquals(72.0, r.left, 0.01)
            assertEquals(72.0 + 27.336, r.right, 0.01)
            assertEquals(792.0 - 709.6, r.top, 0.01)
            assertEquals(792.0 - 697.6, r.bottom, 0.01)
            // first letter only
            assertEquals(72.0 + 8.664, t.lines[0].rect(0, 1)!!.right, 0.01)
        }
    }

    @Test
    fun tjKerning_smallStaysTogetherLargeMakesASpace() {
        assertEquals("World", text("BT /F1 12 Tf 72 700 Td [(Wo) 80 (rld)] TJ ET"))
        assertEquals("Hello World", text("BT /F1 12 Tf 72 700 Td [(Hello) -300 (World)] TJ ET"))
    }

    @Test
    fun separateShowsOnTheSameBaseline_areOneLineWithSpace() {
        assertEquals("one two", text("BT /F1 12 Tf 72 700 Td (one) Tj 40 0 Td (two) Tj ET"))
    }

    @Test
    fun differentBaselines_areDifferentLines() {
        pdf("BT /F1 12 Tf 14 TL 72 700 Td (first) Tj T* (second) Tj (third) ' ET").use { d ->
            assertEquals(listOf("first", "second", "third"), d.text(0).lines.map { it.text })
        }
    }

    @Test
    fun doubleQuoteOperator_setsSpacingAndShows() {
        assertEquals("a b", text("BT /F1 12 Tf 14 TL 72 700 Td 5 1 (a b) \" ET"))
    }

    @Test
    fun accentsAndLigatures() {
        // 0xE9 is e-acute in WinAnsi; /Differences maps code 1 to the "fi" ligature glyph
        val out = text("BT /F1 12 Tf 72 700 Td (Caf\\351 \\001nd) Tj ET") {
            obj(
                10,
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica " +
                    "/Encoding << /BaseEncoding /WinAnsiEncoding /Differences [1 /fi] >> >>",
            )
        }
        assertEquals("Café find", out)
    }

    @Test
    fun toUnicodeOverridesTheEncoding() {
        val cmap = "/CIDInit /ProcSet findresource begin 12 dict begin begincmap\n" +
            "1 begincodespacerange <00> <FF> endcodespacerange\n" +
            "1 beginbfchar <41> <0058> endbfchar\n1 beginbfrange <42> <43> <0059> endbfrange\n" +
            "endcmap end end"
        val out = text("BT /F1 12 Tf 72 700 Td (ABC) Tj ET") {
            obj(10, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /ToUnicode 13 0 R >>")
            stream(13, "", cmap.toByteArray())
        }
        assertEquals("XYZ", out)
    }

    private val identityCmap = "begincmap 1 begincodespacerange <0000> <FFFF> endcodespacerange\n" +
        "1 beginbfrange <0001> <0003> <0061> endbfrange endcmap"

    private fun TestPdf.identityFont() {
        obj(10, "<< /Type /Font /Subtype /Type0 /Encoding /Identity-H /DescendantFonts [14 0 R] /ToUnicode 13 0 R >>")
        obj(14, "<< /Type /Font /Subtype /CIDFontType2 /DW 500 /W [1 [600 700]] >>")
        stream(13, "", identityCmap.toByteArray())
    }

    @Test
    fun type0Font_withIdentityHAndToUnicode() {
        assertEquals("abc", text("BT /F1 12 Tf 72 700 Td <000100020003> Tj ET") { identityFont() })
    }

    @Test
    fun type0Widths_comeFromWAndDw() {
        pdf("BT /F1 10 Tf 0 700 Td <000100020003> Tj ET") { identityFont() }.use { d ->
            // 600 + 700 + 500 (default) = 1800 units at 10 pt
            assertEquals(18.0, d.text(0).lines.single().rect(0, 3)!!.width, 0.01)
        }
    }

    @Test
    fun unknownCidWithoutToUnicode_doesNotCrash() {
        val out = text("BT /F1 12 Tf 72 700 Td <00410042> Tj ET") {
            obj(10, "<< /Type /Font /Subtype /Type0 /Encoding /Identity-H /DescendantFonts [14 0 R] >>")
            obj(14, "<< /Type /Font /Subtype /CIDFontType2 >>")
        }
        assertEquals("��", out)
    }

    @Test
    fun formXObject_isFollowedWithItsMatrix() {
        pdf("BT /F1 12 Tf 72 700 Td (top) Tj ET /X1 Do") {
            stream(
                12,
                "/Type /XObject /Subtype /Form /Matrix [1 0 0 1 100 -200] /Resources << /Font << /F1 10 0 R >> >>",
                "BT /F1 12 Tf 0 700 Td (inside) Tj ET".toByteArray(),
            )
        }.use { d ->
            val lines = d.text(0).lines
            assertEquals(listOf("top", "inside"), lines.map { it.text })
            assertEquals(100.0, lines[1].bounds.left, 0.01)
            assertEquals(792.0 - 500.0 - 9.6, lines[1].bounds.top, 0.01)
        }
    }

    @Test
    fun formThatCallsItself_terminates() {
        val out = text("/X1 Do") {
            stream(
                12,
                "/Type /XObject /Subtype /Form /Resources << /Font << /F1 10 0 R >> /XObject << /X1 12 0 R >> >>",
                "BT /F1 12 Tf 0 700 Td (loop) Tj ET /X1 Do".toByteArray(),
            )
        }
        assertEquals("loop", out)
    }

    @Test(timeout = 20_000)
    fun formBomb_isStoppedByTheLimits() {
        val calls = "/X2 Do ".repeat(2000)
        val d = pdf(calls) {
            val res = "/Resources << /Font << /F1 10 0 R >> /XObject << /X2 13 0 R /X3 14 0 R >> >>"
            stream(13, "/Type /XObject /Subtype /Form $res", ("/X3 Do ".repeat(2000)).toByteArray())
            stream(14, "/Type /XObject /Subtype /Form $res", "BT /F1 12 Tf 0 700 Td (x) Tj ET".toByteArray())
            // page resources must name X2 too
            obj(3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 11 0 R $res >>")
        }
        d.use { doc ->
            val t = doc.text(0)
            assertTrue(t.lines.size <= PdfLimits().maxGlyphsPerPage)
        }
    }

    @Test
    fun invisibleTextFromOcr_isIncluded() {
        assertEquals("scanned words", text("BT 3 Tr /F1 12 Tf 72 700 Td (scanned words) Tj ET"))
    }

    @Test
    fun inlineImageBytes_areNotMistakenForText() {
        val content = "q 10 0 0 10 0 0 cm BI /W 2 /H 2 /CS /G /BPC 8 ID \u0001BT (fake) Tj ET\u0002 EI Q " +
            "BT /F1 12 Tf 72 700 Td (real) Tj ET"
        assertEquals("real", text(content))
    }

    @Test
    fun pageWithoutText_isEmpty() {
        pdf("0 0 100 100 re f").use { d ->
            assertTrue(d.text(0).isEmpty)
            assertEquals("", d.text(0).text)
        }
    }

    @Test
    fun garbageContent_givesWhatItCan() {
        assertEquals("ok", text("))) ] BT /F1 12 Tf 72 700 Td (ok) Tj ET ]] >> \u0000\u0001"))
    }

    @Test
    fun rotatedPage_mapsBoxesToTheDisplayedPage() {
        pdf("BT /F1 12 Tf 72 700 Td (Hello) Tj ET", pageExtra = "/Rotate 90").use { d ->
            val r = d.text(0).lines[0].bounds
            // text now reads top to bottom: taller than wide
            assertEquals(27.336, r.height, 0.01)
            assertEquals(12.0, r.width, 0.01)
        }
    }

    @Test
    fun scaledText_usesTheTransformationMatrix() {
        pdf("BT /F1 1 Tf 12 0 0 12 72 700 Tm (Hi) Tj ET").use { d ->
            // H=722 i=222 -> 944 units at 12 pt
            assertEquals(11.328, d.text(0).lines[0].bounds.width, 0.01)
        }
    }

    // ------------------------------------------------------------- search

    private fun searchDoc() = pdf(
        "BT /F1 12 Tf 14 TL 72 700 Td (The quick brown) Tj T* (fox jumps over) Tj T* (Caf\\351 Ni\\361o) Tj ET",
    )

    @Test
    fun search_ignoresCaseAndAccents() {
        searchDoc().use { d ->
            assertEquals(1, d.searchPage(0, "QUICK").size)
            assertEquals(1, d.searchPage(0, "cafe").size)
            assertEquals(1, d.searchPage(0, "nino").size)
            assertEquals(0, d.searchPage(0, "absent").size)
        }
    }

    @Test
    fun search_matchesPhrasesWrappedOverLines() {
        searchDoc().use { d ->
            val hit = d.searchPage(0, "brown fox").single()
            assertEquals(2, hit.rects.size)
            assertTrue(hit.rects[0].top < hit.rects[1].top)
            assertTrue(hit.snippet.contains("brown fox"))
        }
    }

    @Test
    fun search_boxCoversExactlyTheMatch() {
        searchDoc().use { d ->
            val hit = d.searchPage(0, "quick").single()
            val line = d.text(0).lines[0]
            val expected = line.rect(4, 9)!!
            assertEquals(expected, hit.rects.single())
            assertTrue(expected.left > line.bounds.left && expected.right < line.bounds.right)
        }
    }

    @Test
    fun search_wholeDocument_isLazyAndOrdered() {
        val t = TestPdf()
        t.pages(
            "/MediaBox [0 0 200 200] /Contents 21 0 R /Resources << /Font << /F1 10 0 R >> >>",
            "/MediaBox [0 0 200 200] /Contents 22 0 R /Resources << /Font << /F1 10 0 R >> >>",
        )
        t.obj(10, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
        t.stream(21, "", "BT /F1 12 Tf 10 100 Td (needle one) Tj ET".toByteArray())
        t.stream(22, "", "BT /F1 12 Tf 10 100 Td (needle two) Tj ET".toByteArray())
        PdfDocument.open(t.build()).use { d ->
            assertEquals(listOf(0, 1), d.search("needle").map { it.pageIndex }.toList())
            assertEquals(1, d.search("needle", startPage = 1).count())
            assertEquals(1, d.search("needle", maxMatches = 1).count())
        }
    }

    @Test
    fun textIndexOutOfRange_throws() {
        pdf("").use { d ->
            try {
                d.text(3)
                org.junit.Assert.fail()
            } catch (e: IndexOutOfBoundsException) {
                // expected
            }
        }
    }
}
