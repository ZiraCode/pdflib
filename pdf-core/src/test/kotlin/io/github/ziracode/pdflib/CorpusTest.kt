package io.github.ziracode.pdflib

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Opens every real PDF in `corpus/` and checks page counts and sizes. */
class CorpusTest {
    private val dir = File("../corpus")

    private companion object {
        /** User password of `libreoffice-encrypted.pdf`; unencrypted files ignore it. */
        const val PASSWORD = "usuario"
    }

    @Test
    fun everyCorpusFileOpensAndMeasures() {
        val files = dir.listFiles { f -> f.extension.equals("pdf", true) }.orEmpty()
        assertTrue("corpus is empty", files.isNotEmpty())
        for (f in files) {
            PdfDocument.open(f, PASSWORD).use { doc ->
                assertTrue("${f.name}: no pages", doc.pageCount > 0)
                for (i in 0 until doc.pageCount) {
                    val s = doc.page(i).size
                    assertTrue("${f.name} page $i size", s.width > 100 && s.height > 100)
                }
            }
        }
    }

    @Test
    fun chromiumTable_hasTwoA4OrLetterPagesAndTitle() {
        PdfDocument.open(File(dir, "chromium-table.pdf")).use { doc ->
            assertEquals(2, doc.pageCount)
            assertNotNull(doc.metadata.title)
            assertEquals("Factura de ejemplo", doc.metadata.title)
        }
    }

    @Test
    fun libreoffice_has12A4PagesAndNoNavigation() {
        PdfDocument.open(File(dir, "libreoffice.pdf")).use { doc ->
            assertEquals(12, doc.pageCount)
            assertEquals("LibreOffice 7.6", doc.metadata.producer)
            assertEquals("Guía de la cafetería La Esquina", doc.metadata.title)
            assertEquals(null, doc.metadata.author) // exported with a clean profile
            assertEquals(595.0, doc.page(0).size.width, 1.0)
            assertTrue((0 until 12).all { doc.links(it).isEmpty() })
            assertTrue(doc.outline().isEmpty())
        }
    }

    private fun jump(l: PdfLink) = (l.action as PdfAction.GoTo).destination.pageIndex

    @Test
    fun latexHyperref_tocAndRefsJumpToTheRightPages() {
        PdfDocument.open(File(dir, "latex-links.pdf")).use { doc ->
            assertEquals(4, doc.pageCount)
            // table of contents (page 0): sections 1, 2, 2.1, 3 live on pages 1, 2, 2, 3
            val toc = doc.links(0).filter { it.action is PdfAction.GoTo }
            assertEquals(listOf(1, 2, 2, 3), toc.map(::jump))
            // introduction: two URLs and internal jumps to the final and middle sections
            val intro = doc.links(1)
            assertEquals(
                listOf("https://example.com/ruta?a=1", "https://github.com/ZiraCode"),
                intro.mapNotNull { (it.action as? PdfAction.Uri)?.uri },
            )
            assertTrue(intro.filter { it.action is PdfAction.GoTo }.map(::jump).containsAll(listOf(3, 2)))
            // outline mirrors the sections
            val o = doc.outline()
            assertEquals(listOf("Introducción", "Apartado intermedio", "Final"), o.map { it.title })
            assertEquals("Un subapartado", o[1].children.single().title)
            assertEquals(listOf(1, 2, 3), o.map { (it.action as PdfAction.GoTo).destination.pageIndex })
        }
    }

    @Test
    fun libreofficeLinks_tocAndBookmarksResolve() {
        PdfDocument.open(File(dir, "libreoffice-links.pdf")).use { doc ->
            assertEquals(12, doc.pageCount)
            // Page 1 is the table of contents: 11 sections + 11 subsections, section i on page i + 1
            val toc = doc.links(0).filter { it.action is PdfAction.GoTo }
            assertEquals(22, toc.size)
            assertEquals((1..11).toSet(), toc.map { jump(it) }.toSet())
            val gotos = (0 until doc.pageCount).flatMap { doc.links(it) }.filter { it.action is PdfAction.GoTo }
            assertTrue(gotos.all { jump(it) in 0 until 12 })
            // Page cross-references ("see ... on page N") are links too
            assertTrue(doc.links(1).any { it.action is PdfAction.GoTo && jump(it) == 7 })
            assertTrue(doc.links(4).any { it.action is PdfAction.GoTo && jump(it) == 9 })
            val uris = (0 until 12).flatMap { doc.links(it) }.mapNotNull { (it.action as? PdfAction.Uri)?.uri }
            assertEquals(setOf("https://example.com/prueba?a=1&b=2", "https://example.org/"), uris.toSet())
            val o = doc.outline()
            assertEquals(11, o.size)
            assertEquals("Presentación", o.first().title)
            assertTrue(o.all { it.children.size == 1 && it.action != null }) // nested bookmarks
            assertEquals(1, (o.first().action as PdfAction.GoTo).destination.pageIndex)
        }
    }

