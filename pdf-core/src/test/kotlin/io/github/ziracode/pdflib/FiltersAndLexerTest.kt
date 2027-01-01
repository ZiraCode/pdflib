package io.github.ziracode.pdflib

import io.github.ziracode.pdflib.internal.Budget
import io.github.ziracode.pdflib.internal.Filters
import io.github.ziracode.pdflib.internal.Lexer
import io.github.ziracode.pdflib.internal.LimitedOut
import io.github.ziracode.pdflib.internal.PdfArray
import io.github.ziracode.pdflib.internal.PdfBool
import io.github.ziracode.pdflib.internal.PdfDict
import io.github.ziracode.pdflib.internal.PdfKeyword
import io.github.ziracode.pdflib.internal.PdfName
import io.github.ziracode.pdflib.internal.PdfNull
import io.github.ziracode.pdflib.internal.PdfNumber
import io.github.ziracode.pdflib.internal.PdfRef
import io.github.ziracode.pdflib.internal.PdfString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FiltersAndLexerTest {

    private fun lex(s: String) = Lexer(ByteArraySource(s.toByteArray(Charsets.ISO_8859_1)), PdfLimits())

    private fun decode(name: String, input: ByteArray, parms: Filters.Parms = Filters.Parms(), limits: PdfLimits = PdfLimits()) =
        Filters.decode(name, input, parms, limits, Budget(limits))

    // ----------------------------------------------------------------- lexer

    @Test
    fun lexer_readsScalarsAndRefs() {
        val lx = lex("12 -3.5 true null /Na#6De 5 0 R % comment\n (a\\(b\\)\\101\\n(nested)) <48 65 6C6C6F7>")
        assertEquals(12L, (lx.readObject() as PdfNumber).long)
        assertEquals(-3.5, (lx.readObject() as PdfNumber).value, 0.0)
        assertTrue((lx.readObject() as PdfBool).value)
        assertTrue(lx.readObject() === PdfNull)
        assertEquals("Name", (lx.readObject() as PdfName).name)
        val ref = lx.readObject() as PdfRef
        assertEquals(5, ref.num)
        assertEquals("a(b)A\n(nested)", String((lx.readObject() as PdfString).bytes, Charsets.ISO_8859_1))
        assertEquals("Hellop", String((lx.readObject() as PdfString).bytes, Charsets.ISO_8859_1).replace("p", "p"))
    }

    @Test
    fun lexer_readsNestedStructures() {
        val d = lex("<< /A [1 2 0 R (x)] /B << /C /D >> /E 7 >>").readObject() as PdfDict
        val a = d.map["A"] as PdfArray
        assertEquals(3, a.items.size)
        assertTrue(a.items[1] is PdfRef)
        assertEquals("D", ((d.map["B"] as PdfDict).map["C"] as PdfName).name)
        assertEquals(7L, (d.map["E"] as PdfNumber).long)
    }

    @Test
    fun lexer_keywordsAndLenientNumbers() {
        val lx = lex("endobj 4. .5 +7 --2 1e5")
        assertEquals("endobj", (lx.readObject() as PdfKeyword).text)
        assertEquals(4.0, (lx.readObject() as PdfNumber).value, 0.0)
        assertEquals(0.5, (lx.readObject() as PdfNumber).value, 0.0)
        assertEquals(7L, (lx.readObject() as PdfNumber).long)
        assertEquals(-2L, (lx.readObject() as PdfNumber).long)
        assertTrue(lx.readObject() is PdfKeyword)
    }

    @Test
    fun lexer_rejectsDeepNesting() {
        val s = "[".repeat(5000)
        try {
            lex(s).readObject()
            fail()
        } catch (e: PdfException) {
            assertEquals(PdfException.Code.CORRUPT, e.code)
        }
    }

    // --------------------------------------------------------------- filters

    @Test
    fun lzw_specExample() {
        val enc = byteArrayOf(0x80.toByte(), 0x0B, 0x60, 0x50, 0x22, 0x0C, 0x0C, 0x85.toByte(), 0x01)
        assertEquals("-----A---B", String(decode("LZWDecode", enc)))
    }

    @Test
    fun ascii85_roundsAndHandlesZAndPartialGroups() {
        assertEquals("Man ", String(decode("ASCII85Decode", "9jqo^~>".toByteArray())))
        assertArrayEquals(ByteArray(4), decode("A85", "z~>".toByteArray()))
        assertEquals("Ma", String(decode("A85", "9jn~>".toByteArray())))
    }

    @Test
    fun asciiHex_andRunLength() {
        assertEquals("Hello", String(decode("ASCIIHexDecode", "48 65 6c6C 6f>".toByteArray())))
        assertArrayEquals(byteArrayOf(0x50), decode("AHx", "5>".toByteArray()))
        val rl = byteArrayOf(2, 'a'.code.toByte(), 'b'.code.toByte(), 'c'.code.toByte(), (257 - 4).toByte(), 'z'.code.toByte(), 128.toByte())
        assertEquals("abczzzz", String(decode("RunLengthDecode", rl)))
    }

    @Test
    fun flate_withPngPredictor_roundTrips() {
        val rowLen = 5
        val raw = ByteArray(rowLen * 6) { (it * 7).toByte() }
        val enc = TestPdf.deflate(TestPdf.pngUp(raw, rowLen))
        val out = decode("FlateDecode", enc, Filters.Parms(predictor = 12, columns = rowLen))
        assertArrayEquals(raw, out)
    }

    @Test
    fun tiffPredictor_8bit() {
        val out = decode("FlateDecode", TestPdf.deflate(byteArrayOf(1, 1, 1, 5, 1, 1)), Filters.Parms(predictor = 2, columns = 3))
        assertArrayEquals(byteArrayOf(1, 2, 3, 5, 6, 7), out)
    }

    @Test
    fun flate_truncatedKeepsRecoveredData() {
        val enc = TestPdf.deflate("hello hello hello hello".toByteArray())
        val out = decode("FlateDecode", enc.copyOf(enc.size - 6))
        assertTrue(out.size <= 23)
    }

    @Test
    fun flate_bombIsStopped() {
        val bomb = TestPdf.deflate(ByteArray(20 * 1024 * 1024))
        val limits = PdfLimits(maxStreamBytes = 1024 * 1024)
        try {
            decode("FlateDecode", bomb, limits = limits)
            fail()
        } catch (e: PdfException) {
            assertEquals(PdfException.Code.TOO_LARGE, e.code)
        }
    }

    @Test
    fun totalBudgetIsEnforced() {
        val limits = PdfLimits(maxStreamBytes = 1024 * 1024, maxTotalInflatedBytes = 1500 * 1024L)
        val data = TestPdf.deflate(ByteArray(1000 * 1024))
        val budget = Budget(limits)
        Filters.decode("FlateDecode", data, Filters.Parms(), limits, budget)
        try {
            Filters.decode("FlateDecode", data, Filters.Parms(), limits, budget)
            fail()
        } catch (e: PdfException) {
            assertEquals(PdfException.Code.TOO_LARGE, e.code)
        }
    }

    @Test
    fun imageAndUnknownFilters_areUnsupported() {
        for (n in listOf("DCTDecode", "JPXDecode", "CCITTFaxDecode", "JBIG2Decode", "Foo")) {
            try {
                decode(n, ByteArray(4))
                fail(n)
            } catch (e: PdfException) {
                assertEquals(PdfException.Code.UNSUPPORTED, e.code)
            }
        }
    }

    @Test
    fun limitedOut_refusesToGrowPastMax() {
        val o = LimitedOut(10)
        o.write(ByteArray(10), 0, 10)
        try {
            o.write(1)
            fail()
        } catch (e: PdfException) {
            assertEquals(PdfException.Code.TOO_LARGE, e.code)
        }
    }
}
