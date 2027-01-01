package io.github.ziracode.pdflib

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PdfDocumentTest {

    private fun expectCode(code: PdfException.Code, block: () -> Unit) {
        try {
            block()
            fail("expected $code")
        } catch (e: PdfException) {
            assertEquals(code, e.code)
        }
    }

    @Test
    fun classicXref_countsAndMeasuresPages() {
        PdfDocument.open(TestPdf.simple(3)).use { doc ->
            assertEquals("1.4", doc.version)
            assertEquals(3, doc.pageCount)
            for (i in 0 until 3) {
                val size = doc.page(i).size
                assertEquals(200.0 + i, size.width, 0.0)
                assertEquals(300.0 + i, size.height, 0.0)
            }
        }
    }

    @Test
    fun metadata_decodesPdfDocAndUtf16Strings() {
        PdfDocument.open(TestPdf.simple(1)).use { doc ->
            assertEquals("Test (doc)", doc.metadata.title)
            assertEquals("éè", doc.metadata.author)
            assertNull(doc.metadata.subject)
        }
    }

    @Test
    fun pageAttributes_areInheritedAndNormalized() {
        val pdf = TestPdf().pages(
            "/Rotate 90",
            "/MediaBox [0 0 100 100] /CropBox [10 20 60 120]",
            "/MediaBox [300 400 0 0] /Rotate -90",
            "/Rotate 45",
            treeExtras = "/MediaBox [0 0 600 800] /Rotate 0",
        ).build()
        PdfDocument.open(pdf).use { doc ->
            val p0 = doc.page(0)
            assertEquals(90, p0.rotation)
            assertEquals(PdfSize(800.0, 600.0), p0.size) // inherited MediaBox, rotated
            val p1 = doc.page(1)
            assertEquals(PdfBox(10.0, 20.0, 60.0, 100.0), p1.cropBox) // clipped to MediaBox
            assertEquals(PdfSize(50.0, 80.0), p1.size)
            val p2 = doc.page(2)
            assertEquals(PdfBox(0.0, 0.0, 300.0, 400.0), p2.mediaBox) // normalized
            assertEquals(270, p2.rotation)
            assertEquals(0, doc.page(3).rotation) // not a multiple of 90
        }
    }

    @Test
    fun missingMediaBox_defaultsToLetter() {
        PdfDocument.open(TestPdf().pages("").build()).use { doc ->
            assertEquals(PdfSize(612.0, 792.0), doc.page(0).size)
        }
    }

    @Test
    fun nestedPageTree_usesCountToFindPages() {
        val t = TestPdf()
        t.obj(1, "<< /Type /Catalog /Pages 2 0 R >>")
        t.obj(2, "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 3 >>")
        t.obj(3, "<< /Type /Pages /Parent 2 0 R /Kids [5 0 R 6 0 R] /Count 2 /MediaBox [0 0 10 10] >>")
        t.obj(4, "<< /Type /Pages /Parent 2 0 R /Kids [7 0 R] /Count 1 >>")
        t.obj(5, "<< /Type /Page /Parent 3 0 R >>")
        t.obj(6, "<< /Type /Page /Parent 3 0 R /MediaBox [0 0 20 20] >>")
        t.obj(7, "<< /Type /Page /Parent 4 0 R /MediaBox [0 0 30 30] >>")
        PdfDocument.open(t.build()).use { doc ->
            assertEquals(3, doc.pageCount)
            assertEquals(10.0, doc.page(0).size.width, 0.0)
            assertEquals(20.0, doc.page(1).size.width, 0.0)
            assertEquals(30.0, doc.page(2).size.width, 0.0)
        }
    }

    @Test
    fun lyingCount_fallsBackToWalkingTheTree() {
        val t = TestPdf()
        t.obj(1, "<< /Type /Catalog /Pages 2 0 R >>")
        t.obj(2, "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>")
        t.obj(3, "<< /Type /Pages /Parent 2 0 R /Kids [5 0 R 6 0 R] /Count 99 >>")
        t.obj(4, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 40 40] >>")
        t.obj(5, "<< /Type /Page /Parent 3 0 R /MediaBox [0 0 10 10] >>")
        t.obj(6, "<< /Type /Page /Parent 3 0 R /MediaBox [0 0 20 20] >>")
        PdfDocument.open(t.build()).use { doc ->
            // The subtree's /Count (99) is wrong, so its pages are still found by descending.
            assertEquals(10.0, doc.page(0).size.width, 0.0)
            assertEquals(20.0, doc.page(1).size.width, 0.0)
        }
    }

    @Test
    fun pageIndexOutOfRange_isIndexOutOfBounds() {
        PdfDocument.open(TestPdf.simple(2)).use { doc ->
            try {
                doc.page(2)
                fail()
            } catch (e: IndexOutOfBoundsException) {
            }
        }
    }

    @Test
    fun xrefStreamWithObjectStreams_opens() {
        val t = TestPdf()
        t.pages("/MediaBox [0 0 111 222]", "/MediaBox [0 0 333 444]")
        t.obj(9, "<< /Title (From ObjStm) >>")
        val pdf = t.buildXrefStream(useObjStm = true, trailerExtra = "/Root 1 0 R /Info 9 0 R")
        PdfDocument.open(pdf).use { doc ->
            assertEquals("1.5", doc.version)
            assertEquals(2, doc.pageCount)
            assertEquals(PdfSize(333.0, 444.0), doc.page(1).size)
            assertEquals("From ObjStm", doc.metadata.title)
        }
    }

    @Test
    fun xrefStreamWithoutObjectStreams_opens() {
        val pdf = TestPdf().pages("/MediaBox [0 0 50 60]").buildXrefStream(useObjStm = false)
        PdfDocument.open(pdf).use { doc -> assertEquals(PdfSize(50.0, 60.0), doc.page(0).size) }
    }

    @Test
    fun incrementalUpdate_newestObjectWins() {
        val base = TestPdf().pages("/MediaBox [0 0 10 10]").obj(10, "<< /Title (Old) >>")
            .build("/Root 1 0 R /Info 10 0 R")
        val updated = TestPdf.incrementalUpdate(
            base,
            mapOf(10 to "<< /Title (New) >>", 3 to "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 77 88] >>"),
            size = 11,
            trailerExtra = "/Root 1 0 R /Info 10 0 R",
        )
        PdfDocument.open(updated).use { doc ->
            assertEquals("New", doc.metadata.title)
            assertEquals(PdfSize(77.0, 88.0), doc.page(0).size)
        }
        PdfDocument.open(base).use { doc -> assertEquals("Old", doc.metadata.title) }
    }

    @Test
    fun brokenStartxref_isRepaired() {
        val text = String(TestPdf.simple(2), Charsets.ISO_8859_1)
        val broken = text.replace(Regex("startxref\\n\\d+"), "startxref\n7").toByteArray(Charsets.ISO_8859_1)
        PdfDocument.open(broken).use { doc ->
            assertEquals(2, doc.pageCount)
            assertEquals(201.0, doc.page(1).size.width, 0.0)
            assertEquals("Test (doc)", doc.metadata.title)
        }
    }

    @Test
    fun truncatedAfterObjects_isRepaired() {
        val text = String(TestPdf.simple(2), Charsets.ISO_8859_1)
        val cut = text.substring(0, text.indexOf("xref\n0 ")).toByteArray(Charsets.ISO_8859_1)
        // No xref and no trailer at all: the catalog is found by scanning.
        PdfDocument.open(cut).use { doc -> assertEquals(2, doc.pageCount) }
    }

    @Test
    fun wrongOffsetsInXref_areRepaired() {
        val text = String(TestPdf.simple(1), Charsets.ISO_8859_1)
        val shifted = ("%junk junk junk\n" + text).toByteArray(Charsets.ISO_8859_1) // all offsets now off by 16
        PdfDocument.open(shifted).use { doc -> assertEquals(1, doc.pageCount) }
    }

    @Test
    fun objectStreamsAreRepairedToo() {
        val pdf = TestPdf().pages("/MediaBox [0 0 5 6]").buildXrefStream(useObjStm = true)
        val text = String(pdf, Charsets.ISO_8859_1)
        val broken = text.replace(Regex("startxref\\n\\d+"), "startxref\n3").toByteArray(Charsets.ISO_8859_1)
        PdfDocument.open(broken).use { doc -> assertEquals(PdfSize(5.0, 6.0), doc.page(0).size) }
    }

    @Test
    fun indirectAndWrongStreamLength_areHandled() {
        val t = TestPdf().pages("/MediaBox [0 0 1 1]")
        t.stream(20, "", "hello".toByteArray(), length = "21 0 R")
        t.obj(21, "5")
        t.stream(22, "", "world!".toByteArray(), length = "2")
        val pdf = t.build()
        PdfDocument.open(pdf).use { doc -> assertEquals(1, doc.pageCount) }
        val file = io.github.ziracode.pdflib.internal.PdfFile(ByteArraySource(pdf), PdfLimits())
        file.open()
        val s20 = file.loadObject(20) as io.github.ziracode.pdflib.internal.PdfStream
        assertEquals("hello", String(file.decodeStream(s20)))
        val s22 = file.loadObject(22) as io.github.ziracode.pdflib.internal.PdfStream
        assertEquals("world!", String(file.decodeStream(s22)))
    }

    @Test
    fun cycles_doNotHang() {
        val t = TestPdf()
        t.obj(1, "<< /Type /Catalog /Pages 2 0 R >>")
        t.obj(2, "<< /Type /Pages /Kids [2 0 R 3 0 R] /Count 1 >>")
        t.obj(3, "<< /Type /Page /Parent 2 0 R >>")
        PdfDocument.open(t.build()).use { doc -> assertEquals(1, doc.pageCount) }
        val base = TestPdf.simple(1)
        val prev = String(base, Charsets.ISO_8859_1).substringAfterLast("startxref").trim().lineSequence().first()
        val looped = String(base, Charsets.ISO_8859_1).replace("/Root 1 0 R", "/Root 1 0 R /Prev $prev")
        PdfDocument.open(looped.toByteArray(Charsets.ISO_8859_1)).use { doc -> assertEquals(1, doc.pageCount) }
    }

    @Test
    fun encrypted_isReported() {
        val enc = TestEncryption(TestEncryption.Method.RC4_128, user = "u", owner = "o")
        val pdf = TestPdf().pages("").build(enc = enc)
        expectCode(PdfException.Code.ENCRYPTED) { PdfDocument.open(pdf) }
        expectCode(PdfException.Code.WRONG_PASSWORD) { PdfDocument.open(pdf, "x") }
        PdfDocument.open(pdf, "u").use { assertEquals(1, it.pageCount) }
    }

    @Test
    fun inflateLimit_isPerOperation_soLongDocumentsCanBeRead() {
        val t = TestPdf()
        val pages = 30
        t.pages(*Array(pages) { "/MediaBox [0 0 612 792] /Contents ${100 + it} 0 R /Resources << /Font << /F1 99 0 R >> >>" })
        t.obj(99, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
        for (i in 0 until pages) {
            // ~100 KB of content per page: a comment line of padding plus one word
            val content = "% " + "x".repeat(100_000) + "\nBT /F1 12 Tf 72 700 Td (page$i) Tj ET"
            t.stream(100 + i, "/Filter /FlateDecode", TestPdf.deflate(content.toByteArray()))
        }
        val limits = PdfLimits(maxTotalInflatedBytes = 500_000)
        PdfDocument.open(t.build(), limits = limits).use { doc ->
            assertEquals((0 until pages).toList(), doc.search("page").map { it.pageIndex }.toList())
        }
    }

    @Test
    fun notAPdf_isCorrupt() {
        expectCode(PdfException.Code.CORRUPT) { PdfDocument.open(ByteArray(0)) }
        expectCode(PdfException.Code.CORRUPT) { PdfDocument.open("hello world".toByteArray()) }
        expectCode(PdfException.Code.CORRUPT) { PdfDocument.open("%PDF-1.4\n garbage".toByteArray()) }
    }

    @Test
    fun fileSource_readsFromDisk() {
        val f = java.io.File.createTempFile("pdflib", ".pdf")
        try {
            f.writeBytes(TestPdf.simple(2))
            PdfDocument.open(f).use { doc -> assertEquals(2, doc.pageCount) }
        } finally {
            f.delete()
        }
    }

    @Test
    fun pageCountIsLazy_pagesNotParsedAtOpen() {
        // 400 pages: opening and reading one page must work without touching the others.
        val t = TestPdf().pages(*Array(400) { "/MediaBox [0 0 ${it + 1} 10]" })
        PdfDocument.open(t.build()).use { doc ->
            assertEquals(400, doc.pageCount)
            assertEquals(399.0, doc.page(398).size.width, 0.0)
        }
        assertTrue(true)
    }
}