    @Test
    fun everyCorpusFile_extractsTextWithBoxesInsideThePage() {
        val files = dir.listFiles { f -> f.extension.equals("pdf", true) }.orEmpty()
        for (f in files) {
            PdfDocument.open(f, PASSWORD).use { doc ->
                var chars = 0
                for (i in 0 until doc.pageCount) {
                    val size = doc.page(i).size
                    for (line in doc.text(i).lines) {
                        chars += line.text.length
                        val b = line.bounds
                        assertTrue("${f.name} p$i ${line.text}: $b", b.left >= -2 && b.top >= -2 &&
                            b.right <= size.width + 2 && b.bottom <= size.height + 2)
                        assertTrue("${f.name} p$i: ${line.text}", line.text.none { it == '�' })
                    }
                }
                assertTrue("${f.name}: no text", chars > 20)
            }
        }
    }

    @Test
    fun latex_searchFindsWrappedPhraseAndLigatureFreeText() {
        PdfDocument.open(File(dir, "latex-links.pdf")).use { doc ->
            // "apartado" and "intermedio" sit on two different lines of the source text
            val wrapped = doc.searchPage(1, "apartado intermedio").single()
            assertEquals(2, wrapped.rects.size)
            val intro = doc.search("introduccion").map { it.pageIndex }.toList()
            assertEquals(listOf(0, 1), intro) // table of contents and the heading
        }
    }

    @Test
    fun libreoffice_searchHitsAreOnTheRightPage() {
        PdfDocument.open(File(dir, "libreoffice.pdf")).use { doc ->
            val hits = doc.search("CAFE DE ESPECIALIDAD").toList()
            assertEquals(listOf(0, 3, 8), hits.map { it.pageIndex })
            for (h in hits) assertTrue(doc.text(h.pageIndex).text.replace('\n', ' ').lowercase().contains("café de especialidad"))
            assertEquals(2, doc.searchPage(0, "oficina").size) // ligature-prone word, twice on page 1
        }
    }

    @Test
    fun chromium_accentsLigaturesAndTables() {
        PdfDocument.open(File(dir, "chromium-links.pdf")).use { doc ->
            assertEquals(1, doc.searchPage(0, "senal").size)
            assertEquals(1, doc.searchPage(0, "office").size)
        }
        PdfDocument.open(File(dir, "chromium-table.pdf")).use { doc ->
            assertEquals(1, doc.searchPage(0, "21,00").size)
            assertTrue(doc.text(1).text.contains("日本語"))
        }
    }

    @Test
    fun chromiumLinks_spansSeveralPages() {
        PdfDocument.open(File(dir, "chromium-links.pdf")).use { doc ->
            assertTrue(doc.pageCount >= 2)
        }
    }

    @Test
    fun chromiumLinks_internalAnchorsJumpToValidPages() {
        PdfDocument.open(File(dir, "chromium-links.pdf")).use { doc ->
            val all = (0 until doc.pageCount).flatMap { doc.links(it) }
            val jumps = all.mapNotNull { (it.action as? PdfAction.GoTo)?.destination }
            assertTrue("no internal links found: $all", jumps.isNotEmpty())
            for (d in jumps) assertTrue(d.pageIndex in 0 until doc.pageCount)
            // at least one anchor must lead away from page 0 (the case getGotoLinks() missed)
            assertTrue(jumps.any { it.pageIndex > 0 })
            assertTrue(all.any { it.action is PdfAction.Uri })
            for (l in all) {
                assertTrue(l.bounds.width > 0 && l.bounds.height > 0)
            }
        }
    }
}
